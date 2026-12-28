package com.raiz.app.data.chain

import com.ionspin.kotlin.bignum.integer.BigInteger
import com.soneso.stellar.sdk.Address
import com.soneso.stellar.sdk.StrKey
import com.soneso.stellar.sdk.scval.Scv
import com.soneso.stellar.sdk.xdr.SCAddressXdr
import com.soneso.stellar.sdk.xdr.SCValXdr

/** Un valor que no tiene la forma exacta que declara la interfaz v2. El texto es diagnóstico. */
class ScParseException(message: String) : Exception(message)

/**
 * Lectura estricta de valores `SCVal`: cada función acepta un solo tipo XDR y lo que no cuadra es
 * [ScParseException], nunca un valor por defecto. [what] nombra el campo en el diagnóstico.
 */
internal object ScRead {
    /** Una dirección de cuenta (`G…`) o de contrato (`C…`); ninguna otra clase de dirección. */
    fun address(value: SCValXdr, what: String): String {
        val address = (value as? SCValXdr.Address)?.value ?: throw wrong(what, "una dirección", value)
        if (address !is SCAddressXdr.AccountId && address !is SCAddressXdr.ContractId) {
            throw ScParseException("$what: dirección de una clase que la app no usa (${address::class.simpleName})")
        }
        return Address.fromSCAddress(address).toString()
    }

    /** Un monto `i128`: tiene que caber en un `Long` y no ser negativo. */
    fun amount(value: SCValXdr, what: String): Long {
        val parts = (value as? SCValXdr.I128)?.value ?: throw wrong(what, "un i128", value)
        val hi = parts.hi.value
        val lo = parts.lo.value
        if (hi != 0L || lo > Long.MAX_VALUE.toULong()) {
            throw ScParseException("$what: monto fuera de 0..${Long.MAX_VALUE} (hi=$hi, lo=$lo)")
        }
        return lo.toLong()
    }

    /** Un `u64` que cabe en un `Long`. */
    fun u64(value: SCValXdr, what: String): Long {
        val number = (value as? SCValXdr.U64)?.value?.value ?: throw wrong(what, "un u64", value)
        if (number > Long.MAX_VALUE.toULong()) throw ScParseException("$what: u64 fuera de rango: $number")
        return number.toLong()
    }

    fun u32(value: SCValXdr, what: String): Long =
        ((value as? SCValXdr.U32)?.value?.value ?: throw wrong(what, "un u32", value)).toLong()

    fun i32(value: SCValXdr, what: String): Int =
        (value as? SCValXdr.I32)?.value?.value ?: throw wrong(what, "un i32", value)

    fun bool(value: SCValXdr, what: String): Boolean =
        (value as? SCValXdr.B)?.value ?: throw wrong(what, "un bool", value)

    fun string(value: SCValXdr, what: String): String =
        (value as? SCValXdr.Str)?.value?.value ?: throw wrong(what, "un string", value)

    fun symbol(value: SCValXdr, what: String): String =
        (value as? SCValXdr.Sym)?.value?.value ?: throw wrong(what, "un símbolo", value)

    /** Un `BytesN<32>`, en hexadecimal en minúsculas. */
    fun bytes32(value: SCValXdr, what: String): String = bytes(value, 32, what)

    /** Un `BytesN<size>`, en hexadecimal en minúsculas. */
    fun bytes(value: SCValXdr, size: Int, what: String): String {
        val bytes = (value as? SCValXdr.Bytes)?.value?.value ?: throw wrong(what, "BytesN<$size>", value)
        if (bytes.size != size) throw ScParseException("$what: ${bytes.size} bytes y se esperaban $size")
        return bytes.toHex()
    }

    fun vec(value: SCValXdr, what: String): List<SCValXdr> =
        (value as? SCValXdr.Vec)?.value?.value ?: throw wrong(what, "un vector", value)

    fun void(value: SCValXdr, what: String) {
        if (!ScType.Void.accepts(value)) throw wrong(what, "void", value)
    }

    /** Un `Option<T>`: `null` si es `Void`. */
    fun option(value: SCValXdr): SCValXdr? = if (ScType.Void.accepts(value)) null else value

