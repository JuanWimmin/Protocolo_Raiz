package com.raiz.app.data.chain

import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.model.v2.BlendReserve
import com.soneso.stellar.sdk.xdr.SCValXdr
import java.math.BigInteger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * De dónde sale el rendimiento del fondo ocioso: el pool de Blend del despliegue, que no es un
 * contrato de RAÍZ, y el adaptador que presta en él (`yield_adapter`). Solo lecturas: quien deposita
 * y rescata es el Pool, no la app.
 */
@Singleton
class YieldSourceClient @Inject constructor(
    invoker: ContractInvoker,
    deployments: DeploymentsV2Source,
) {
    private val calls = ChainCalls(invoker, deployments)

    /** El APY que el adaptador estima con la curva de interés de Blend, en puntos básicos. Es variable. */
    suspend fun apyHintBps(): RaizResult<Long> =
        calls.read("yield_adapter.apy_hint", { APY_HINT.call(it.contracts.yieldAdapter.id) }) { ScRead.u32(it, "apy_hint") }

    /** La reserva del activo en el pool de Blend: la de todos sus usuarios, no solo la de RAÍZ. */
    suspend fun blendReserve(): RaizResult<BlendReserve> =
        calls.read("blend.get_reserve", { GET_RESERVE.call(it.blendPool, ScWrite.address(it.asset.contract)) }, ::decodeReserve)

    companion object {
        val APY_HINT = FunctionSpec("apy_hint", emptyList(), ScType.U32, fallible = false)

        /** Las funciones del adaptador que esta app invoca. */
        val FUNCTIONS = listOf(APY_HINT)

        /** De Blend v2: no está en la interfaz exportada de ningún contrato de RAÍZ. */
        private val GET_RESERVE = FunctionSpec("get_reserve", listOf(Param("asset", ScType.Address)), ScType.Udt("Reserve"), fallible = false)

        /** `b_rate` y `d_rate` llevan 12 decimales en Blend v2. */
        private val RATE_SCALE = BigInteger.TEN.pow(12)
        private val BPS = BigInteger.valueOf(10_000)

        /**
         * `Reserve { asset, config, data, scalar }`: aquí solo hacen falta cuatro campos de `data`.
         * Los demás no se comprueban, porque el contrato es de Blend y puede ganar otros.
         * Lo depositado es `b_supply × b_rate` y lo prestado, `d_supply × d_rate`.
         */
        private fun decodeReserve(value: SCValXdr): BlendReserve {
            val data = ScRead.map(field(ScRead.map(value, "Reserve"), "data"), "Reserve.data")
            fun total(supply: String, rate: String): BigInteger {
                val units = BigInteger.valueOf(ScRead.amount(field(data, supply), supply))
                return units * BigInteger.valueOf(ScRead.amount(field(data, rate), rate)) / RATE_SCALE
            }
            val supplied = total("b_supply", "b_rate")
            val borrowed = total("d_supply", "d_rate")
            val utilization = if (supplied.signum() == 0) BigInteger.ZERO else borrowed * BPS / supplied
            return BlendReserve(suppliedStroops = long(supplied, "depositado"), utilizationBps = long(utilization, "utilización"))
        }

        private fun field(struct: Map<String, SCValXdr>, name: String): SCValXdr =
            struct[name] ?: throw ScParseException("Reserve: falta $name")

        private fun long(number: BigInteger, what: String): Long {
            if (number.bitLength() > 63) throw ScParseException("Reserve: $what no cabe en un Long: $number")
            return number.toLong()
        }
    }
}
