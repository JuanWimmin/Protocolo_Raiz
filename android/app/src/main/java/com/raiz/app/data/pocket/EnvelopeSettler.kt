package com.raiz.app.data.pocket

import com.raiz.app.data.chain.PocketClient
import com.raiz.app.data.log.AppLog
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.relayer.EnvelopeSettlement
import com.raiz.app.data.relayer.RelayerClient
import com.raiz.app.data.stellar.TxJournal
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Cobra los sobres que aceptó este teléfono. No usa la clave de nadie: el sobre ya dice a quién se paga, y lo puede enviar
 * cualquiera. Por eso cobra los de todas las wallets que han pasado por el teléfono, también sin sesión.
 *
 * Lo envía el relayer, que paga la comisión de la red. Si después la red dice que falta por cobrar, lo envía este teléfono con una
 * cuenta de un solo uso ([OneUseAccounts]), diga lo que diga el relayer. El comercio no paga nada, y quien ayuda tampoco.
 *
 * El contrato no paga dos veces una llave: lo peor que puede pasar por enviar de más es otra comisión. Aun así, antes de
 * cada envío se lee el bolsillo: así se sabe si el anterior entró, aunque la app se cerrara sin llegar a anotarlo. Y cómo
 * acabó un sobre lo dice siempre la red, no el relayer ([EnvelopeTracker]).
 */
