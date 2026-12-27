package com.raiz.app.data.pocket

import com.raiz.app.data.chain.ScWrite
import com.raiz.app.data.chain.hexToBytes
import com.soneso.stellar.sdk.xdr.toXdrBase64
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Base64

// Las piezas de los mensajes de docs/protocol/pocket-envelope-v1.md: enteros en big-endian y de ancho fijo. Lo que
// no cabe es IllegalArgumentException: nunca se recorta. Lo que no es un mensaje (claves, firmas, identificadores)
// viaja por la app en hexadecimal, como los demás bytes de los contratos.

internal fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

/** Los [size] bytes que dice [hex]. */
internal fun bytes(hex: String, size: Int): ByteArray {
    require(hex.length == 2 * size && hex.all { it in "0123456789abcdef" }) { "se esperaban $size bytes en hexadecimal" }
    return hex.hexToBytes()
}

internal fun u32(value: Long): ByteArray {
    require(value in 0..ScWrite.U32_MAX) { "fuera del rango de u32: $value" }
    return ByteBuffer.allocate(4).putInt(value.toInt()).array()
}

/** Un monto como va en el QR, en 8 bytes. */
internal fun i64(amount: Long): ByteArray {
    require(amount > 0) { "el monto $amount no es mayor que cero" }
    return ByteBuffer.allocate(8).putLong(amount).array()
}

/** El mismo monto como lo lleva el contrato, en 16 bytes. */
internal fun i128(amount: Long): ByteArray = ByteArray(8) + i64(amount)

internal fun flag(value: Boolean): ByteArray = byteArrayOf(if (value) 1 else 0)

/** El XDR de `ScVal::Address`: 44 bytes para una cuenta y 40 para un contrato. Las demás direcciones no valen. */
internal fun addressXdr(address: String): ByteArray = Base64.getDecoder().decode(ScWrite.address(address).toXdrBase64())
