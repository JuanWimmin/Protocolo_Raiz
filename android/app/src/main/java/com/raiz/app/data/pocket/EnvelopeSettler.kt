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
     * este teléfono ya aceptó otro de esa llave, es `ENVELOPE_SEEN`.
     */
    suspend fun accept(container: EnvelopeContainer): RaizResult<ReceivedEnvelope> {
        val saved = store.add(ReceivedEnvelope(container, phone.nowMillis()))
        if (saved is RaizResult.Success) scheduler.schedule()
        return saved
    }

    /** ¿Queda algún sobre por cobrar que valga la pena intentar? Es `null` si no se puede leer lo guardado. */
    suspend fun hasWork(): Boolean? = pending()?.any { since(it.acceptedAtMillis) < GIVE_UP_MILLIS }

    /** Intenta cobrar todo lo pendiente, y devuelve [hasWork]. */
    suspend fun settleAll(): Boolean? = turn.withLock {
        for (envelope in pending().orEmpty()) {
            try {
                settle(envelope)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Uno que falla no puede impedir que se cobren los demás.
                log.e("sobre: el cobro falló (${e.javaClass.simpleName})")
            }
        }
        hasWork()
    }

    private suspend fun pending(): List<ReceivedEnvelope>? = store.read().getOrNull()?.received?.filter { it.pending }

    private suspend fun settle(envelope: ReceivedEnvelope) {
        val last = unsaved[envelope.key] ?: envelope.sending
        if (!payable(envelope, last?.txHash)) return
        // Ya se vio pagado, y ahora un servidor atrasado dice que no. Falta la transacción, no otro envío.
        if (envelope.settlement != null) return
        if (last?.let { since(it.atMillis) in 0 until IN_FLIGHT_MILLIS } == true) return
        val merchant = merchantAccount(envelope)
        if (merchant != null && sendDirectly(envelope, merchant)) return
        sendByRelayer(envelope)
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
                payable(envelope, sent.data.txHash)
                true
            }
            is RaizResult.Error -> {
                note(envelope) { it.failed(sent.code) }
                !payable(envelope, txHash = null)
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
        val txHash = (answer as? EnvelopeSettlement.Paid)?.txHash
        if (txHash != null) sending(envelope, txHash)
        if (!payable(envelope, txHash)) return

        // La red dice que se puede cobrar todavía. Con un sí del relayer, o sin respuesta, puede que solo falte que se vea. Con
        // cualquier otra cosa no lo va a cobrar, tampoco si dice que no sabe qué pasó: hay que probar con otra cuenta.
        when (answer) {
            is EnvelopeSettlement.Paid -> Unit
            is EnvelopeSettlement.Rejected -> note(envelope) { it.failed(answer.code) }
            is EnvelopeSettlement.NotYet -> if (answer.code != RaizErrorCode.NETWORK_ERROR) {
                val pause = answer.retryAfterSeconds?.let { Pause(phone.nowMillis(), it * 1_000) }
                note(envelope) { it.failed(answer.code, pause) }
            }
        }
    }

    /** Mira la red y anota lo que diga. Es `true` solo si dice que el sobre todavía se puede cobrar. */
    private suspend fun payable(envelope: ReceivedEnvelope, txHash: String?): Boolean =
        when (val seen = tracker.look(envelope.container, txHash)) {
            is RaizResult.Success -> {
                seen.data?.let { news -> note(envelope) { it.settled(news) } }
                seen.data == null
            }
            is RaizResult.Error -> {
                // Que no haya señal no es un problema del sobre. Y un envío sin respuesta puede seguir en camino.
                if (seen.code != RaizErrorCode.NETWORK_ERROR) {
                    note(envelope) { if (it.sending == null) it.failed(seen.code) else it }
                }
                false
            }
        }

    /** Apunta que se va a enviar, o que se envió con esa transacción. */
    private suspend fun sending(envelope: ReceivedEnvelope, txHash: String?) {
        val now = phone.nowMillis()
        if (note(envelope) { it.sent(now, txHash) } != null) unsaved -= envelope.key else unsaved[envelope.key] = Sending(now, txHash)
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
    }
}
