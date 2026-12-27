package com.raiz.app.data.pocket

import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.ECFieldFp
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec

/**
 * La firma de un sobre: ECDSA P-256 con SHA-256, como la pide la red. Son r ‖ s, 64 bytes en hexadecimal, con s en
 * la mitad baja: si r ‖ s vale, r ‖ (n − s) también, y la red solo admite una de las dos.
 */
object EnvelopeSignature {
    private val curve: ECParameterSpec = AlgorithmParameters.getInstance("EC").run {
        init(ECGenParameterSpec("secp256r1"))
        getParameterSpec(ECParameterSpec::class.java)
    }
    private val order: BigInteger = curve.order
    private val halfOrder: BigInteger = order.shiftRight(1)

    /**
     * La firma que da el Keystore, que llega en DER y con s en cualquiera de las dos mitades. DER solo tiene una forma
     * de escribir cada firma: si al volver a escribir lo leído no salen los mismos bytes, [IllegalArgumentException].
     */
    fun fromDer(der: ByteArray): String {
        val endOfR = 4 + (der.getOrElse(3) { 0 }.toInt() and 0xFF)
        val r = der.unsigned(4, endOfR)
        val s = der.unsigned(endOfR + 2, der.size)
        require(isScalar(r) && isScalar(s) && toDer(r, s).contentEquals(der)) { "no es una firma en DER" }
        return hex32(r) + hex32(if (s > halfOrder) order - s else s)
    }

    /** ¿Firmó [message] la llave de [publicKey], que son 65 bytes sin comprimir en hexadecimal? */
    fun verify(publicKey: String, message: ByteArray, signature: String): Boolean {
        val rs = bytes(signature, 64)
        val r = rs.unsigned(0, 32)
        val s = rs.unsigned(32, 64)
        val point = point(publicKey) ?: return false
        return s <= halfOrder && Signature.getInstance("SHA256withECDSA").run {
            initVerify(KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(point, curve)))
            update(message)
            verify(toDer(r, s))
        }
    }

    /**
     * El punto de la curva que dice una clave, o `null` si no dice ninguno. Hay que mirarlo antes: el contrato abre
     * bolsillos con cualquier clave, y con una mala la criptografía de Android no dice que no, lanza una excepción.
     */
    internal fun point(publicKey: String): ECPoint? {
        val key = bytes(publicKey, 65)
        val x = key.unsigned(1, 33)
        val y = key.unsigned(33, 65)
        val p = (curve.curve.field as ECFieldFp).p
        val onCurve = (y * y - (x * x + curve.curve.a) * x - curve.curve.b).mod(p).signum() == 0
        return if (key[0] == UNCOMPRESSED && x < p && y < p && onCurve) ECPoint(x, y) else null
    }

    private fun isScalar(value: BigInteger): Boolean = value.signum() > 0 && value < order

    /** El entero sin signo de esos bytes, o cero si no los hay. */
    private fun ByteArray.unsigned(from: Int, to: Int): BigInteger =
        if (from < to && to <= size) BigInteger(1, copyOfRange(from, to)) else BigInteger.ZERO

    private fun toDer(r: BigInteger, s: BigInteger): ByteArray {
        val integers = derInteger(r) + derInteger(s)
        return byteArrayOf(0x30, integers.size.toByte()) + integers
    }

    /** `toByteArray` ya da el entero como lo pide DER: lo más corto posible, y con un 00 delante si parece negativo. */
    private fun derInteger(value: BigInteger): ByteArray {
        val content = value.toByteArray()
        return byteArrayOf(0x02, content.size.toByte()) + content
    }

    private fun hex32(value: BigInteger): String = value.toString(16).padStart(64, '0')

    private const val UNCOMPRESSED: Byte = 4
}
