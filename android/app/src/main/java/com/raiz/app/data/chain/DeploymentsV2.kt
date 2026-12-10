package com.raiz.app.data.chain

import com.raiz.app.data.model.RaizConstants
import com.raiz.app.data.model.RaizResult
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * El archivo de despliegue de v2 (`raiz-deployments/2`, plan 4.5): red, release, cuentas, activo y
 * los cinco contratos. En la app vive en `assets/deployments.v2.json` mientras conviva con el de v1
 * (`assets/deployments.json`, que sigue leyendo la capa v1).
 */
data class DeploymentsV2(
    val network: String,
    val networkPassphrase: String,
    val release: String,
    val admin: String,
    val operator: String,
    val asset: AssetV2,
    val blendPool: String,
    val contracts: ContractsV2,
) {
    /** El RPC de Soroban de [network] (el lector solo acepta redes de su tabla). */
    val rpcUrl: String get() = DeploymentsV2Parser.NETWORKS.getValue(network).rpcUrl

    /** Las direcciones de los cinco contratos de RAÍZ. */
    val contractIds: Set<String>
        get() = setOf(contracts.pool.id, contracts.governance.id, contracts.treasury.id, contracts.rewards.id, contracts.yieldAdapter.id)
}

data class AssetV2(val contract: String, val code: String, val issuer: String)

data class ContractV2(val id: String, val wasmHash: String)

data class ContractsV2(
    val pool: ContractV2,
    val governance: ContractV2,
    val treasury: ContractV2,
    val rewards: ContractV2,
    val yieldAdapter: ContractV2,
)

/** De dónde sale el despliegue v2. La app lo lee de sus assets ([DeploymentsV2Loader]). */
fun interface DeploymentsV2Source {
    fun load(): RaizResult<DeploymentsV2>
}

/** Una red que la app sabe usar: su frase y su RPC. */
data class KnownNetwork(val passphrase: String, val rpcUrl: String)

/**
 * Lector estricto de `raiz-deployments/2`, con las mismas reglas que el validador de la herramienta
 * de evidencia (`tools/evidence/src/schema.ts`, `parseDeployments`) y dos más que la app necesita:
 * la red tiene que estar en [NETWORKS] con su misma frase, y los cinco contratos son distintos.
 * Un archivo que no cumple es [Parsed.Invalid] con cada problema y su ruta (diagnóstico para el
 * registro), nunca un despliegue a medias.
 */
object DeploymentsV2Parser {
    const val SCHEMA = "raiz-deployments/2"

    /**
     * Las redes que la app sabe usar. La sección 4.5 del plan no fija todavía el nombre ni el RPC de
     * la red principal: un archivo con otra red se rechaza hasta que se añada aquí.
     */
    val NETWORKS: Map<String, KnownNetwork> = mapOf(
        "testnet" to KnownNetwork(RaizConstants.TESTNET_NETWORK_PASSPHRASE, RaizConstants.TESTNET_SOROBAN_RPC_URL),
    )

    sealed interface Parsed {
        data class Valid(val deployments: DeploymentsV2) : Parsed

        data class Invalid(val problems: List<String>) : Parsed
    }

    private val ROOT_KEYS = listOf("schema", "network", "networkPassphrase", "release", "admin", "operator", "asset", "blendPool", "contracts")
    private val ASSET_KEYS = listOf("contract", "code", "issuer")
    private val CONTRACT_NAMES = listOf("pool", "governance", "treasury", "rewards", "yield_adapter")
    private val CONTRACT_KEYS = listOf("id", "wasmHash")

    private val RELEASE = Regex("v[0-9]+\\.[0-9]+\\.[0-9]+(?:-[0-9A-Za-z]+(?:\\.[0-9A-Za-z]+)*)?")
    private val NETWORK_NAME = Regex("[a-z][a-z0-9-]*")
    private val ASSET_CODE = Regex("[A-Za-z0-9]{1,12}")
    private val HEX32 = Regex("[0-9a-f]{64}")

