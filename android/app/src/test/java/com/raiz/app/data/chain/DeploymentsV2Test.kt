package com.raiz.app.data.chain

import com.raiz.app.data.chain.DeploymentsV2Parser.Parsed
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import java.io.File
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Test 5 del encargo: el archivo bueno carga y cada defecto de la lista del punto 6 se rechaza
 * (esquema, direcciones con su suma de control, hashes, las cinco entradas de `contracts` y la
 * frase de red coherente con `network`). Y el archivo del árbol pasa el mismo validador o, si
 * todavía no existe, la app lo dice con un error explícito.
 */
class DeploymentsV2Test {
    private val d = V2Fixtures.deployments

    private fun contract(id: String, wasmHash: String) = buildJsonObject {
        put("id", id)
        put("wasmHash", wasmHash)
    }

    private val good: JsonObject = buildJsonObject {
        put("schema", "raiz-deployments/2")
        put("network", "testnet")
        put("networkPassphrase", "Test SDF Network ; September 2015")
        put("release", "v0.5.0-alpha.1")
        put("admin", d.admin)
        put("operator", d.operator)
        put("asset", buildJsonObject {
            put("contract", d.asset.contract)
            put("code", "USDC")
            put("issuer", d.asset.issuer)
        })
        put("blendPool", d.blendPool)
        put("contracts", buildJsonObject {
            put("pool", contract(d.contracts.pool.id, d.contracts.pool.wasmHash))
            put("governance", contract(d.contracts.governance.id, d.contracts.governance.wasmHash))
            put("treasury", contract(d.contracts.treasury.id, d.contracts.treasury.wasmHash))
            put("rewards", contract(d.contracts.rewards.id, d.contracts.rewards.wasmHash))
            put("yield_adapter", contract(d.contracts.yieldAdapter.id, d.contracts.yieldAdapter.wasmHash))
        })
    }

    /** Una copia de [this] con [value] en [path] (`null`: sin esa clave). */
    private fun JsonObject.with(path: List<String>, value: JsonElement?): JsonObject {
        val copy = LinkedHashMap<String, JsonElement>(this)
        val key = path.first()
        if (path.size == 1) {
            if (value == null) copy.remove(key) else copy[key] = value
        } else {
            copy[key] = (getValue(key) as JsonObject).with(path.drop(1), value)
        }
        return JsonObject(copy)
    }

    private fun JsonObject.with(path: String, value: String?) = with(path.split("."), value?.let { JsonPrimitive(it) })

    private fun badChecksum(address: String): String = address.dropLast(1) + if (address.last() == 'A') 'B' else 'A'

    @Test
    fun theGoodFileLoads() {
        val parsed = DeploymentsV2Parser.parse(good.toString())
        assertEquals(Parsed.Valid(d), parsed)
        assertEquals("https://soroban-testnet.stellar.org", d.rpcUrl)
    }

    @Test
    fun everyDefectIsRejected() {
        val defects: Map<String, String> = mapOf(
            "otro esquema" to good.with("schema", "raiz-deployments/1").toString(),
            "una clave de más" to good.with("extra", "x").toString(),
            "falta blendPool" to good.with("blendPool", null).toString(),
            "falta operator" to good.with("operator", null).toString(),
            "red desconocida" to good.with("network", "mainnet").toString(),
            "frase de otra red" to good.with("networkPassphrase", "Public Global Stellar Network ; September 2015").toString(),
            "frase que no es texto" to good.with(listOf("networkPassphrase"), JsonPrimitive(1)).toString(),
            "release sin v" to good.with("release", "0.5.0").toString(),
            "admin con la suma de control mal" to good.with("admin", badChecksum(d.admin)).toString(),
            "admin que es un contrato" to good.with("admin", d.contracts.pool.id).toString(),
            "operator con la suma de control mal" to good.with("operator", badChecksum(d.operator)).toString(),
            "activo que es una cuenta" to good.with("asset.contract", d.admin).toString(),
            "código de activo largo" to good.with("asset.code", "USDCUSDCUSDCU").toString(),
            "emisor con la suma de control mal" to good.with("asset.issuer", badChecksum(d.asset.issuer)).toString(),
            "activo con una clave de más" to good.with("asset.decimals", "7").toString(),
            "blendPool con la suma de control mal" to good.with("blendPool", badChecksum(d.blendPool)).toString(),
            "faltan contratos" to good.with("contracts.yield_adapter", null).toString(),
            "un contrato de más" to good.with(listOf("contracts", "savings_circle"), contract(V2Fixtures.PAYER, "6".repeat(64))).toString(),
            "contrato con la suma de control mal" to good.with("contracts.pool.id", badChecksum(d.contracts.pool.id)).toString(),
            "contrato que es una cuenta" to good.with("contracts.rewards.id", d.admin).toString(),
            "hash en mayúsculas" to good.with("contracts.pool.wasmHash", "A".repeat(64)).toString(),
            "hash corto" to good.with("contracts.pool.wasmHash", "a".repeat(63)).toString(),
            "contrato con una clave de más" to good.with("contracts.pool.salt", "00").toString(),
            "contrato que no es objeto" to good.with("contracts.governance", d.contracts.governance.id).toString(),
            "dos contratos con el mismo id" to good.with("contracts.governance.id", d.contracts.pool.id).toString(),
            "no es un objeto" to "[]",
            "no es JSON" to "{ schema: raiz",
        )
        for ((label, text) in defects) {
            val parsed = DeploymentsV2Parser.parse(text)
            assertTrue("$label: $parsed", parsed is Parsed.Invalid && parsed.problems.isNotEmpty())
        }
    }

