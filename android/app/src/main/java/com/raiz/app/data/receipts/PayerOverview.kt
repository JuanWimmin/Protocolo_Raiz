package com.raiz.app.data.receipts

import com.raiz.app.data.chain.PoolClient
import com.raiz.app.data.chain.RewardsClient
import com.raiz.app.data.chain.defaultTerritory
import com.raiz.app.data.model.PassportTerritory
import com.raiz.app.data.model.PaymentRecord
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import java.time.Instant
import javax.inject.Inject

/** El pool de un territorio, para la línea de la wallet. */
data class PoolLine(val territoryId: String, val territoryName: String?, val balanceStroops: Long)

/** Lo que el pasaporte saca del diario: aporte total, comercios pagados y territorios, del último al primero. */
data class PassportStats(
    val contributionStroops: Long,
    val merchantsPaid: Int,
    val territories: List<PassportTerritory>,
)

/** Una fila del historial del perfil: un pago a un comercio (del diario), un cobro propio o un pago clásico (Horizon). */
sealed interface HistoryEntry {
    val atMillis: Long

    data class MerchantPayment(
        val payment: PayerPayment,
        val merchantName: String?,
        val territoryName: String?,
    ) : HistoryEntry {
        override val atMillis: Long get() = payment.paidAtMillis
    }

    /** Un cobro de la cuenta, si es un comercio: el evento `payment_v2` no dice quién pagó. */
    data class Sale(val cobro: Cobro) : HistoryEntry {
        override val atMillis: Long get() = cobro.atMillis
    }

    data class Classic(val record: PaymentRecord) : HistoryEntry {
        override val atMillis: Long get() = record.createdAt.isoToMillis()
    }
}

/** El historial, del más reciente al más antiguo. [error] solo si no hay nada que mostrar y falló una lectura. */
data class HistoryPage(val entries: List<HistoryEntry>, val error: RaizErrorCode?)

/**
 * Lo que la wallet y el perfil muestran de un pagador (C7): los puntos de Rewards v2, el pool de un
 * territorio y lo que sale del historial de pagos ([PayerHistory], hoy el diario del teléfono). De
 * un pagador no pide eventos a la red: el pago no lo lleva y la app no filtra eventos por su
 * dirección. Solo pide los cobros de una cuenta que es un comercio registrado, como Cobros.
 */
class PayerOverview @Inject constructor(
    private val rewards: RewardsClient,
    private val pool: PoolClient,
    private val history: PayerHistory,
    private val classic: ClassicPayments,
    private val names: PoolNames,
    private val sales: MerchantSalesLoader,
) {

    /** Los puntos de [payer] en el contrato Rewards de v2. */
    suspend fun points(payer: String): RaizResult<Long> = rewards.getPoints(payer)

    /** El pasaporte de [payer]: aporte total, comercios y territorios de los pagos de su diario. */
    suspend fun passport(payer: String): PassportStats {
        val receipts = history.payments(payer).map { it.receipt }
        return PassportStats(
            contributionStroops = receipts.fold(0L) { total, receipt -> total.plusSaturated(receipt.contribution) },
            merchantsPaid = receipts.map { it.merchant }.distinct().size,
            territories = receipts.map { it.territoryId }.distinct().map { PassportTerritory(it, names.territory(it)) },
        )
    }

    /**
     * El pool de [preferred] (el territorio de la credencial de residente, si la hay); si no, el del
     * territorio del último pago de [payer]; si no, el del que se enseña por defecto ([defaultTerritory]).
     */
    suspend fun poolLine(payer: String, preferred: String? = null): RaizResult<PoolLine> {
        val territoryId = preferred
            ?: history.payments(payer).firstOrNull()?.receipt?.territoryId
            ?: when (val all = pool.listTerritories()) {
                is RaizResult.Success -> all.data.defaultTerritory()
                    ?: return RaizResult.Error(RaizErrorCode.NOT_FOUND, "no hay territorios registrados")
                is RaizResult.Error -> return all
            }
        return when (val balance = pool.getPoolBalance(territoryId)) {
            is RaizResult.Success -> RaizResult.Success(PoolLine(territoryId, names.territory(territoryId), balance.data))
            is RaizResult.Error -> balance
        }
    }

    /**
     * El historial de [account]: los pagos a comercios de su historial de pagos, sus cobros si es un
     * comercio registrado ([isMerchant]) y los pagos clásicos de Horizon. Un pago a comercio también
     * deja transferencias en Horizon con el mismo hash: esas no se repiten.
     */
    suspend fun history(account: String, isMerchant: Boolean = false): HistoryPage {
        val payments = history.payments(account)
        val merchantNames = payments.map { it.receipt.merchant }.distinct().associateWith { names.merchant(it) }
        val territoryNames = payments.map { it.receipt.territoryId }.distinct().associateWith { names.territory(it) }
        val salesResult = if (isMerchant) sales.load(account) else null
        val cobros = (salesResult as? RaizResult.Success)?.data?.cobros.orEmpty()
        val hashes = (payments.map { it.receipt.txHash } + cobros.map { it.txHash }).toSet()
        val classicResult = classic.history(account, CLASSIC_LIMIT)
        val classicRecords = (classicResult as? RaizResult.Success)?.data.orEmpty().filter { it.txHash !in hashes }
        val entries = (
            payments.map {
                HistoryEntry.MerchantPayment(it, merchantNames[it.receipt.merchant], territoryNames[it.receipt.territoryId])
            } + cobros.map { HistoryEntry.Sale(it) } + classicRecords.map { HistoryEntry.Classic(it) }
            ).sortedByDescending { it.atMillis }
        val failed = (classicResult as? RaizResult.Error) ?: (salesResult as? RaizResult.Error)
        return HistoryPage(entries, failed?.code?.takeIf { entries.isEmpty() })
    }

    companion object {
        /** Cuántos pagos clásicos se piden a Horizon, como antes. */
        const val CLASSIC_LIMIT = 30
    }
}

/** Una fecha ISO 8601 de la red en milisegundos, o 0 si no se entiende (va al final de la lista). */
internal fun String.isoToMillis(): Long = runCatching { Instant.parse(this).toEpochMilli() }.getOrDefault(0L)

/** Suma sin desbordar: se queda en [Long.MAX_VALUE]. Los negativos no cuentan. */
internal fun Long.plusSaturated(other: Long): Long {
    val add = other.coerceAtLeast(0L)
    return if (this > Long.MAX_VALUE - add) Long.MAX_VALUE else this + add
}
