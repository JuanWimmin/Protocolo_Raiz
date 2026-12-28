package com.raiz.app.data.pocket

import com.raiz.app.data.chain.PocketClient
import com.raiz.app.data.chain.TxSigner
import com.raiz.app.data.log.AppLog
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.relayer.EnvelopeSettlement
import com.raiz.app.data.relayer.RelayerClient
import com.raiz.app.data.stellar.TxJournal
import com.raiz.app.data.wallet.SignerWallet
import com.raiz.app.data.wallet.WalletSigner
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Cobra los sobres que aceptó este teléfono. No pide la clave del comercio: el sobre ya dice a quién se paga, y lo puede
 * enviar cualquiera. Por eso cobra los de todas las wallets que han pasado por el teléfono, también sin sesión.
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
    private val wallet: SignerWallet,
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
     * Cobra el sobre de un comercio que no es de este teléfono, sin guardarlo: quien lo aceptó es el otro. Va siempre por el
     * relayer, así que a quien ayuda no le cuesta nada. `null` quiere decir que se envió y la red aún no lo muestra. Se puede
     * repetir: no se cobra dos veces.
     */
    suspend fun settleForAnother(container: EnvelopeContainer): RaizResult<Settlement?> {
        val app = when (val loaded = deployment.load()) {
            is RaizResult.Success -> loaded.data
            is RaizResult.Error -> return loaded
        }
        val ref = PocketRef(app.networkPassphrase, app.contract, container.pocketId)
        val answer = relayer.settleEnvelope(ref, container.envelope, container.signature)
        val seen = tracker.look(container, (answer as? EnvelopeSettlement.Paid)?.txHash)
        if (seen is RaizResult.Success && seen.data != null) return seen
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
        val merchant = merchantAccount(envelope)
        if (merchant == null || !sendDirectly(envelope, merchant)) sendByRelayer(envelope)
        return true
    }

    /** La wallet activa, si es la del comercio y firma con su frase. Una passkey habría que pedirla: cobra el relayer. */
    private suspend fun merchantAccount(envelope: ReceivedEnvelope): TxSigner? = try {
        (wallet.signer() as? WalletSigner.Account)?.signer?.takeIf { it.accountId == envelope.merchant }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Que la wallet no se pueda leer no impide cobrar.
        log.w("sobre: no se pudo leer la wallet (${e.javaClass.simpleName})")
        null
    }

    /**
     * Lo cobra el propio comercio, que paga la comisión. Devuelve `false` si no se cobró y la red dice que se puede probar
     * por otro camino: por ejemplo, porque esa cuenta no tiene XLM.
     */
    private suspend fun sendDirectly(envelope: ReceivedEnvelope, merchant: TxSigner): Boolean {
        val journal = object : TxJournal {
            // Se llama antes de enviar: si la app se cierra a mitad, con el hash se encuentra la transacción.
            override suspend fun signed(txHash: String, validUntilSec: Long, sequence: Long) = sending(envelope, txHash)

            override suspend fun settled(txHash: String) = Unit
        }
        val container = envelope.container
        return when (val sent = pocket.redeem(merchant, container.pocketId, container.envelope, container.signature, journal)) {
            is RaizResult.Success -> {
                // Aunque la red aún no lo dé por cobrado, ese envío puede entrar: no se manda otro.
                look(envelope, sent.data.txHash)
                true
            }
            is RaizResult.Error -> {
                // Quedarse sin señal no es un problema del pago.
                if (sent.code != RaizErrorCode.NETWORK_ERROR) {
                    note(envelope) { it.failed(sent.code) }
                    doubt(envelope.merchant, sent.code)
                }
                look(envelope, txHash = null) != Seen.PAYABLE
            }
        }
    }

    private suspend fun sendByRelayer(envelope: ReceivedEnvelope) {
        if (envelope.pause?.let { since(it.sinceMillis) in 0 until it.millis } == true) return
        val app = deployment.load().getOrNull() ?: return
        val container = envelope.container
        sending(envelope, txHash = null)

        val ref = PocketRef(app.networkPassphrase, app.contract, container.pocketId)
        val answer = relayer.settleEnvelope(ref, container.envelope, container.signature)
        if (answer is EnvelopeSettlement.NotYet) doubt(envelope.merchant, answer.code)
        val txHash = (answer as? EnvelopeSettlement.Paid)?.txHash
        val silent = answer is EnvelopeSettlement.NotYet && answer.code == RaizErrorCode.NETWORK_ERROR
        if (txHash != null) sending(envelope, txHash)
        if (silent) note(envelope) { it.unanswered() }
        if (look(envelope, txHash) != Seen.PAYABLE) return

        // La red dice que se puede cobrar todavía. Con un sí del relayer, o sin respuesta, puede que solo falte que se vea. Con
        // cualquier otra cosa no lo va a cobrar, tampoco si dice que no sabe qué pasó: tendría que ser otra cuenta.
        when (answer) {
            is EnvelopeSettlement.Paid -> Unit
            is EnvelopeSettlement.Rejected -> note(envelope) { it.failed(answer.code) }
            is EnvelopeSettlement.NotYet -> if (!silent) {
                val pause = answer.retryAfterSeconds?.let { Pause(phone.nowMillis(), it * 1_000) }
                note(envelope) { it.failed(answer.code, pause) }
            }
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
            // Que no haya señal no es un problema del sobre.
            is RaizResult.Error -> if (seen.code == RaizErrorCode.NETWORK_ERROR) {
                Seen.NO_ANSWER
            } else {
                // Y un envío sin respuesta puede seguir en camino.
                note(envelope) { if (it.sending == null) it.failed(seen.code) else it }
                Seen.NOTED
            }
        }

    /** Apunta que se va a enviar, o que se envió con esa transacción. [envelope], como estaba antes de este intento. */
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

        /**
         * A los 21 días no queda nada que hacer. El contrato admite hasta 7 para pagar y otros 7 para cobrar, y la red
         * guarda otros 7 el rastro de cómo se cobró. Los bolsillos que abre la app acaban antes.
         */
        const val GIVE_UP_MILLIS = 21 * 24 * 60 * 60 * 1_000L

        /** Los problemas que son de la cuenta del comercio, y no del pago. */
        private val OF_THE_ACCOUNT = setOf(RaizErrorCode.MERCHANT_NOT_FOUND, RaizErrorCode.NO_TRUSTLINE)
    }
}
