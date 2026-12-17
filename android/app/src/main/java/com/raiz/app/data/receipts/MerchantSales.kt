package com.raiz.app.data.receipts

import com.raiz.app.data.chain.PoolClient
import com.raiz.app.data.model.RaizResult
import javax.inject.Inject

/**
 * Un cobro del comercio, leído de un evento `payment_v2`. [price] es lo que recibe el comercio;
 * [contribution] va al pool del territorio y no se suma a lo cobrado. El evento no lleva al pagador.
 * [atMillis] es la hora de cierre de su ledger, o 0 si no se pudo leer.
 */
data class Cobro(
    val id: String,
    val price: Long,
    val contribution: Long,
    val territoryId: String,
    val territoryName: String?,
    val txHash: String,
    val atMillis: Long,
)

/**
 * Los cobros del comercio, del más reciente al más antiguo. [totalStroops] es la suma de los
 * precios. [incomplete]: el barrido no llegó al principio de la ventana del RPC (unos 7 días), así
 * que la lista puede estar incompleta.
 */
data class MerchantSales(val cobros: List<Cobro>, val totalStroops: Long, val incomplete: Boolean)

/** Lee los cobros de un comercio en el Pool de v2: sus eventos `payment_v2`, filtrados por comercio. */
class MerchantSalesLoader @Inject constructor(
    private val pool: PoolClient,
    private val names: PoolNames,
) {
    suspend fun load(merchant: String): RaizResult<MerchantSales> =
        when (val result = pool.merchantPaymentEvents(merchant)) {
            is RaizResult.Error -> result
            is RaizResult.Success -> {
                val events = result.data.events.asReversed()
                val territoryNames = events.map { it.value.territoryId }.distinct().associateWith { names.territory(it) }
                val cobros = events.map {
                    Cobro(
                        id = it.id,
                        price = it.value.price,
                        contribution = it.value.contribution,
                        territoryId = it.value.territoryId,
                        territoryName = territoryNames[it.value.territoryId],
                        txHash = it.txHash,
                        atMillis = it.ledgerClosedAt.isoToMillis(),
                    )
                }
                RaizResult.Success(
                    MerchantSales(
                        cobros = cobros,
                        totalStroops = cobros.fold(0L) { total, cobro -> total.plusSaturated(cobro.price) },
                        incomplete = !result.data.complete,
                    ),
                )
            }
        }
}
