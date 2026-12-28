package com.raiz.app.data.relayer

import com.raiz.app.data.model.RaizErrorCode
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * Espejo Kotlin del contrato HTTP de `raiz-relayer` (D1 del SOW Instaward:
 * la app ya no firma flujos admin con la clave en el APK, se los pide a este
 * servicio). Fuente de verdad: `raiz-relayer/README.md` (sección Endpoints),
 * `raiz-relayer/src/types.ts` y `raiz-relayer/src/errors.ts`.
 *
 * Toda respuesta es
 *   `{ ok: true, txHash, ledger, ...extras }`
 * o
 *   `{ ok: false, error: { code, message, retryable, details? } }`
 *
 * `ignoreUnknownKeys = true` (ver [RelayerJson]) permite decodificar cualquier
 * respuesta contra [RelayerEnvelope] aunque traiga campos extra específicos
 * de un endpoint (p. ej. `merchant` solo aparece en register-merchant).
 */

/**
 * Configuración `Json` ÚNICA para hablar con el relayer: la usan el
 * `HttpClient` de `di/DataModule.kt` (serializar los bodies), [RelayerClient]
 * (decodificar las respuestas a mano, para que un 502 `text/html` o un 200
 * vacío sean un `NETWORK_ERROR` y no una excepción) y `RelayerClientTest`.
 *
 * - `ignoreUnknownKeys`: el relayer puede añadir campos sin romper la app.
 * - `explicitNulls = false`: los campos opcionales ausentes decodifican a
 *   `null` y los `null` no se serializan en los requests.
 */
val RelayerJson: Json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}

@Serializable
data class RelayerErrorBody(
    val code: String,
    val message: String,
    val retryable: Boolean = false,
    val details: JsonObject? = null,
)

/** Lo que llevan todas las respuestas del relayer. */
interface RelayerReply {
    val ok: Boolean
    val error: RelayerErrorBody?
}

@Serializable
data class RelayerEnvelope(
    override val ok: Boolean,
    val txHash: String? = null,
    val ledger: Long? = null,
    override val error: RelayerErrorBody? = null,
    // Solo /v1/faucet.
    val amountStroops: String? = null,
    val asset: String? = null,
    val method: String? = null,
    // Solo /v1/register-merchant.
    val merchant: JsonObject? = null,
    // Solo /v1/invites/redeem: el territorio de la invitación, que es el de la credencial (hex de 64).
    val territoryId: String? = null,
) : RelayerReply

/**
 * Lo que respondió el relayer a un canje (`POST /v1/invites/redeem`, [RelayerClient.redeemInvite]).
 * No lleva el código ni el mensaje del servidor: el código es un secreto al portador y el mensaje no
 * se muestra nunca.
 */
sealed interface InviteRedemption {
    /**
     * `200`: la credencial de [address][RelayerClient.redeemInvite] está emitida y [territoryId] es su
     * territorio. Repetir el mismo canje devuelve lo mismo, a veces sin [txHash] ni [ledger].
     */
    data class Redeemed(val territoryId: String, val txHash: String?, val ledger: Long?) : InviteRedemption

    /**
     * El canje no se hizo, o la respuesta no llegó. [retryable]: repetir el MISMO código con la misma
     * dirección puede salir bien (la respuesta se perdió, el relayer estaba ocupado, otra dirección lo
     * tenía reservado…); el par (código, dirección) es la llave del canje, así que el relayer devuelve
     * lo que pasó con él y nunca emite dos credenciales.
     *
     * [retryAfterSeconds]: los de `RATE_LIMITED`, si los trae. [reason]: el motivo de
     * `NOT_ISSUING_AUTHORITY`, si es uno de los que la app conoce.
     */
    data class Failed(
        val code: RaizErrorCode,
        val retryable: Boolean,
        val retryAfterSeconds: Long? = null,
        val reason: NotIssuingReason? = null,
    ) : InviteRedemption
}

/** El `details.reason` de `403 NOT_ISSUING_AUTHORITY`: por qué este relayer no emite en ese territorio. */
enum class NotIssuingReason(val wire: String) {
    /** El territorio tiene admin propio, y es él quien emite las credenciales de ese territorio. */
    TERRITORY_ADMIN("territory_admin"),

    /** El operador de Governance ya no es la cuenta del relayer: el relayer está mal configurado. */
    OPERATOR_CHANGED("operator_changed"),
    ;

    companion object {
        fun of(wire: String?): NotIssuingReason? = entries.firstOrNull { it.wire == wire }
    }
}

/**
 * Lo que respondió el relayer al pedir los recibos de un bolsillo (`POST /v1/pockets/:id/receipts`,
 * [RelayerClient.pocketReceipts]).
 */
sealed interface PocketReceipts {
    /**
     * Uno por llave. Están sin comprobar: los comprueba `ReceiptCheck`. [keyId] dice con qué clave del operador se
     * firmaron.
     */
    data class Issued(val keyId: String, val receipts: List<IssuedReceipt>) : PocketReceipts

    /** El verificador no dio por buena la atestación de este teléfono. Pedirlos otra vez casi siempre dará lo mismo. */
    data class Rejected(val reasons: List<String>, val keyIndex: Int?) : PocketReceipts

    /** No llegaron. Pedirlos otra vez es seguro. */
    data class Failed(val code: RaizErrorCode, val retryAfterSeconds: Long? = null) : PocketReceipts
}

/** Lo que respondió el relayer a un sobre (`POST /v1/envelopes`, [RelayerClient.settleEnvelope]). */
sealed interface EnvelopeSettlement {
    /**
     * Dice que está pagado. No es una prueba: antes de enseñar «Cobrado» se mira en la red. [txHash] y [ledger] son
     * `null` si lo cobró otra cuenta.
     */
    data class Paid(val txHash: String?, val ledger: Long?) : EnvelopeSettlement

