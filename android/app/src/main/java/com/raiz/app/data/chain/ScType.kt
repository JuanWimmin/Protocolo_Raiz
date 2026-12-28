package com.raiz.app.data.chain

import com.soneso.stellar.sdk.xdr.SCAddressXdr
import com.soneso.stellar.sdk.xdr.SCValTypeXdr
import com.soneso.stellar.sdk.xdr.SCValXdr

/**
 * Tipo de un valor de contrato, con la gramática de la interfaz que exporta cada Wasm
 * (`raiz-interface/1`: `"address"`, `"i128"`, `{"bytes_n": {"n": 32}}`, `{"vec": …}`,
 * `{"udt": {"name": …}}`…).
 *
 * Las firmas de [FunctionSpec], [StructSpec] y [EventSpec] se escriben con estos tipos, y el test
 * de interfaz las compara con los JSON que exportan los contratos: si un contrato cambia un nombre
 * o un tipo, ese test falla.
 */
sealed interface ScType {
    data object Address : ScType
    data object Bool : ScType
    data object I32 : ScType
    data object U32 : ScType
    data object U64 : ScType
    data object I128 : ScType

    /** `"string"` de la interfaz. */
    data object Str : ScType

    /** `"symbol"` de la interfaz. */
    data object Sym : ScType
    data object Void : ScType
    data class BytesN(val n: Int) : ScType
    data class Vec(val element: ScType) : ScType
    data class Option(val value: ScType) : ScType

    /** Un tipo propio del contrato (struct o enum): lo comprueba su decodificador. */
    data class Udt(val name: String) : ScType

    /**
     * ¿Tiene [value] la forma de este tipo? Una dirección tiene que ser de cuenta (`G…`) o de
     * contrato (`C…`). De un `udt` solo mira que sea un mapa o un vector: el resto lo comprueba
     * su decodificador ([StructSpec], [UnionSpec]).
     */
    fun accepts(value: SCValXdr): Boolean = when (this) {
        Address -> {
            val address = (value as? SCValXdr.Address)?.value
            address is SCAddressXdr.AccountId || address is SCAddressXdr.ContractId
        }
        Bool -> value is SCValXdr.B
        I32 -> value is SCValXdr.I32
        U32 -> value is SCValXdr.U32
        U64 -> value is SCValXdr.U64
        I128 -> value is SCValXdr.I128
        Str -> value is SCValXdr.Str
        Sym -> value is SCValXdr.Sym
        Void -> value is SCValXdr.Void && value.discriminant == SCValTypeXdr.SCV_VOID
        is BytesN -> (value as? SCValXdr.Bytes)?.value?.value?.size == n
        is Vec -> {
            val items = (value as? SCValXdr.Vec)?.value?.value
            items != null && items.all { element.accepts(it) }
        }
        is Option -> Void.accepts(value) || this.value.accepts(value)
        is Udt -> (value is SCValXdr.Map && value.value != null) || (value is SCValXdr.Vec && value.value != null)
    }
}

/** Un argumento de función o un campo de struct o de evento: nombre y tipo. */
data class Param(val name: String, val type: ScType)

/**
 * Una función de contrato tal como la invoca la app: nombre, argumentos en orden y tipo del
 * retorno. [fallible]: la función devuelve `Result<output, Error>` (el error llega como fallo de
 * la llamada, con su número).
 */
class FunctionSpec(
    val name: String,
    val inputs: List<Param>,
    val output: ScType,
    val fallible: Boolean,
) {
    /**
     * La llamada con estos valores, en el orden de [inputs]. Cada valor tiene que tener la forma de
     * su tipo: si no, es un error del programa ([IllegalArgumentException]), no de la red.
     */
    fun call(contractId: String, vararg values: SCValXdr): ContractCall {
        require(values.size == inputs.size) {
            "$name recibe ${inputs.size} argumentos y se le pasaron ${values.size}"
        }
        val args = inputs.zip(values.toList()).map { (param, value) ->
            require(param.type.accepts(value)) {
                "$name.${param.name}: se esperaba ${param.type} y llegó ${value.discriminant}"
            }
            CallArg(param.name, value)
        }
        return ContractCall(contractId, name, args)
    }

    override fun toString(): String = "FunctionSpec($name)"
}

