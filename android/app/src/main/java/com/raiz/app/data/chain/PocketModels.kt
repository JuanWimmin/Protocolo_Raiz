package com.raiz.app.data.chain

import kotlinx.serialization.Serializable

/** La configuración del contrato `pocket`. [contributionBps]: el aporte, en puntos básicos (200 es el 2 %). */
data class PocketConfig(val admin: String, val pool: String, val asset: String, val contributionBps: Long)

/** Con qué se abre un bolsillo. Los plazos son ledgers, y el último de cada uno todavía vale. */
@Serializable
data class PocketTerms(
    /** 32 bytes al azar, en hexadecimal. */
    val pocketId: String,
    /** Las claves con las que se firmará cada sobre: 65 bytes sin comprimir, en hexadecimal. El índice de una llave es su sitio. */
    val publicKeys: List<String>,
    /** Lo más que paga cada sobre, sin el aporte. */
    val cap: Long,
    /** Hasta cuándo acepta un sobre un comercio sin señal. */
    val validUntil: Long,
    /** Hasta cuándo se puede cobrar un sobre. Después se recupera lo que sobre. */
    val redeemUntil: Long,
    /** El SHA-256 del paquete de atestación, en hexadecimal. */
    val attestationHash: String,
)

/** Cómo estaba un bolsillo en el ledger [ledger]. Uno vencido sigue [PocketState.OPEN] hasta que se reembolsa. */
data class PocketStatus(
    val ledger: Long,
    val state: PocketState,
    val asset: String,
    val cap: Long,
    /** Lo que queda bloqueado. */
    val remaining: Long,
    val validUntil: Long,
    val redeemUntil: Long,
    val attestationHash: String,
    val keys: List<KeyStatus>,
)

enum class PocketState { OPEN, REFUNDED }

data class KeyStatus(val publicKey: String, val state: KeyState)

sealed interface KeyState {
    data object Unused : KeyState

    /** Pagó el sobre de este [digest]. Si no es el mío, cobró otro. */
    data class Redeemed(val digest: String) : KeyState

    data object Refunded : KeyState
}

/** Cómo acabó una apertura. */
sealed interface PocketOpening {
    /** Se envió. Confirmada, trae lo que quedó bloqueado. */
    data class Sent(val outcome: TxOutcome<Long>) : PocketOpening

    /**
     * No hizo falta: ya lo había abierto esta misma cuenta, en un intento del que no llegó la respuesta. En la red está
     * con los datos de aquel intento.
     */
    data object AlreadyMine : PocketOpening
}

/** El cobro de un sobre, según el evento `pocket_redeemed`. [contribution] es la cifra que manda, no la que calculó el teléfono. */
data class Redemption(
    val merchant: String,
    val keyIndex: Int,
    val amount: Long,
    val contribution: Long,
    val digest: String,
)
