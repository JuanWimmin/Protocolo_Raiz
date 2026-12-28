package com.raiz.app.data.chain

import com.ionspin.kotlin.bignum.integer.BigInteger
import com.raiz.app.data.model.RaizResult
import com.soneso.stellar.sdk.Address
import com.soneso.stellar.sdk.StrKey
import com.soneso.stellar.sdk.scval.Scv
import com.soneso.stellar.sdk.xdr.SCValXdr
import com.soneso.stellar.sdk.xdr.fromXdrBase64
import com.soneso.stellar.sdk.xdr.toXdrBase64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Los JSON de la interfaz v2 y los vectores, copiados byte a byte en `src/test/resources/raiz-v2/`
 * desde el paquete regenerado para C1 (generado el 2026-12-09 desde `main` del monorepo en b828ee0,
 * con C3 a C6 fusionados; sustituye al de b7790b9):
 *  - `interface/<contrato>.json`: la interfaz que declara cada Wasm (`stellar contract info
 *    interface` sobre los Wasm compilados, esquema `raiz-interface/1`). Desde C6 trae en los cinco
 *    `upgrade(new_wasm_hash)`, `version()` y el evento `upgraded`. `pocket.json` es la de `pocket`, que
 *    se despliega aparte: sale del contrato desplegado en testnet, con el mismo formato;
 *  - `vectors/<nombre>.json`: copia de `contracts/vectors/` de ese commit (los genera el test
 *    `raiz-vectors` con los contratos de verdad).
 * `.gitattributes` los deja en LF, como `contracts/vectors/`, para que la copia siga siendo byte a
 * byte también en Windows. Un job de CI comprobará que son iguales a los del repo de contratos.
 */
object V2Fixtures {
    val CONTRACTS = listOf("pool", "governance", "treasury", "rewards", "yield_adapter")

    fun text(path: String): String =
        V2Fixtures::class.java.classLoader!!.getResource("raiz-v2/$path")?.readText()
            ?: error("falta el recurso raiz-v2/$path")

    fun json(path: String): JsonObject = Json.parseToJsonElement(text(path)).jsonObject

    fun scVal(xdr: String): SCValXdr = SCValXdr.fromXdrBase64(xdr)

    /** Igualdad de valores `SCVal` por su XDR (los `ByteArray` de dentro no se comparan por contenido). */
    fun same(a: SCValXdr, b: SCValXdr): Boolean = a.toXdrBase64() == b.toXdrBase64()

    fun JsonElement.str(): String = jsonPrimitive.content

    fun JsonObject.obj(key: String): JsonObject = getValue(key).jsonObject

    fun JsonObject.arr(key: String): JsonArray = getValue(key).jsonArray

    // ── Interfaz exportada ────────────────────────────────────────────────────────────────────

    data class ExportedFunction(val name: String, val inputs: List<Param>, val output: ScType, val fallible: Boolean)

    data class ExportedEvent(val name: String, val prefix: List<String>, val topics: List<Param>, val data: List<Param>, val dataFormat: String)

    class ExportedInterface(
        val contract: String,
        val functions: Map<String, ExportedFunction>,
        val structs: Map<String, List<Param>>,
        val unions: Map<String, List<String>>,
        /** De cada enum, los casos que llevan un dato y de qué tipo es. */
        val unionData: Map<String, Map<String, ScType>>,
        val events: Map<String, ExportedEvent>,
        val errors: Map<Long, String>,
    )

    private val cache = mutableMapOf<String, ExportedInterface>()

    fun exported(contract: String): ExportedInterface = cache.getOrPut(contract) { parseInterface(contract) }

