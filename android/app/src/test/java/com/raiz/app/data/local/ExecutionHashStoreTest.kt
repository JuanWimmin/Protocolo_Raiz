package com.raiz.app.data.local

import com.raiz.app.data.chain.DeploymentsV2Loader
import com.raiz.app.data.chain.DeploymentsV2Parser
import com.raiz.app.data.chain.DeploymentsV2Parser.Parsed
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * El archivo de ejecuciones que viaja con la app (`assets/execution_hashes.json`). Un teléfono recién
 * instalado no puede sacar el enlace de otro sitio: la red olvida el evento a los 7 días.
 */
@RunWith(RobolectricTestRunner::class)
class ExecutionHashStoreTest {
    private val context = RuntimeEnvironment.getApplication()
    private val store = ExecutionHashStore(context)

    private fun asset(name: String) = context.assets.open(name).bufferedReader().use { it.readText() }

    private val treasury: String
        get() = (DeploymentsV2Parser.parse(asset(DeploymentsV2Loader.ASSET_FILE)) as Parsed.Valid).deployments.contracts.treasury.id

    @Test
    fun `trae las ejecuciones de la tesoreria que usa la app`() {
        // La propuesta 2, pagada el 27-dic-2026 (UTC): evidence/e4/device/README.md.
        assertEquals(
            mapOf(2L to "c5fb34abf9d13d5d14718b6bec03c6869e4aeac27b9b4463cefb8e583cc105c1"),
            store.archive(treasury),
        )
    }

    /** Una línea mal escrita no da error al leer: esa ejecución se quedaría sin enlace y nadie lo vería. */
    @Test
    fun `cada linea del archivo se lee entera, y ninguna transaccion se repite`() {
        val root = JSONObject(asset("execution_hashes.json"))
        val treasuries = root.keys().asSequence().filterNot { it.startsWith("_") }.toList()
        val hashes = treasuries.flatMap { id ->
            assertTrue("$id no es la dirección de un contrato", Regex("C[A-Z2-7]{55}").matches(id))
            val read = store.archive(id)
            assertEquals("líneas de $id", root.getJSONObject(id).length(), read.size)
            read.values
        }
        hashes.forEach { assertTrue("$it no es una transacción", Regex("[0-9a-f]{64}").matches(it)) }
        assertEquals("transacciones repetidas", hashes.size, hashes.toSet().size)
    }

    @Test
    fun `lo que guarda el telefono es de una sola tesoreria`() {
        store.save(treasury, 9, "ab".repeat(32))
        assertEquals(mapOf(9L to "ab".repeat(32)), store.all(treasury))
        assertEquals("la misma propuesta en otro contrato es otra", emptyMap<Long, String>(), store.all("C".padEnd(56, 'A')))
    }
}
