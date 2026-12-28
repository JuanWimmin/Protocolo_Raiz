package com.raiz.app.data.pocket

import com.raiz.app.data.chain.DeploymentsV2
import com.raiz.app.data.chain.DeploymentsV2Parser
import com.raiz.app.data.chain.DeploymentsV2Source
import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.chain.V2Fixtures.obj
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.pocket.PocketFixtures.text
import java.io.File
import java.io.IOException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** De dónde salen el contrato del pago sin señal y las claves de los recibos, y qué los apaga. */
class PocketDeploymentTest {
    private val assets = File("src/main/assets")
    private val published = File("../../deployments.pocket.json")
    private val deployment = assets.resolve(PocketDeploymentLoader.DEPLOYMENT_FILE).readText()
    private val receiptKeys = assets.resolve(PocketDeploymentLoader.RECEIPT_KEYS_FILE).readText()
    private val file = Json.parseToJsonElement(deployment).jsonObject
    private val contract = file.text("id")
    private val shipped: DeploymentsV2 =
        (DeploymentsV2Parser.parse(assets.resolve("deployments.v2.json").readText()) as DeploymentsV2Parser.Parsed.Valid).deployments

    /** El despliegue v2 con el Pool, el activo y la red del de `pocket`: los de los archivos pueden cambiar en días distintos. */
    private val v2: DeploymentsV2 = shipped.copy(
        networkPassphrase = file.text("networkPassphrase"),
        asset = shipped.asset.copy(contract = file.obj("asset").text("contract")),
        contracts = shipped.contracts.copy(pool = shipped.contracts.pool.copy(id = file.text("pool"))),
    )

    /** Lo que da la app con esos archivos. El que es `null` no está. */
    private fun load(
        deployment: String? = this.deployment,
        receiptKeys: String? = this.receiptKeys,
        main: RaizResult<DeploymentsV2> = RaizResult.Success(v2),
    ): RaizResult<PocketDeployment> {
        val files = mapOf(PocketDeploymentLoader.DEPLOYMENT_FILE to deployment, PocketDeploymentLoader.RECEIPT_KEYS_FILE to receiptKeys)
        return PocketDeploymentLoader(DeploymentsV2Source { main }) { name ->
            files.getValue(name)?.byteInputStream() ?: throw IOException("no está $name")
        }.load()
    }

    private fun assertOff(why: String, loaded: RaizResult<PocketDeployment>) =
        assertEquals(why, RaizErrorCode.OFFLINE_PAYMENTS_OFF, (loaded as? RaizResult.Error)?.code)

    @Test
    fun `el asset es la copia exacta del despliegue publicado`() {
        assertArrayEquals(published.readBytes(), assets.resolve(PocketDeploymentLoader.DEPLOYMENT_FILE).readBytes())
    }

    @Test
    fun `los archivos de la app cargan, con el Pool y el activo del despliegue v2`() {
        val loaded = (load() as RaizResult.Success).data
        assertEquals(contract, loaded.contract)
        assertEquals(v2.contracts.pool.id, loaded.pool)
        assertEquals(v2.asset.contract, loaded.asset)
        assertEquals(v2.networkPassphrase, loaded.networkPassphrase)
        assertEquals(receiptKeys.trim().lines(), loaded.receiptKeys)
    }

    /** Tras desplegar otra vez v2 y hasta desplegar `pocket`, la app compila y el pago sin señal está apagado. */
    @Test
    fun `con los dos despliegues de la app funciona si son del mismo Pool y del mismo activo, y si no se apaga`() {
        val loaded = load(main = RaizResult.Success(shipped))
        if (shipped == v2) assertEquals(contract, (loaded as RaizResult.Success).data.contract) else assertOff("de otro despliegue", loaded)
    }

    /** [TM-PKT-36] Un sobre pagaría por un Pool o con un activo que no son los de RAÍZ. */
    @Test
    fun `otro pool, otro activo u otra red apagan el pago sin señal`() {
        val other = V2Fixtures.deployments
        assertOff("otro Pool", load(main = RaizResult.Success(v2.copy(contracts = other.contracts))))
        assertOff("otro activo", load(main = RaizResult.Success(v2.copy(asset = other.asset.copy(contract = V2Fixtures.BLEND_POOL)))))
        assertOff("otra red", load(main = RaizResult.Success(v2.copy(networkPassphrase = "Public Global Stellar Network ; September 2015"))))
    }

    @Test
    fun `sin claves de recibos el pago sin señal queda apagado`() {
        assertOff("sin el archivo", load(receiptKeys = null))
        assertOff("vacío", load(receiptKeys = "\n"))
        assertOff("una clave que no lo es", load(receiptKeys = "$receiptKeys\nGABC\n"))
        assertOff("un contrato no firma recibos", load(receiptKeys = v2.contracts.pool.id))
    }

    /** Al cambiar la clave del operador, la app trae las dos mientras queden bolsillos con recibos de la anterior. */
    @Test
    fun `puede haber varias claves, una por linea`() {
        val two = load(receiptKeys = "${receiptKeys.trim()}\r\n${PocketFixtures.OPERATOR_KEY}\r\n") as RaizResult.Success
        assertEquals(listOf(receiptKeys.trim(), PocketFixtures.OPERATOR_KEY), two.data.receiptKeys)
    }

    @Test
    fun `un despliegue que no se entiende entero no vale`() {
        val bad = mapOf(
            "no está" to null,
            "no es JSON" to deployment.drop(1),
            "otro esquema" to deployment.replace("raiz-pocket-deployment/1", "raiz-pocket-deployment/2"),
            "un campo de más" to deployment.replaceFirst("{", "{\"extra\": \"x\","),
            "un campo de menos" to deployment.replaceFirst("\"release\"", "\"release2\""),
            "un número donde va un texto" to deployment.replaceFirst(Regex("\"release\": \"[^\"]*\""), "\"release\": 6"),
            "el contrato con la suma de control mal" to deployment.replace(contract, contract.dropLast(1) + if (contract.last() == '4') '5' else '4'),
        )
        for ((why, text) in bad) {
            if (text != null) check(text != deployment) { "$why: no cambia nada" }
            assertOff(why, load(deployment = text))
        }
    }

    /** Con el despliegue v2 mal no funciona nada de v2, y el error es el suyo. */
    @Test
    fun `sin el despliegue v2 se cuenta su error`() {
        val main = RaizResult.Error(RaizErrorCode.PARSE_ERROR, "deployments.v2.json")
        assertEquals(main, load(main = main))
    }
}
