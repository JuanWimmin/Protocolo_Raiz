package com.raiz.app.data.pocket

import com.raiz.app.data.chain.toHex
import kotlinx.serialization.Serializable

/**
 * Un bolsillo concreto: en qué red, en qué contrato y cuál. [pocketId] son 32 bytes en hexadecimal.
 *
 * Los formatos de este paquete son los de `docs/protocol/pocket-envelope-v1.md`. `PocketVectorsTest` los comprueba
 * con los mismos vectores que pasa el contrato.
 */
data class PocketRef(val networkPassphrase: String, val contract: String, val pocketId: String) {
    /** Lo que comparten el sobre, el recibo y el reto de la atestación. */
    internal fun toBytes(): ByteArray = sha256(networkPassphrase.toByteArray()) + addressXdr(contract) + bytes(pocketId, 32)
}

/** Un sobre: con qué llave del bolsillo se paga, a quién, cuánto y si añade el aporte. */
@Serializable
data class Envelope(val keyIndex: Int, val merchant: String, val amount: Long, val contribute: Boolean) {
    /** Lo que firma la llave. Al Keystore se le da esto y no el digest: el SHA-256 lo calcula él. */
    fun message(pocket: PocketRef): ByteArray =
        DOMAIN.toByteArray() +
            pocket.toBytes() +
            u32(keyIndex.toLong()) +
            addressXdr(merchant) +
            i128(amount) +
            flag(contribute)

    /** El identificador del sobre: lo que guarda el contrato al pagarlo. */
    fun digest(pocket: PocketRef): String = sha256(message(pocket)).toHex()

    private companion object {
        const val DOMAIN = "RAIZ/POCKET/ENVELOPE/v1"
    }
}
