package com.raiz.app.data.pocket

import kotlinx.serialization.Serializable

/** Qué impide que una llave firme dos sobres: en A, el hardware del teléfono; en B, solo el sistema operativo. */
enum class AttestationLevel(internal val code: Byte) { A(1), B(2) }

/**
 * Lo que el operador firma sobre una llave del bolsillo, para que el comercio la compruebe sin señal: lo que vio en la
 * cadena en [observedLedger] y el nivel que dio su atestación. No confirma ningún pago.
 */
@Serializable
data class Receipt(
    /** 65 bytes sin comprimir, en hexadecimal. */
    val publicKey: String,
    val cap: Long,
    val validUntil: Long,
    val redeemUntil: Long,
    val level: AttestationLevel,
    val observedLedger: Long,
) {
    /** Los 264 bytes que se firman con Ed25519, sin pasarlos antes por un hash. */
    fun statement(pocket: PocketRef, asset: String, keyIndex: Int): ByteArray =
        DOMAIN.toByteArray() +
            pocket.toBytes() +
            addressXdr(asset) +
            u32(keyIndex.toLong()) +
            bytes(publicKey, 65) +
            i128(cap) +
            u32(validUntil) +
            u32(redeemUntil) +
            level.code +
            u32(observedLedger)

    private companion object {
        const val DOMAIN = "RAIZ/POCKET/RECEIPT/v1"
    }
}