    private fun parseInterface(contract: String): ExportedInterface {
        val doc = json("interface/$contract.json")
        check(doc.getValue("schema").str() == "raiz-interface/1") { "$contract: esquema inesperado" }
        check(doc.getValue("contract").str() == contract) { "$contract: contrato inesperado" }
        val functions = linkedMapOf<String, ExportedFunction>()
        val structs = linkedMapOf<String, List<Param>>()
        val unions = linkedMapOf<String, List<String>>()
        val unionData = linkedMapOf<String, Map<String, ScType>>()
        val events = linkedMapOf<String, ExportedEvent>()
        val errors = linkedMapOf<Long, String>()
        for (entry in doc.arr("entries").map { it.jsonObject }) {
            val (kind, body) = entry.entries.single()
            val o = body.jsonObject
            when (kind) {
                "function_v0" -> {
                    val outputs = o.arr("outputs")
                    check(outputs.size <= 1) { "${o["name"]}: más de un retorno" }
                    val raw = outputs.firstOrNull()
                    val result = (raw as? JsonObject)?.get("result")?.jsonObject
                    val output = when {
                        raw == null -> ScType.Void
                        result != null -> type(result.getValue("ok_type"))
                        else -> type(raw)
                    }
                    functions[o.getValue("name").str()] = ExportedFunction(
                        name = o.getValue("name").str(),
                        inputs = o.arr("inputs").map { Param(it.jsonObject.getValue("name").str(), type(it.jsonObject.getValue("type"))) },
                        output = output,
                        fallible = result != null,
                    )
                }
                "udt_struct_v0" -> structs[o.getValue("name").str()] =
                    o.arr("fields").map { Param(it.jsonObject.getValue("name").str(), type(it.jsonObject.getValue("type"))) }
                "udt_union_v0" -> {
                    val name = o.getValue("name").str()
                    val cases = o.arr("cases").map { it.jsonObject.entries.single() }
                    unions[name] = cases.map { (_, case) -> case.jsonObject.getValue("name").str() }
                    unionData[name] = cases.filter { (kind, _) -> kind != "void_v0" }.associate { (kind, case) ->
                        check(kind == "tuple_v0") { "$contract.$name: caso de clase $kind" }
                        case.jsonObject.getValue("name").str() to type(case.jsonObject.arr("type").single())
                    }
                }
                "udt_error_enum_v0" -> o.arr("cases").forEach { case ->
                    errors[case.jsonObject.getValue("value").str().toLong()] = case.jsonObject.getValue("name").str()
                }
                "event_v0" -> {
                    val params = o.arr("params").map { it.jsonObject }
                    fun at(location: String) = params.filter { it.getValue("location").str() == location }
                        .map { Param(it.getValue("name").str(), type(it.getValue("type"))) }
                    events[o.getValue("name").str()] = ExportedEvent(
                        name = o.getValue("name").str(),
                        prefix = o.arr("prefix_topics").map { it.str() },
                        topics = at("topic_list"),
                        data = at("data"),
                        dataFormat = o.getValue("data_format").str(),
                    )
                }
                else -> error("$contract: entrada desconocida $kind")
            }
        }
        return ExportedInterface(contract, functions, structs, unions, unionData, events, errors)
    }

    /** Un tipo de la gramática `raiz-interface/1` como [ScType]. */
    fun type(json: JsonElement): ScType {
        if (json is JsonPrimitive) {
            return when (val name = json.content) {
                "address" -> ScType.Address
                "bool" -> ScType.Bool
                "i32" -> ScType.I32
                "u32" -> ScType.U32
                "u64" -> ScType.U64
                "i128" -> ScType.I128
                "string" -> ScType.Str
                "symbol" -> ScType.Sym
                "void" -> ScType.Void
                else -> error("tipo desconocido: $name")
            }
        }
        val (kind, body) = json.jsonObject.entries.single()
        val o = body.jsonObject
        return when (kind) {
            "bytes_n" -> ScType.BytesN(o.getValue("n").str().toInt())
            "vec" -> ScType.Vec(type(o.getValue("element_type")))
            "option" -> ScType.Option(type(o.getValue("value_type")))
            "udt" -> ScType.Udt(o.getValue("name").str())
            else -> error("tipo desconocido: $kind")
        }
    }

    /**
     * Un valor de ejemplo con la forma de [type] en la interfaz de [contract]: un struct es un
     * mapa con todos sus campos; un enum, su primer caso, que no lleva dato en ninguno.
     */
    fun sample(type: ScType, contract: String): SCValXdr = when (type) {
        ScType.Address -> Address(MERCHANT).toSCVal()
        ScType.Bool -> Scv.toBoolean(true)
        ScType.I32 -> Scv.toInt32(4_598)
        ScType.U32 -> Scv.toUint32(7u)
        ScType.U64 -> Scv.toUint64(42uL)
        ScType.I128 -> Scv.toInt128(BigInteger.fromLong(840_000L))
        ScType.Str -> Scv.toString("Tienda")
        ScType.Sym -> Scv.toSymbol("cafe")
        ScType.Void -> Scv.toVoid()
        is ScType.BytesN -> Scv.toBytes(ByteArray(type.n) { it.toByte() })
        is ScType.Vec -> Scv.toVec(listOf(sample(type.element, contract)))
        is ScType.Option -> sample(type.value, contract)
        is ScType.Udt -> {
            val exported = exported(contract)
            val struct = exported.structs[type.name]
            val union = exported.unions[type.name]
            when {
                struct != null -> structValue(struct.associate { it.name to sample(it.type, contract) })
                union != null -> Scv.toVec(listOf(Scv.toSymbol(union.first())))
                else -> error("$contract: tipo ${type.name} desconocido")
            }
        }
    }