    /** Un mapa con claves `Symbol`, sin claves repetidas. */
    fun map(value: SCValXdr, what: String): Map<String, SCValXdr> {
        val entries = (value as? SCValXdr.Map)?.value?.value ?: throw wrong(what, "un mapa", value)
        val fields = LinkedHashMap<String, SCValXdr>()
        for (entry in entries) {
            val key = (entry.key as? SCValXdr.Sym)?.value?.value
                ?: throw ScParseException("$what: una clave no es un símbolo (${entry.key.discriminant})")
            if (fields.put(key, entry.`val`) != null) throw ScParseException("$what: la clave $key está repetida")
        }
        return fields
    }

    /** Los campos de [map]: exactamente los de [fields], cada uno con la forma de su tipo. */
    fun exactFields(map: Map<String, SCValXdr>, fields: List<Param>, what: String): Map<String, SCValXdr> {
        val wanted = fields.map { it.name }.toSet()
        val extra = map.keys - wanted
        val missing = wanted - map.keys
        if (extra.isNotEmpty() || missing.isNotEmpty()) {
            throw ScParseException("$what: sobran $extra y faltan $missing")
        }
        for (param in fields) {
            val field = map.getValue(param.name)
            if (!param.type.accepts(field)) {
                throw ScParseException("$what.${param.name}: se esperaba ${param.type} y llegó ${field.discriminant}")
            }
        }
        return map
    }

    private fun wrong(what: String, expected: String, value: SCValXdr) =
        ScParseException("$what: se esperaba $expected y llegó ${value.discriminant}")
}

/**
 * Construcción de argumentos `SCVal`. Un valor que no se puede representar (una dirección que no es
 * `G…` ni `C…` con su suma de control, un hexadecimal de otro largo, un número fuera del
 * rango del tipo) es [IllegalArgumentException]: el cliente lo devuelve como dato no válido. El mensaje
 * va al registro, así que no lleva el valor.
 */
internal object ScWrite {
    private val HEX = Regex("[0-9a-fA-F]*")

    fun address(strKey: String): SCValXdr {
        require(isAccount(strKey) || isContract(strKey)) { "dirección no válida" }
        return Address(strKey).toSCVal()
    }

    fun bytes32(hex: String): SCValXdr = bytes(hex, 32)

    /** Un `BytesN<size>`. */
    fun bytes(hex: String, size: Int): SCValXdr {
        require(hex.length == 2 * size && HEX.matches(hex)) { "se esperaban ${2 * size} hexadecimales y llegaron ${hex.length} caracteres" }
        return Scv.toBytes(hex.hexToBytes())
    }

    fun i128(value: Long): SCValXdr = Scv.toInt128(BigInteger.fromLong(value))

    fun u64(value: Long): SCValXdr {
        require(value >= 0) { "u64 negativo: $value" }
        return Scv.toUint64(value.toULong())
    }

    fun u32(value: Long): SCValXdr {
        require(value in 0..U32_MAX) { "fuera del rango de u32: $value" }
        return Scv.toUint32(value.toUInt())
    }

    fun bool(value: Boolean): SCValXdr = Scv.toBoolean(value)

    fun string(value: String): SCValXdr = Scv.toString(value)

    fun symbol(value: String): SCValXdr = Scv.toSymbol(value)

    const val U32_MAX = 0xFFFF_FFFFL
}

/** ¿Es una dirección de cuenta `G…` válida, con su suma de control? */
internal fun isAccount(strKey: String): Boolean = try {
    StrKey.isValidEd25519PublicKey(strKey)
} catch (e: Exception) {
    false
}

/** ¿Es una dirección de contrato `C…` válida, con su suma de control? */
internal fun isContract(strKey: String): Boolean = try {
    StrKey.isValidContract(strKey)
} catch (e: Exception) {
    false
}

internal fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it.toInt() and 0xFF) }

internal fun String.hexToBytes(): ByteArray {
    require(length % 2 == 0) { "hexadecimal de longitud impar" }
    return ByteArray(length / 2) { index -> substring(index * 2, index * 2 + 2).toInt(16).toByte() }
}
