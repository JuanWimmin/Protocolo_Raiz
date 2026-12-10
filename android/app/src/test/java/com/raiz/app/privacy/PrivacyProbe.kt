package com.raiz.app.privacy

import com.soneso.stellar.sdk.Address
import com.soneso.stellar.sdk.xdr.SCValXdr
import java.lang.reflect.Modifier
import java.math.BigDecimal
import java.math.BigInteger
import java.util.IdentityHashMap
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Lo que los tests de la frontera de privacidad buscan en lo que sale de la app y en lo que guarda:
 * números que dicen una coordenada con más precisión que la celda, y direcciones dentro de un `SCVal`.
 * Una cadena cuenta como número solo si entera lo es: los hex y las direcciones no aportan cifras.
 */
object PrivacyProbe {

    /** Los números de un JSON: los números y las cadenas que son un número. */
    fun numbers(json: JsonElement): List<BigDecimal> = when (json) {
        is JsonObject -> json.values.flatMap(::numbers)
        is JsonArray -> json.flatMap(::numbers)
        JsonNull -> emptyList()
        is JsonPrimitive -> listOfNotNull(json.content.toBigDecimalOrNull())
    }

    /** Los números de un `SCVal`: enteros de todos los tamaños y cadenas, dentro de vectores y mapas. */
    fun numbers(value: SCValXdr): List<BigDecimal> = when (value) {
        is SCValXdr.I32 -> listOf(BigDecimal(value.value.value))
        is SCValXdr.U32 -> listOf(BigDecimal(value.value.value.toLong()))
        is SCValXdr.I64 -> listOf(BigDecimal(value.value.value))
        is SCValXdr.U64 -> listOf(BigDecimal(value.value.value.toString()))
        is SCValXdr.I128 -> listOf(BigDecimal(BigInteger.valueOf(value.value.hi.value).shiftLeft(64).add(BigInteger(value.value.lo.value.toString()))))
        is SCValXdr.U128 -> listOf(BigDecimal(BigInteger(value.value.hi.value.toString()).shiftLeft(64).add(BigInteger(value.value.lo.value.toString()))))
        is SCValXdr.Str -> listOfNotNull(value.value.value.toBigDecimalOrNull())
        is SCValXdr.Sym -> listOfNotNull(value.value.value.toBigDecimalOrNull())
        is SCValXdr.Vec -> value.value?.value.orEmpty().flatMap(::numbers)
        is SCValXdr.Map -> value.value?.value.orEmpty().flatMap { numbers(it.key) + numbers(it.`val`) }
        else -> emptyList()
    }

    /**
     * Los números que guarda un objeto de la app, campo a campo y a cualquier profundidad (listas,
     * mapas y otros objetos de `com.raiz.app`): enteros, decimales y cadenas que son un número.
     */
    fun fieldNumbers(root: Any?): List<BigDecimal> {
        val found = mutableListOf<BigDecimal>()
        val seen = IdentityHashMap<Any, Unit>()
        fun visit(value: Any?) {
            when (value) {
                null, is Boolean, is Char, is Enum<*> -> Unit
                is Double -> if (value.isFinite()) found += BigDecimal.valueOf(value)
                is Float -> if (value.isFinite()) found += BigDecimal(value.toString())
                is BigDecimal -> found += value
                is BigInteger -> found += BigDecimal(value)
                is Int, is Long, is Short, is Byte -> found += BigDecimal(value.toString())
                is CharSequence -> value.toString().toBigDecimalOrNull()?.let { found += it }
                is Iterable<*> -> value.forEach(::visit)
                is Map<*, *> -> value.forEach { (key, item) -> visit(key); visit(item) }
                is Array<*> -> value.forEach(::visit)
                else -> if (value.javaClass.name.startsWith("com.raiz.app.") && seen.put(value, Unit) == null) {
                    generateSequence<Class<*>>(value.javaClass) { it.superclass }
                        .takeWhile { it.name.startsWith("com.raiz.app.") }
                        .flatMap { it.declaredFields.asSequence() }
                        .filter { !Modifier.isStatic(it.modifiers) }
                        .forEach { field ->
                            field.isAccessible = true
                            visit(field.get(value))
                        }
                }
            }
        }
        visit(root)
        return found
    }

    /**
     * Los números de [numbers] que dicen [coordinate] con más de tres decimales: los que, leídos en
     * alguna escala (n·10⁻ᵏ, k de 0 a 9: millonésimas, grados con decimales y lo que haya entre
     * medias), tienen más de tres decimales y coinciden con la coordenada hasta su última cifra. La
     * celda (milésimas) nunca casa: le sobran decimales o le faltan.
     */
    fun leaks(numbers: List<BigDecimal>, coordinate: BigDecimal): List<BigDecimal> =
        numbers.filter { n ->
            (0..9).any { k ->
                val read = n.movePointLeft(k).stripTrailingZeros()
                read.scale() > 3 && (read - coordinate).abs() < BigDecimal.ONE.movePointLeft(read.scale())
            }
        }

    /** Las direcciones (`G…`, `C…`) que hay dentro de un `SCVal`, a cualquier profundidad. */
    fun addresses(value: SCValXdr): List<String> = when (value) {
        is SCValXdr.Address -> listOf(Address.fromSCVal(value).getEncodedAddress())
        is SCValXdr.Vec -> value.value?.value.orEmpty().flatMap(::addresses)
        is SCValXdr.Map -> value.value?.value.orEmpty().flatMap { addresses(it.key) + addresses(it.`val`) }
        else -> emptyList()
    }

    /** Las cadenas y símbolos que hay dentro de un `SCVal`. */
    fun texts(value: SCValXdr): List<String> = when (value) {
        is SCValXdr.Str -> listOf(value.value.value)
        is SCValXdr.Sym -> listOf(value.value.value)
        is SCValXdr.Vec -> value.value?.value.orEmpty().flatMap(::texts)
        is SCValXdr.Map -> value.value?.value.orEmpty().flatMap { texts(it.key) + texts(it.`val`) }
        else -> emptyList()
    }

    /** true si [needle] aparece seguida dentro de [haystack]. */
    fun contains(haystack: ByteArray, needle: ByteArray): Boolean =
        needle.isNotEmpty() && (0..haystack.size - needle.size).any { start ->
            needle.indices.all { haystack[start + it] == needle[it] }
        }
}