@Singleton
class EnvelopeSettler @Inject constructor(
    private val store: PocketStore,
    private val tracker: EnvelopeTracker,
    private val pocket: PocketClient,
    private val relayer: RelayerClient,
    private val deployment: PocketDeploymentSource,
    private val accounts: OneUseAccounts,
    private val merchants: MerchantCheck,
    private val scheduler: SettleScheduler,
    private val phone: PhoneClock,
    private val log: AppLog,
) {
    /** Un cobro a la vez, para no mandar dos veces el mismo. */
    private val turn = Mutex()

    /** Los envíos que el disco no dejó anotar. No cobrar por eso sería peor: se recuerdan mientras la app siga abierta. */
    private val unsaved = mutableMapOf<String, Sending>()

    /**
     * Acepta un sobre ya comprobado, y pide cobrarlo en cuanto haya señal. Cuando devuelve que sí, está en el disco. Si
     * este teléfono ya aceptó otro de esa llave, es `ENVELOPE_SEEN`. [level] y [collectByMillis] son los que vio la persona.
     */
    suspend fun accept(
        container: EnvelopeContainer,
        level: AttestationLevel? = null,
        collectByMillis: Long? = null,
    ): RaizResult<ReceivedEnvelope> {
        val saved = store.add(ReceivedEnvelope(container, phone.nowMillis(), level, collectByMillis))
        if (saved is RaizResult.Success) scheduler.schedule()
        return saved
    }

    /** ¿Queda algún sobre por cobrar que valga la pena intentar? Es `null` si no se puede leer lo guardado. */
    suspend fun hasWork(): Boolean? = pending()?.any { since(it.acceptedAtMillis) < GIVE_UP_MILLIS }

    /**
     * Intenta cobrar todo lo pendiente, empezando por [first], y devuelve [hasWork]. Cada pago coge su turno: con el relayer sin
     * contestar, quien pida cobrar uno a mano esperaría a todos los demás.
     */
    suspend fun settleAll(first: ReceivedEnvelope? = null): Boolean? {
        for (envelope in pending().orEmpty().sortedByDescending { it.key == first?.key }) settle(envelope)
        return hasWork()
    }

    /** Intenta cobrar ese pago. Lo que pase queda guardado. Devuelve `false` solo si no contestó la red. */
    suspend fun settle(payment: ReceivedEnvelope): Boolean = turn.withLock {
        // Mientras se esperaba el turno se pudo enviar, o cobrar: vale como está guardado ahora.
        val envelope = pending()?.find { it.key == payment.key } ?: return true
        try {
            attempt(envelope)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Uno que falla no puede impedir que se cobren los demás.
            log.e("sobre: el cobro falló (${e.javaClass.simpleName})")
            true
        }
    }

    /**
     * Cobra el sobre de un comercio que no es de este teléfono, sin guardarlo: quien lo aceptó es el otro. Va por el mismo
     * camino que los propios. `null` quiere decir que se envió y la red aún no lo muestra. Se puede repetir: no se cobra dos
     * veces.
     */
    suspend fun settleForAnother(container: EnvelopeContainer): RaizResult<Settlement?> {
        val answer = askRelayer(container)
        val seen = tracker.look(container, (answer as? EnvelopeSettlement.Paid)?.txHash)
        if (seen is RaizResult.Success) {
            if (seen.data != null) return seen
            val alone = collectAlone(container)
            val settled = tracker.look(container, alone.getOrNull()).getOrNull()
            if (settled != null || alone !is RaizResult.Error) return RaizResult.Success(settled)
            if (alone.code in OF_THE_ACCOUNT) return alone
        }
        return when (answer) {
            is EnvelopeSettlement.Paid -> RaizResult.Success(null)
            is EnvelopeSettlement.Rejected -> RaizResult.Error(answer.code, "el relayer no lo cobra")
            is EnvelopeSettlement.NotYet -> RaizResult.Error(answer.code, "el relayer no lo cobró")
        }
    }

    private suspend fun pending(): List<ReceivedEnvelope>? = store.read().getOrNull()?.received?.filter { it.pending }

    /** Devuelve `false` si la red no contestó, y entonces no se manda nada. */
    private suspend fun attempt(envelope: ReceivedEnvelope): Boolean {
        val last = unsaved[envelope.key] ?: envelope.sending
        val seen = look(envelope, last?.txHash)
        if (seen != Seen.PAYABLE) return seen != Seen.NO_ANSWER
        // Ya se vio pagado, y ahora un servidor atrasado dice que no. Falta la transacción, no otro envío.
        if (envelope.settlement != null) return true
        if (last?.let { since(it.atMillis) in 0 until IN_FLIGHT_MILLIS } == true) return true
        send(envelope)
        return true
    }

    /** Primero el relayer. Lo que falte por cobrar después, según la red, lo cobra este teléfono. */
    private suspend fun send(envelope: ReceivedEnvelope) {
        val answer = sendByRelayer(envelope)
        val silent = answer is EnvelopeSettlement.NotYet && answer.code == RaizErrorCode.NETWORK_ERROR
        if (answer != null) {
            val seen = look(envelope, (answer as? EnvelopeSettlement.Paid)?.txHash)
            if (silent && seen == Seen.NO_ANSWER) note(envelope) { it.unanswered() }
            if (seen != Seen.PAYABLE) return
        }

        val journal = object : TxJournal {
            // Se llama antes de enviar: si la app se cierra a mitad, con el hash se encuentra la transacción.
            override suspend fun signed(txHash: String, validUntilSec: Long, sequence: Long) = sending(envelope, txHash)

            override suspend fun settled(txHash: String) = Unit
        }
        val alone = collectAlone(envelope.container, journal)
        if (alone is RaizResult.Error) doubt(envelope.merchant, alone.code)
        val seen = look(envelope, alone.getOrNull())
        // Un envío que la red aún no enseña puede entrar: no se manda otro.
        if (seen == Seen.NOTED || alone !is RaizResult.Error) return

        note(envelope) {
            when {
                // Si la red lo da por cobrable, solo lo impide la cuenta del comercio, y eso lo dice el contrato.
                alone.code in OF_THE_ACCOUNT -> it.failed(alone.code)
                // Al relayer no se le preguntó: pidió esperar, y aún no es la hora.
                answer == null -> it.failed(RaizErrorCode.RATE_LIMITED)
                // Puede que solo falte que se vea.
                answer is EnvelopeSettlement.Paid -> it
                answer is EnvelopeSettlement.Rejected -> it.failed(answer.code)
                answer is EnvelopeSettlement.NotYet && !silent -> it.failed(answer.code)
                else -> it.unanswered()
            }
        }
    }

    /** Lo que contesta el relayer, o `null` si pidió esperar y aún no es la hora. */
    private suspend fun sendByRelayer(envelope: ReceivedEnvelope): EnvelopeSettlement? {
        if (envelope.pause?.let { since(it.sinceMillis) in 0 until it.millis } == true) return null
        sending(envelope, txHash = null)
        val answer = askRelayer(envelope.container)
        if (answer is EnvelopeSettlement.NotYet) {
            // Se guarda ya: si después el envío de este teléfono se queda sin respuesta, al relayer hay que esperarlo igual.
            answer.retryAfterSeconds?.let { seconds -> note(envelope) { it.copy(pause = Pause(phone.nowMillis(), seconds * 1_000)) } }
            doubt(envelope.merchant, answer.code)
        }
        if (answer is EnvelopeSettlement.Paid && answer.txHash != null) sending(envelope, answer.txHash)
        return answer
    }

    private suspend fun askRelayer(container: EnvelopeContainer): EnvelopeSettlement = when (val loaded = deployment.load()) {
        is RaizResult.Success -> loaded.data.let { app ->
            relayer.settleEnvelope(PocketRef(app.networkPassphrase, app.contract, container.pocketId), container.envelope, container.signature)
        }
        is RaizResult.Error -> EnvelopeSettlement.NotYet(loaded.code)
    }

    /**
     * Lo cobra este teléfono, y la comisión sale de una cuenta nueva. Devuelve la transacción. Antes se pregunta al contrato, que es
     * gratis: por un pago que no se puede cobrar no se crea ninguna cuenta.
     */
    private suspend fun collectAlone(container: EnvelopeContainer, journal: TxJournal? = null): RaizResult<String> {
        val quote = pocket.quoteRedeem(container.pocketId, container.envelope, container.signature)
        if (quote is RaizResult.Error) return quote
        val payer = when (val account = accounts.create()) {
            is RaizResult.Success -> account.data
            is RaizResult.Error -> return account
        }
        var tries = 1
        while (true) {
            val sent = pocket.redeem(payer, container.pocketId, container.envelope, container.signature, journal).map { it.txHash }
            // El servidor que contesta puede no ver todavía la cuenta recién creada, y entonces no la admite. Se repite con la misma.
            if (sent !is RaizResult.Error || sent.code != RaizErrorCode.UNKNOWN || tries == NEW_ACCOUNT_TRIES) return sent
            tries++
            delay(NEW_ACCOUNT_PAUSE_MILLIS)
        }
    }

    /** Lo que sale de mirar un sobre en la red. */
    private enum class Seen {
        /** Todavía se puede cobrar. */
        PAYABLE,

        /** No contestó nadie. */
        NO_ANSWER,

        /** Ya acabó, o lo que contestó no se entiende. Queda anotado. */
        NOTED,
    }

    /** Mira la red y anota lo que diga. */
    private suspend fun look(envelope: ReceivedEnvelope, txHash: String?): Seen =
        when (val seen = tracker.look(envelope.container, txHash)) {
            is RaizResult.Success -> {
                val news = seen.data
                if (news != null) note(envelope) { it.settled(news) }
                if (news == null) Seen.PAYABLE else Seen.NOTED
            }
            is RaizResult.Error -> when {
                // Que no haya señal no es un problema del sobre.
                seen.code == RaizErrorCode.NETWORK_ERROR -> Seen.NO_ANSWER
                seen.code == RaizErrorCode.POCKET_NOT_FOUND && isOver(envelope) -> {
                    note(envelope) { it.settled(Settlement.Void(OnlineCheck.Reason.EXPIRED)) }
                    Seen.NOTED
                }
                else -> {
                    // Y un envío sin respuesta puede seguir en camino.
                    note(envelope) { if (it.sending == null) it.failed(seen.code) else it }
                    Seen.NOTED
                }
            }
        }

    /**
     * ¿Acabó el plazo de un bolsillo que la red no conoce? Hasta entonces puede que solo falte que se vea. Después no lo cobra nadie:
     * con la clave de los recibos robada se firman recibos de bolsillos que no existen. El plazo es el del recibo, y solo vale si se
     * comprobó: con señal se acepta un pago aunque traiga uno inventado.
     */
    private suspend fun isOver(envelope: ReceivedEnvelope): Boolean {
        if (envelope.level == null) return false
        return (pocket.latestLedger().getOrNull() ?: 0) >= envelope.container.receipt.redeemUntil
    }

    /** Apunta que se va a enviar, o que se envía con esa transacción. [envelope], como estaba antes de este intento. */
    private suspend fun sending(envelope: ReceivedEnvelope, txHash: String?) {
        val now = phone.nowMillis()
        // Si el anterior sigue apuntado, es que nadie dijo cómo acabó.
        val saved = note(envelope) { it.sent(now, txHash, unanswered = envelope.sending != null) }
        if (saved != null) unsaved -= envelope.key else unsaved[envelope.key] = Sending(now, txHash)
    }

    /** Si no se cobra por la cuenta, sin señal ya no se pueden aceptar más pagos para ella. Va antes de mirar nada más en la red. */
    private suspend fun doubt(merchant: String, why: RaizErrorCode) {
        if (why in OF_THE_ACCOUNT) merchants.recheck(merchant)
    }

    /** Guarda el cambio. `null` si no quedó guardado. */
    private suspend fun note(envelope: ReceivedEnvelope, step: (ReceivedEnvelope) -> ReceivedEnvelope): ReceivedEnvelope? =
        store.update(envelope, step).getOrNull()

    private fun since(millis: Long): Long = phone.nowMillis() - millis

    companion object {
        /** Lo que se espera a un envío sin respuesta antes de mandar otro. Una transacción de la app vale 45 segundos. */
        const val IN_FLIGHT_MILLIS = 60_000L

        /** Un servidor atrasado ve una cuenta nueva al cerrarse uno o dos ledgers más, a unos cinco segundos cada uno. */
        private const val NEW_ACCOUNT_TRIES = 6
        private const val NEW_ACCOUNT_PAUSE_MILLIS = 2_000L

        /**
         * A los 21 días no queda nada que hacer. El contrato admite hasta 7 para pagar y otros 7 para cobrar, y la red
         * guarda otros 7 el rastro de cómo se cobró. Los bolsillos que abre la app acaban antes.
         */
        const val GIVE_UP_MILLIS = 21 * 24 * 60 * 60 * 1_000L

        /** Los problemas que son de la cuenta del comercio, y no del pago. */
        private val OF_THE_ACCOUNT = setOf(RaizErrorCode.MERCHANT_NOT_FOUND, RaizErrorCode.NO_TRUSTLINE)
    }
}