/**
 * Un struct de contrato: en XDR es un mapa con una clave `Symbol` por campo. [read] acepta solo la
 * forma exacta: los mismos campos, ni uno más ni uno menos, cada uno con su tipo.
 */
class StructSpec(val name: String, val fields: List<Param>) {
    fun read(value: SCValXdr): Fields {
        val map = ScRead.map(value, name)
        return Fields(name, ScRead.exactFields(map, fields, name))
    }

    override fun toString(): String = "StructSpec($name)"
}

/**
 * Un enum de contrato: en XDR, un vector con el símbolo del caso y, si ese caso lleva un dato, el dato
 * detrás. [data] dice de qué tipo es, en los casos que lo llevan.
 */
class UnionSpec(val name: String, val cases: List<String>, val data: Map<String, ScType> = emptyMap()) {
    fun read(value: SCValXdr): String = readCase(value).first

    /** El caso y su dato, o `null` si no lleva. */
    fun readCase(value: SCValXdr): Pair<String, SCValXdr?> {
        val items = ScRead.vec(value, name)
        val first = items.firstOrNull() ?: throw ScParseException("$name: el vector está vacío")
        val case = ScRead.symbol(first, name)
        if (case !in cases) throw ScParseException("$name: caso desconocido \"$case\"")
        val expected = listOfNotNull(data[case])
        val carried = items.drop(1)
        if (carried.size != expected.size || !expected.zip(carried).all { (type, item) -> type.accepts(item) }) {
            throw ScParseException("$name.$case: se esperaba $expected y llegó ${carried.map { it.discriminant }}")
        }
        return case to carried.firstOrNull()
    }

    override fun toString(): String = "UnionSpec($name)"
}

/**
 * Un evento `#[contractevent]` con datos en mapa: el primer tema es [prefix], le siguen los campos
 * de [topics] en orden y el resto va en un mapa por nombre de campo. [read] acepta solo esa forma
 * y solo si lo emitió [expectedContract].
 */
class EventSpec(
    val name: String,
    val prefix: String,
    val topics: List<Param>,
    val data: List<Param>,
) {
    fun read(event: ContractEvent, expectedContract: String): Fields {
        if (event.contractId != expectedContract) {
            throw ScParseException("$prefix: lo emitió ${event.contractId} y se esperaba $expectedContract")
        }
        if (event.topics.size != topics.size + 1) {
            throw ScParseException("$prefix: tiene ${event.topics.size} temas y se esperaban ${topics.size + 1}")
        }
        val first = ScRead.symbol(event.topics[0], "$prefix.tema 0")
        if (first != prefix) throw ScParseException("$prefix: el primer tema es \"$first\"")
        val values = LinkedHashMap<String, SCValXdr>()
        topics.forEachIndexed { index, param ->
            val topic = event.topics[index + 1]
            if (!param.type.accepts(topic)) {
                throw ScParseException("$prefix.${param.name}: se esperaba ${param.type} y llegó ${topic.discriminant}")
            }
            values[param.name] = topic
        }
        val map = ScRead.map(event.data, "$prefix.datos")
        values.putAll(ScRead.exactFields(map, data, "$prefix.datos"))
        return Fields(prefix, values)
    }

    override fun toString(): String = "EventSpec($prefix)"
}

/** Los campos ya comprobados de un struct o de un evento, por nombre. */
class Fields(private val owner: String, private val values: Map<String, SCValXdr>) {
    operator fun get(name: String): SCValXdr =
        values[name] ?: throw ScParseException("$owner: falta el campo $name")

    fun label(name: String): String = "$owner.$name"
}