    /** Un struct en XDR: mapa con claves `Symbol` ordenadas. */
    fun structValue(fields: Map<String, SCValXdr>): SCValXdr {
        val map = LinkedHashMap<SCValXdr, SCValXdr>()
        fields.toSortedMap().forEach { (name, value) -> map[Scv.toSymbol(name)] = value }
        return Scv.toMap(map)
    }

    // ── Despliegue de prueba, con las direcciones de los vectores ──────────────────────────────

    /**
     * Las direcciones y el territorio salen de los vectores, no se copian aquí: `events.json` trae
     * todas las direcciones y `payment_v2.json` repite una parte, que tiene que ser igual; los dos
     * traen el mismo `territory.id`. Si los vectores se regeneran con otras, los tests las siguen
     * sin tocarlos. Si los dos archivos no coinciden o falta una clave, falla cualquier test que
     * use este objeto.
     */
    private class VectorIds(val addresses: Map<String, String>, val territory: String)

    private val vectorIds: VectorIds = run {
        val events = json("vectors/events.json")
        val payments = json("vectors/payment_v2.json")
        fun JsonObject.addresses(): Map<String, String> = obj("addresses").mapValues { it.value.str() }
        fun JsonObject.territory(): String = obj("territory").getValue("id").str()
        val addresses = events.addresses()
        val different = payments.addresses().filter { (role, address) -> addresses[role] != address }.keys
        check(different.isEmpty()) { "payment_v2.json y events.json no coinciden en addresses: $different" }
        check(payments.territory() == events.territory()) { "payment_v2.json y events.json no coinciden en territory.id" }
        VectorIds(addresses, events.territory())
    }

    private fun address(role: String): String =
        vectorIds.addresses[role] ?: error("vectors/events.json no trae addresses.$role")

    val POOL: String = address("pool")
    val GOVERNANCE: String = address("governance")
    val TREASURY: String = address("treasury")
    val REWARDS: String = address("rewards")
    val YIELD_ADAPTER: String = address("yield_adapter")
    val ASSET: String = address("asset")
    val ASSET_ISSUER: String = address("asset_issuer")
    val ADMIN: String = address("admin")
    val OPERATOR: String = address("operator")

    /** El pagador de los vectores: un `C…` (wallet passkey), para cotizar y comparar argumentos. */
    val PAYER: String = address("payer")
    val MERCHANT: String = address("merchant")
    val OTHER_MERCHANT: String = address("other_merchant")
    val TERRITORY: String = vectorIds.territory

    /**
     * La cuenta `G…` que firma los envíos de los tests, y por eso es el `payer`, el `resident` o el
     * `proposer`: las dos puertas solo firman con cuentas (ver `TxSigner`). Es de mentira, como
     * [BLEND_POOL]: el pagador de los vectores es un `C…` y queda para cotizar y comparar argumentos.
     */
    val SIGNER: String = StrKey.encodeEd25519PublicKey(ByteArray(32) { 9 })

    /** Un pool de Blend de mentira: solo tiene que ser una dirección `C…` válida. */
    val BLEND_POOL: String = StrKey.encodeContract(ByteArray(32) { 7 })

    val deployments = DeploymentsV2(
        network = "testnet",
        networkPassphrase = "Test SDF Network ; September 2015",
        release = "v0.5.0-alpha.1",
        admin = ADMIN,
        operator = OPERATOR,
        asset = AssetV2(contract = ASSET, code = "USDC", issuer = ASSET_ISSUER),
        blendPool = BLEND_POOL,
        contracts = ContractsV2(
            pool = ContractV2(POOL, "1".repeat(64)),
            governance = ContractV2(GOVERNANCE, "2".repeat(64)),
            treasury = ContractV2(TREASURY, "3".repeat(64)),
            rewards = ContractV2(REWARDS, "4".repeat(64)),
            yieldAdapter = ContractV2(YIELD_ADAPTER, "5".repeat(64)),
        ),
    )

    val source = DeploymentsV2Source { RaizResult.Success(deployments) }

    /** El contrato de RAÍZ de una dirección del despliegue de prueba. */
    fun contractName(contractId: String): String = when (contractId) {
        POOL -> "pool"
        GOVERNANCE -> "governance"
        TREASURY -> "treasury"
        REWARDS -> "rewards"
        YIELD_ADAPTER -> "yield_adapter"
        else -> error("no es un contrato de RAÍZ: $contractId")
    }
}