    /** Este relayer dice que ese sobre no se podrá cobrar nunca. */
    data class Rejected(val code: RaizErrorCode) : EnvelopeSettlement

    /** No se cobró, o no se sabe, y todavía se puede: aquí más tarde o con otra cuenta. El contrato no paga dos veces. */
    data class NotYet(val code: RaizErrorCode, val retryAfterSeconds: Long? = null) : EnvelopeSettlement
}

/**
 * El faucet en `GET /v1/health`. El relayer manda además el saldo de la cuenta que firma
 * (`signerAssetStroops`; `adminUsdcStroops` hasta la 0.4.0). La app no lo usa y no lo lee: un campo
 * que no hace falta no puede tirar la respuesta entera cuando cambia de nombre.
 */
@Serializable
data class RelayerFaucetInfo(
    val enabled: Boolean,
    val amountStroops: String,
    val remainingToday: Int,
)

/** El pago sin señal en `GET /v1/health`. Sin [receiptKey], el relayer cobra sobres pero no firma recibos. */
@Serializable
data class RelayerPocketInfo(
    val contract: String,
    val receiptKey: String? = null,
)

/** Respuesta de `GET /v1/health` — feature-flag de la app para los flujos admin. */
@Serializable
data class RelayerHealth(
    val ok: Boolean,
    val network: String,
    val protocolVersion: Int,
    val admin: String,
    val contracts: Map<String, String>,
    val faucet: RelayerFaucetInfo,
    val limits: Map<String, Int>,
    val vaultEndpoints: Boolean,
    /** `null` si el relayer tiene apagado el pago sin señal, o es anterior a la 0.6.0. */
    val pocket: RelayerPocketInfo? = null,
    val queue: JsonObject? = null,
    val version: String,
    val uptimeSeconds: Long,
)

/**
 * La respuesta de `POST /v1/pockets/:id/receipts`. Trae también el bolsillo y las claves públicas, que aquí no se
 * leen: un recibo se comprueba con lo que el teléfono sabe que abrió.
 */
@Serializable
data class PocketReceiptsEnvelope(
    override val ok: Boolean,
    val keyId: String? = null,
    val receipts: List<IssuedReceipt>? = null,
    override val error: RelayerErrorBody? = null,
) : RelayerReply

@Serializable
data class IssuedReceipt(
    val keyIndex: Int,
    /** `A` o `B`. */
    val level: String,
    val observedLedger: Long,
    /** 64 bytes en hexadecimal. */
    val signature: String,
)

// ── Requests ─────────────────────────────────────────────────────────────

/**
 * `POST /v1/register-merchant` con el esquema 2 (relayer 0.5.0, R3, `registerMerchantV2Body`) →
 * `Pool.register_merchant(merchant, territory_id, name, category, lat_e3, lng_e3, consent)`.
 *
 * El relayer rechaza con `400` un campo de más o que falta, y también un `latE6` o un `lngE6`.
 * - [name]: `null` no va en el cuerpo ([RelayerJson] tiene `explicitNulls = false`), y el relayer
 *   manda al contrato la cadena vacía. Si va, de 2 a 40 puntos de código.
 * - [category]: un `Symbol` de Soroban, de 1 a 32 caracteres `[A-Za-z0-9_]`.
 * - [latE3] y [lngE3]: la celda en milésimas de grado, enteros (un decimal es `400`).
 * - [territoryId] y [consent]: hexadecimal de 64 caracteres; [consent] es el SHA-256 del
 *   manifiesto de consentimiento (`docs/consent/`) y tiene que estar en `CONSENT_HASHES`.
 */
@Serializable
data class RegisterMerchantRequest(
    val address: String,
    val territoryId: String,
    val name: String? = null,
    val category: String,
    val latE3: Int,
    val lngE3: Int,
    val consent: String,
)

/**
 * `POST /v1/invites/redeem`: el código de invitación y la dirección que recibe la credencial. El
 * territorio no va: sale de la invitación. [code] es un secreto al portador, y por eso no sale en
 * [toString].
 */
@Serializable
data class RedeemInviteRequest(
    val code: String,
    val address: String,
) {
    override fun toString(): String = "RedeemInviteRequest(address=$address)"
}

/** `POST /v1/pockets/:id/receipts`: el paquete de atestación de las llaves del bolsillo, en base64. */
@Serializable
data class PocketReceiptsRequest(
    val bundle: String,
)

/** `POST /v1/envelopes`: los campos de un sobre y su firma, y nada más. El relayer rechaza un campo de más. */
@Serializable
data class SettleEnvelopeRequest(
    val contract: String,
    val pocketId: String,
    val keyIndex: Int,
    val merchant: String,
    /** i128 en stroops, como string decimal. */
    val amount: String,
    val contribute: Boolean,
    val signature: String,
)

/** `POST /v1/faucet` → 20 USDC de Blend a `address` (G… payment / C… sac_transfer). */
@Serializable
data class FaucetRequest(
    val address: String,
)

/** `POST /v1/vault/deposit` → `Pool.deposit_idle_to_vault(admin, barrio_id, amount)`. */
@Serializable
data class VaultDepositRequest(
    val barrioId: String,
    /** i128 en stroops, como string decimal (ver README § vault). */
    val amountStroops: String,
)

/** `POST /v1/vault/redeem` → `Pool.redeem_from_vault(admin, barrio_id, shares)`. */
@Serializable
data class VaultRedeemRequest(
    val barrioId: String,
    /** i128, como string decimal. */
    val shares: String,
)
