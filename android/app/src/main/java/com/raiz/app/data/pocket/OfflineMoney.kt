package com.raiz.app.data.pocket

import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.wallet.SignerWallet
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map

/** Lo guardado del pago sin señal que es de una wallet, de lo más nuevo a lo más viejo. */
data class OfflineMoney(
    val pockets: List<SavedPocket> = emptyList(),
    val sent: List<SentEnvelope> = emptyList(),
    val received: List<ReceivedEnvelope> = emptyList(),
) {
    /** El bolsillo que se enseña: el último que todavía tiene algo que hacer. */
    val current: SavedPocket? get() = pockets.firstOrNull { it.stage != PocketStage.REFUNDED }

    /** Los demás en los que queda dinero. */
    val others: List<SavedPocket> get() = pockets.filter { it.stage != PocketStage.REFUNDED } - setOfNotNull(current)

    fun sentWith(pocket: SavedPocket): List<SentEnvelope> =
        sent.filter { it.contract == pocket.contract && it.pocketId == pocket.terms.pocketId }

    /**
     * Lo que volverá de [pocket]: lo que sigue separado, menos lo prometido. El aporte de esos pagos es el que calcula la app.
     * Que haya pasado el plazo no los devuelve: el comercio pudo cobrarlos sin que este teléfono se entere, y eso lo dice la red.
     */
    fun leftover(pocket: SavedPocket): Long {
        val promised = sentWith(pocket).filter { it.promised }.sumOf { it.envelope.amount + it.envelope.estimatedContribution }
        return (pocket.locked - promised).coerceAtLeast(0)
    }
}

/** Lo que es de la wallet [address]. */
fun PocketRecords.of(address: String) = OfflineMoney(
    // Por su plazo, que lo pone la red: con la hora del teléfono atrasada, uno nuevo quedaría detrás del que ya se gastó.
    pockets = pockets.filter { it.owner == address }.sortedByDescending { it.terms.validUntil },
    sent = sent.filter { it.owner == address }.sortedByDescending { it.createdAtMillis },
    received = received.filter { it.merchant == address }.sortedByDescending { it.acceptedAtMillis },
)

/** Lo que tiene la wallet abierta en el pago sin señal, para las pantallas que lo enseñan. */
class EnvelopeInbox @Inject constructor(private val store: PocketStore, private val wallet: SignerWallet) {
    /** Lo de ahora mismo. Un error es que lo guardado no se puede leer, y no que no haya nada. */
    suspend fun now(): RaizResult<OfflineMoney> {
        val address = wallet.address() ?: return RaizResult.Success(OfflineMoney())
        return store.read().map { it.of(address) }
    }

    /** Lo de ahora, y otra vez tras cada cambio. */
    fun mine(): Flow<RaizResult<OfflineMoney>> = flow {
        val first = now()
        if (first is RaizResult.Error) emit(first) else emitAll(store.records.map { now() })
    }
}
