package com.raiz.app.data.pocket

import android.app.Activity
import com.raiz.app.data.chain.KeyState
import com.raiz.app.data.chain.PocketClient
import com.raiz.app.data.chain.TxOutcome
import com.raiz.app.data.log.AppLog
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.relayer.PocketReceipts
import com.raiz.app.data.relayer.RelayerClient
import com.raiz.app.data.wallet.WalletSigner
import com.raiz.app.data.wallet.authorize
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Un bolsillo desde que se abre, cuando hay señal: pedir sus recibos, saber qué pasó con sus pagos y recuperar lo que sobre.
 * De lo que la red no conteste sigue valiendo lo último que se supo.
 */
@Singleton
class PocketKeeper @Inject constructor(
    private val store: PocketStore,
    private val keys: EnvelopeKeys,
    private val pocket: PocketClient,
    private val relayer: RelayerClient,
    private val receipts: ReceiptCheck,
    private val contribution: ContributionCheck,
    private val tracker: EnvelopeTracker,
    private val log: AppLog,
) {
    private val turn = Mutex()

    /** Pide los recibos de [saved]: sin ellos, ningún comercio aceptaría sin señal lo que firme. */
    suspend fun receipts(saved: SavedPocket): RaizResult<SavedPocket> {
        val certificates = when (val read = keys.certificates(saved.terms.pocketId, saved.terms.publicKeys.size)) {
            is RaizResult.Success -> read.data
            is RaizResult.Error -> return read
        }
        return when (val answer = relayer.pocketReceipts(saved.terms.pocketId, Attestation.bundle(certificates))) {
            is PocketReceipts.Issued -> when (val checked = receipts.check(saved.terms, answer)) {
                is RaizResult.Success -> store.update(saved) { it.withReceipts(checked.data) }
                is RaizResult.Error -> checked
            }
            is PocketReceipts.Rejected -> {
                log.w("pago sin señal: el relayer no dio los recibos (${answer.reasons.joinToString()})")
                store.update(saved) { it.rejected() }
            }
            is PocketReceipts.Failed -> {
                log.w("pago sin señal: no llegaron los recibos (${answer.code})")
                RaizResult.Error(answer.code, "receipts")
            }
        }
    }

    /** Los de un bolsillo recién abierto. El relayer puede tardar unos segundos en verlo en la red: se insiste un poco. */
    suspend fun firstReceipts(saved: SavedPocket): RaizResult<SavedPocket> {
        for (wait in FIRST_WAITS) {
            val answer = receipts(saved)
            if (answer !is RaizResult.Error || answer.code !in WORTH_WAITING) return answer
            delay(wait)
        }
        return receipts(saved)
    }

    /** Pregunta a la red por todo lo guardado, sea de la wallet que sea. */
    suspend fun refresh() = turn.withLock {
        val records = store.read().getOrNull() ?: return@withLock
        for (saved in records.pockets) {
            val sent = records.sent.filter { it.contract == saved.contract && it.pocketId == saved.terms.pocketId && it.pending }
            if (saved.stage == PocketStage.REFUNDED && sent.isEmpty()) continue
            val opened = if (saved.stage == PocketStage.OPENING) settleOpening(saved) ?: continue else saved
            if (opened.stage == PocketStage.OPEN || opened.stage == PocketStage.REJECTED) receipts(opened)
            follow(opened, sent)
        }
        checkContribution()
    }

    /** Averigua si se abrió un bolsillo del que no se supo. Devuelve `null` si no se abrió, o si no se sabe todavía. */
    private suspend fun settleOpening(saved: SavedPocket): SavedPocket? {
        val read = pocket.openedBy(saved.terms.pocketId).getOrNull() ?: return null
        if (read.value == saved.owner) return store.update(saved) { it.opened() }.getOrNull()
        // Lo abrió otra cuenta, o pasó el último ledger en que el contrato lo admitía. No hay dinero en él.
        if (read.value != null || read.ledger > saved.terms.validUntil) store.discard(saved)
        return null
    }

    /**
     * Lo que queda separado y lo que se ha pagado se guardan de una misma lectura. De un pago que ya se cobró o que ya no se
     * podrá cobrar se busca además qué pasó, y si no se sabe, lo que queda se deja como estaba: si no, la app lo restaría dos
     * veces o ninguna.
     */
    private suspend fun follow(saved: SavedPocket, sent: List<SentEnvelope>) {
        val status = pocket.status(saved.terms.pocketId).getOrNull() ?: return
        // Primero se lee todo. Con la mitad anotada, un pago ya cobrado contaría también como dinero que vuelve.
        val news = mutableMapOf<SentEnvelope, Settlement>()
        for (payment in sent) {
            val waiting = status.keys.getOrNull(payment.envelope.keyIndex)?.state == KeyState.Unused && status.ledger <= status.redeemUntil
            if (waiting) continue
            val container = saved.container(payment) ?: continue
            news[payment] = tracker.look(container, txHash = null).getOrNull() ?: return
        }
        store.update(saved) { it.seen(status) }
        for ((payment, settlement) in news) store.update(payment) { it.settled(settlement) }
    }

    /** Con otro porcentaje, la cifra del aporte que enseñaría la app sería falsa: hasta que vuelva, se paga sin aporte. */
    private suspend fun checkContribution() {
        val ready = store.read().getOrNull()?.pockets.orEmpty().filter { it.stage == PocketStage.READY }
        if (ready.isEmpty()) return
        val rate = contribution.rate()
        val changed = when {
            rate is RaizResult.Success -> false
            rate is RaizResult.Error && rate.code == RaizErrorCode.CONTRIBUTION_CHANGED -> true
            else -> return
        }
        for (saved in ready) store.update(saved) { it.copy(contributionChanged = changed) }
    }

    /**
     * Devuelve a su dueño lo que sobre en [saved], y cuánto fue. `null` es que ya volvió y no se sabe la cifra. El contrato solo
     * lo hace cuando ya no se puede cobrar ningún pago. Con `OUTCOME_UNKNOWN` se mandó y no se sabe: lo dirá la red en el
     * siguiente [refresh].
     */
    suspend fun refund(wallet: WalletSigner, activity: Activity?, saved: SavedPocket): RaizResult<Long?> {
        val id = saved.terms.pocketId
        val sent = wallet.authorize(activity, byAccount = { pocket.refund(it, id) }, bySmartAccount = { pocket.refund(it, id) })
        return when (sent) {
            is RaizResult.Success -> when (val outcome = sent.data) {
                is TxOutcome.Confirmed -> refunded(saved, outcome.value)
                is TxOutcome.ConfirmedUnreadable -> refunded(saved, amount = null)
                is TxOutcome.Pending -> UNKNOWN
            }
            is RaizResult.Error -> if (sent.code == RaizErrorCode.POCKET_REFUNDED) refunded(saved, amount = null) else sent
        }
    }

    /** El dinero ya volvió. Si el disco falla al anotarlo no se dice que no: la próxima vez lo dirá la red. */
    private suspend fun refunded(saved: SavedPocket, amount: Long?): RaizResult<Long?> {
        store.update(saved) { it.refunded() }
        return RaizResult.Success(amount)
    }

    private companion object {
        val FIRST_WAITS = listOf(2_000L, 4_000L, 8_000L)
        val WORTH_WAITING = setOf(RaizErrorCode.POCKET_NOT_FOUND, RaizErrorCode.NETWORK_ERROR)
        val UNKNOWN = RaizResult.Error(RaizErrorCode.OUTCOME_UNKNOWN, "pocket.refund")
    }
}
