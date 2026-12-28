package com.raiz.app.data.model.v2

import java.math.BigDecimal
import kotlinx.serialization.Serializable

// Modelos de RAÍZ v2, al lado de los de v1 (`data/model/RaizModels.kt`), que no se tocan porque
// `ui/` los usa. Vocabulario de v2: territorio, comercio, pagador, aporte, credencial. Montos en
// stroops (`Long`); identificadores de territorio en hexadecimal de 64 caracteres en minúsculas;
// direcciones `G…` o `C…`; horas en segundos Unix (hora del ledger).

/** Un territorio (`TerritoryData`). */
data class Territory(
    val id: String,
    val name: String,
    val paymentCount: Long,
    val poolBalance: Long,
    val totalCollected: Long,
)

/**
 * Un punto en milésimas de grado, como lo guarda el contrato (`lat_e3`, `lng_e3`). No hay forma de
 * sacar más de tres decimales: los grados se dan como decimales exactos de escala 3, y el modelo
 * no se construye a partir de grados (redondear al registrar es cosa de quien registra).
 */
@Serializable
data class GeoPointE3(val latE3: Int, val lngE3: Int) {
    init {
        require(latE3 in -LAT_E3_MAX..LAT_E3_MAX) { "lat_e3 fuera de rango: $latE3" }
        require(lngE3 in -LNG_E3_MAX..LNG_E3_MAX) { "lng_e3 fuera de rango: $lngE3" }
    }

    /** La latitud en grados, exacta, con tres decimales. */
    val latitude: BigDecimal get() = BigDecimal.valueOf(latE3.toLong(), 3)

    /** La longitud en grados, exacta, con tres decimales. */
    val longitude: BigDecimal get() = BigDecimal.valueOf(lngE3.toLong(), 3)

    companion object {
        const val LAT_E3_MAX = 90_000
        const val LNG_E3_MAX = 180_000
    }
}

/** Un comercio (`MerchantData`). Un nombre vacío es válido (sección 4.2). */
@Serializable
data class Merchant(
    val address: String,
    val territoryId: String,
    val name: String,
    val category: String,
    val location: GeoPointE3,
    /** Hash del consentimiento firmado al registrarse (`consent`), en hexadecimal. */
    val consentHash: String,
    val registeredAt: Long,
)

/** Los comercios de un territorio. [truncated]: se llegó al tope de páginas y puede haber más. */
data class MerchantListing(val merchants: List<Merchant>, val truncated: Boolean)

/**
 * La reserva del activo en el pool de Blend donde se presta el fondo ocioso: la de todos sus
 * usuarios, no solo la de RAÍZ. [suppliedStroops] es lo depositado con su interés y [utilizationBps],
 * la parte prestada, en puntos básicos.
 */
data class BlendReserve(val suppliedStroops: Long, val utilizationBps: Long)

/** La configuración del Pool (`PoolConfig`). */
data class PoolConfig(
    val admin: String,
    val operator: String,
    val asset: String,
    val rewards: String,
    val treasury: String,
    val yieldAdapter: String,
    /** Puntos básicos del aporte. Es un dato del contrato: la app no calcula el aporte con él. */
    val contributionBps: Long,
    val cushionBps: Long,
)

/** La credencial de un residente (`Credential`). */
data class Credential(
    val resident: String,
    val territoryId: String,
    val issuedAt: Long,
)

enum class ProposalStatus { ACTIVE, PASSED, REJECTED, EXECUTED }

/** Una propuesta (`Proposal`). [census]: residentes con credencial al crearla. */
data class Proposal(
    val id: Long,
    val territoryId: String,
    val proposer: String,
    val description: String,
    val amount: Long,
    val recipient: String,
    val census: Long,
    val votesFor: Long,
    val votesAgainst: Long,
    val createdAt: Long,
    val closesAt: Long,
    val status: ProposalStatus,
)

/** Una ejecución del Treasury (`Execution`). [refHash] es una referencia, no el hash de una transacción. */
data class Execution(
    val proposalId: Long,
    val territoryId: String,
    val amount: Long,
    val recipient: String,
    val executedAt: Long,
    val refHash: String,
)

/** Un premio (`Reward`). */
data class Reward(
    val id: Long,
    val territoryId: String,
    val artisan: String,
    val name: String,
    val imageRef: String,
    val pointsCost: Long,
    val stock: Long,
)

/**
 * La cotización de un pago, de la simulación de `pay_merchant`: el precio, el aporte que devolvió el
 * contrato (la app no lo calcula), lo que sale de la wallet ([total] = precio + aporte) y el
 * interruptor tal como se envió.
 */
data class PaymentQuote(
    val merchant: String,
    val price: Long,
    val contribution: Long,
    val total: Long,
    val contribute: Boolean,
)

/** El evento `payment_v2` de un pago. No lleva al pagador: es el diseño (frontera de privacidad). */
data class PaymentV2Event(
    val territoryId: String,
    val merchant: String,
    val asset: String,
    val price: Long,
    val contribution: Long,
    val contribute: Boolean,
)

/** El recibo de un pago: lo que trae su evento `payment_v2`, más el hash y el ledger de la transacción. */
data class PaymentReceipt(
    val territoryId: String,
    val merchant: String,
    val asset: String,
    val price: Long,
    val contribution: Long,
    val contribute: Boolean,
    val txHash: String,
    val ledger: Long,
)

/**
 * Un pago confirmado: el aporte que devolvió `pay_merchant` y el recibo de su evento. [receipt] es
 * `null` si la transacción no trajo un `payment_v2` legible; el pago ocurrió igual.
 */
data class PaymentResult(val returnedContribution: Long, val receipt: PaymentReceipt?)

/** El evento `execution_v2` del Treasury. */
data class ExecutionV2Event(
    val territoryId: String,
    val proposalId: Long,
    val amount: Long,
    val recipient: String,
)

/**
 * El evento `proposal_tallied` de Governance: alguien cerró el recuento de la propuesta y quedó en
 * [status]. Una aprobada pudo ejecutarse después: cómo está ahora lo dice `get_proposal`.
 */
data class ProposalTalliedEvent(
    val territoryId: String,
    val proposalId: Long,
    val status: ProposalStatus,
)