    fun parse(text: String): Parsed {
        val root = try {
            Json.parseToJsonElement(text)
        } catch (e: SerializationException) {
            return Parsed.Invalid(listOf("no es JSON: ${e.message?.lineSequence()?.firstOrNull()}"))
        }
        val c = Checker()
        val o = c.obj(root, "", ROOT_KEYS) ?: return Parsed.Invalid(c.problems)

        val schema = c.string(o["schema"], "schema")
        if (schema != null && schema != SCHEMA) c.fail("schema", "tiene que ser \"$SCHEMA\"")
        val network = c.string(o["network"], "network", NETWORK_NAME, "un nombre de red")
        val known = network?.let { NETWORKS[it] }
        if (network != null && known == null) c.fail("network", "la app no conoce la red \"$network\" (conoce ${NETWORKS.keys})")
        val passphrase = c.string(o["networkPassphrase"], "networkPassphrase")
        if (passphrase != null && known != null && passphrase != known.passphrase) {
            c.fail("networkPassphrase", "no es la frase de $network")
        }
        val release = c.string(o["release"], "release", RELEASE, "una release vX.Y.Z")
        val admin = c.account(o["admin"], "admin")
        val operator = c.account(o["operator"], "operator")
        val asset = c.obj(o["asset"], "asset", ASSET_KEYS)?.let { a ->
            val contract = c.contract(a["contract"], "asset.contract")
            val code = c.string(a["code"], "asset.code", ASSET_CODE, "un código de activo")
            val issuer = c.account(a["issuer"], "asset.issuer")
            if (contract != null && code != null && issuer != null) AssetV2(contract, code, issuer) else null
        }
        val blendPool = c.contract(o["blendPool"], "blendPool")
        val contracts = c.obj(o["contracts"], "contracts", CONTRACT_NAMES)?.let { all ->
            val entries = CONTRACT_NAMES.map { name ->
                c.obj(all[name], "contracts.$name", CONTRACT_KEYS)?.let { entry ->
                    val id = c.contract(entry["id"], "contracts.$name.id")
                    val wasmHash = c.string(entry["wasmHash"], "contracts.$name.wasmHash", HEX32, "un hash de 32 bytes en hexadecimal en minúsculas")
                    if (id != null && wasmHash != null) ContractV2(id, wasmHash) else null
                }
            }
            val ids = entries.filterNotNull().map { it.id }
            if (ids.size != ids.toSet().size) c.fail("contracts", "dos contratos tienen la misma dirección")
            if (entries.any { it == null }) null else ContractsV2(entries[0]!!, entries[1]!!, entries[2]!!, entries[3]!!, entries[4]!!)
        }

        if (c.problems.isNotEmpty()) return Parsed.Invalid(c.problems)
        return Parsed.Valid(
            DeploymentsV2(
                network = network!!,
                networkPassphrase = passphrase!!,
                release = release!!,
                admin = admin!!,
                operator = operator!!,
                asset = asset!!,
                blendPool = blendPool!!,
                contracts = contracts!!,
            ),
        )
    }

    /** Acumula los problemas con su ruta, como el `Checker` de la herramienta de evidencia. */
    private class Checker {
        val problems = mutableListOf<String>()

        fun fail(path: String, message: String) {
            problems += if (path.isEmpty()) message else "$path: $message"
        }

        /** Un objeto con exactamente [keys]; `null` (y el problema anotado) si no. */
        fun obj(value: JsonElement?, path: String, keys: List<String>): JsonObject? {
            if (value !is JsonObject) {
                fail(path, "tiene que ser un objeto")
                return null
            }
            val missing = keys.filter { it !in value.keys }
            val extra = value.keys.filter { it !in keys }
            if (missing.isNotEmpty()) fail(path, "faltan los campos ${missing.joinToString(", ")}")
            if (extra.isNotEmpty()) fail(path, "tiene campos que el esquema no define: ${extra.joinToString(", ")}")
            return if (missing.isEmpty() && extra.isEmpty()) value else null
        }

        /** Un texto no vacío (un número o `null` no valen), con la forma de [pattern] si se da. */
        fun string(value: JsonElement?, path: String, pattern: Regex? = null, what: String? = null): String? {
            val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (text.isNullOrEmpty()) {
                fail(path, "tiene que ser un texto no vacío")
                return null
            }
            if (pattern != null && !pattern.matches(text)) {
                fail(path, "\"$text\" no es ${what ?: "de la forma ${pattern.pattern}"}")
                return null
            }
            return text
        }

        fun account(value: JsonElement?, path: String): String? {
            val text = string(value, path) ?: return null
            if (!isAccount(text)) {
                fail(path, "\"$text\" no es una dirección de cuenta (G…) válida")
                return null
            }
            return text
        }

        fun contract(value: JsonElement?, path: String): String? {
            val text = string(value, path) ?: return null
            if (!isContract(text)) {
                fail(path, "\"$text\" no es una dirección de contrato (C…) válida")
                return null
            }
            return text
        }
    }
}
