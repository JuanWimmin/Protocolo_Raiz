package com.raiz.app.data.pocket

import com.raiz.app.data.chain.PocketClient
import com.raiz.app.data.chain.PoolClient
import com.raiz.app.data.model.RaizConstants
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import javax.inject.Inject

/**
 * El aporte de un pago sin señal, calculado en el teléfono. Es la única cuenta del aporte que hace la app, y solo sirve
 * para enseñarlo: sin señal no hay a quién preguntar. El sobre firma el monto y el sí o el no, nunca esta cifra. La que
 * vale la pone el contrato al cobrar.
 *
 * En el pago con señal no se usa: ahí el aporte se le pregunta al contrato. Un test falla si aparece fuera del pago
 * sin señal.
 */
object Contribution {
    /** El 2 %, en puntos básicos. */
    const val BPS = 200L

    /** Enteros y hacia abajo, como el Pool. Con decimales, a veces sale un stroop menos. */
    fun of(amount: Long): Long = Math.multiplyExact(amount, BPS) / RaizConstants.BPS_DENOMINATOR
}

/**
 * El aporte de este pago, según la cuenta de la app. Solo vale para enseñarlo hasta que se cobre: desde entonces la cifra es
 * la del contrato ([Settlement.Collected]).
 */
val Envelope.estimatedContribution: Long get() = if (contribute) Contribution.of(amount) else 0

/** Con señal: ¿sigue siendo la cuenta de [Contribution] la de los contratos? */
class ContributionCheck @Inject constructor(
    private val pocket: PocketClient,
    private val pool: PoolClient,
    private val deployment: PocketDeploymentSource,
) {
    /**
     * Los dos contratos cobran el porcentaje de la app, y `pocket` paga por el Pool y con el activo de RAÍZ. Se mira
     * cada vez que hay señal: si cambió, no se firman más sobres con aporte (`CONTRIBUTION_CHANGED`).
     */
    suspend fun rate(): RaizResult<Unit> {
        val expected = when (val loaded = deployment.load()) {
            is RaizResult.Success -> loaded.data
            is RaizResult.Error -> return loaded
        }
        val pocketConfig = when (val read = pocket.config()) {
            is RaizResult.Success -> read.data
            is RaizResult.Error -> return read
        }
        val poolConfig = when (val read = pool.config()) {
            is RaizResult.Success -> read.data
            is RaizResult.Error -> return read
        }
        return when {
            pocketConfig.pool != expected.pool || pocketConfig.asset != expected.asset ->
                RaizResult.Error(RaizErrorCode.OFFLINE_PAYMENTS_OFF, "pocket.config")
            pocketConfig.contributionBps != Contribution.BPS || poolConfig.contributionBps != Contribution.BPS -> CHANGED
            else -> RaizResult.Success(Unit)
        }
    }

    /**
     * Antes de separar dinero: además de [rate], el Pool cobraría por un pago lo mismo que calcula la app. Se le pregunta
     * por un stroop menos que el tope, que es un monto que hay que redondear. [merchants] pueden ser cualesquiera registrados.
     * Son varios porque uno que ya no puede cobrar hace fallar la pregunta, y eso no dice nada de quien paga.
     */
    suspend fun beforeOpening(payer: String, merchants: List<String>, cap: Long): RaizResult<Unit> {
        val rate = rate()
        if (rate is RaizResult.Error) return rate
        val amount = cap - 1
        var problem = RaizResult.Error(RaizErrorCode.MERCHANT_NOT_FOUND, "no hay comercios")
        for (merchant in merchants) {
            when (val quote = pool.quotePayMerchant(payer, merchant, amount, contribute = true)) {
                is RaizResult.Success -> return if (quote.data.contribution == Contribution.of(amount)) rate else CHANGED
                is RaizResult.Error -> if (quote.code in OF_ONE_ACCOUNT) problem = quote else return quote
            }
        }
        // Si es de quien paga, da igual por qué comercio se pregunte: fallan todos con lo mismo.
        return problem
    }

    private companion object {
        val CHANGED = RaizResult.Error(RaizErrorCode.CONTRIBUTION_CHANGED, "contribution")

        /** Lo que responde el Pool cuando una de las dos cuentas no puede con el pago, sin decir cuál. */
        val OF_ONE_ACCOUNT = setOf(
            RaizErrorCode.MERCHANT_NOT_FOUND,
            RaizErrorCode.NO_TRUSTLINE,
            RaizErrorCode.NOT_FOUND,
            RaizErrorCode.UNAUTHORIZED,
            RaizErrorCode.INSUFFICIENT_BALANCE,
        )
    }
}
