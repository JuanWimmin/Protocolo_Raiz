package com.raiz.app.data.pocket

import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.wallet.SignerWallet
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull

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

    /** El bolsillo con el que se hizo [payment]. */
    fun pocketOf(payment: SentEnvelope): SavedPocket? =
        pockets.find { it.contract == payment.contract && it.terms.pocketId == payment.pocketId }

    /**
     * Lo que volverá de [pocket]: lo que sigue separado, menos lo prometido. El aporte de esos pagos es el que calcula la app.
     * Que haya pasado el plazo no los devuelve: el comercio pudo cobrarlos sin que este teléfono se entere, y eso lo dice la red.
     */
    fun leftover(pocket: SavedPocket): Long {
        val promised = sentWith(pocket).filter { it.promised }.sumOf { it.envelope.amount + it.envelope.estimatedContribution }
        return (pocket.locked - promised).coerceAtLeast(0)
    }

    /**
     * Las promesas que le faltan por cobrar a este comercio. Las que ya salen en las ventas, por su transacción, no: la lista de la
     * red puede enterarse de un cobro antes que la app.
     */
    fun promises(sales: Set<String> = emptySet()): List<ReceivedEnvelope> =
        received.filter { it.settlement == null && it.sending?.txHash !in sales }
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

    /**
     * Avisa cada vez que se paga uno de los que aceptó este teléfono: en la lista de ventas hay una más. Y otra vez al saberse con
     * qué transacción, por si la lista se leyó de un servidor atrasado.
     */
    fun collections(): Flow<Unit> = mine()
        .mapNotNull { it.getOrNull()?.received?.map { payment -> payment.settlement } }
        .map { all -> all.count { it is Settlement.Paid } to all.count { it is Settlement.Collected } }
        .distinctUntilChanged()
        .drop(1)
        .map { }
}