    /**
     * El archivo del árbol, leído como lo lee la app: [DeploymentsV2Loader] con el
     * `src/main/assets/deployments.v2.json` de este árbol. Nunca se salta.
     *
     * - Si el archivo está, tiene que cargar, con el mismo validador de arriba.
     * - Si no está (no existe hasta el despliegue de v2), el test comprueba lo que hace la app sin
     *   él: el lector da el error explícito de "sin despliegue v2" (`NOT_FOUND` con
     *   [DeploymentsV2Loader.NO_DEPLOYMENT]) y los clientes lo devuelven tal cual, sin llamar a
     *   ningún contrato. Nada arranca a medias. (Que la puerta real tampoco toque la red lo
     *   comprueba `SorobanContractInvokerTest`.)
     *
     * Así, el día que llegue el archivo, este mismo test lo valida sin tocarlo.
     *
     * Y tiene que ser el despliegue publicado: cuando el `deployments.json` de la raíz es el de v2,
     * el de la app es su copia exacta. Un despliegue nuevo que se olvide de la app no pasa.
     */
    @Test
    fun theTreeFileLoadsOrTheAppSaysThereIsNoV2Deployment() = runTest {
        val assets = listOf(File("src/main/assets"), File("app/src/main/assets")).firstOrNull { it.isDirectory }
            ?: throw AssertionError("no encuentro la carpeta src/main/assets del árbol")
        val file = File(assets, DeploymentsV2Loader.ASSET_FILE)
        val published = listOf(File("../../deployments.json"), File("../deployments.json")).firstOrNull { it.isFile }
            ?: throw AssertionError("no encuentro el deployments.json de la raíz del repositorio")
        val publishedText = published.readText()
        if (DeploymentsV2Parser.SCHEMA in publishedText) {
            assertTrue("falta assets/${DeploymentsV2Loader.ASSET_FILE}, la copia del deployments.json publicado", file.isFile)
            assertEquals(publishedText.replace("\r\n", "\n"), file.readText().replace("\r\n", "\n"))
        }
        val loader = DeploymentsV2Loader { file.inputStream() }
        val loaded = loader.load()
        if (file.isFile) {
            val parsed = DeploymentsV2Parser.parse(file.readText())
            assertTrue("assets/${DeploymentsV2Loader.ASSET_FILE}: $parsed", parsed is Parsed.Valid)
            assertEquals(RaizResult.Success((parsed as Parsed.Valid).deployments), loaded)
        } else {
            assertEquals(RaizResult.Error(RaizErrorCode.NOT_FOUND, DeploymentsV2Loader.NO_DEPLOYMENT), loaded)
            val fake = FakeContractInvoker()
            val pool = PoolClient(fake, loader)
            assertEquals(loaded, pool.config())
            assertEquals(loaded, pool.payMerchant(FakeSigner(V2Fixtures.SIGNER), V2Fixtures.MERCHANT, 1L, true))
            assertEquals(loaded, GovernanceClient(fake, loader).vote(FakeSigner(V2Fixtures.SIGNER), 1L, true))
            assertTrue("sin despliegue no se llama a ningún contrato: ${fake.records}", fake.records.isEmpty())
        }
    }
}
