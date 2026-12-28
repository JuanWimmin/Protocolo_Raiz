package com.raiz.app.data.local

import com.raiz.app.data.chain.ChainFailure
import com.raiz.app.data.chain.ChainResult
import com.raiz.app.data.chain.DeploymentsV2Source
import com.raiz.app.data.chain.FakeContractInvoker
import com.raiz.app.data.chain.PoolClient
import com.raiz.app.data.chain.ScWrite
import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.chain.V2Fixtures.MERCHANT
import com.raiz.app.data.chain.V2Fixtures.OTHER_MERCHANT
import com.raiz.app.data.chain.V2Fixtures.TERRITORY
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.model.v2.GeoPointE3
import com.raiz.app.data.model.v2.Merchant
import com.raiz.app.data.stellar.FakeSharedPreferences
import com.soneso.stellar.sdk.scval.Scv
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** La lista de comercios que queda en el teléfono para elegir a quién pagar sin señal. */
class MerchantCacheTest {
    private val prefs = FakeSharedPreferences()
    private var now = 1_000L

    private fun cache(source: DeploymentsV2Source = V2Fixtures.source) = DeviceMerchantCache({ prefs }, source) { now }

    private fun merchant(address: String, name: String) =
        Merchant(address, TERRITORY, name, "cafe", GeoPointE3(4_598, -74_076), consentHash = "01".repeat(32), registeredAt = 42)

    @Test
    fun `la ultima lista de cada territorio, con su hora`() = runTest {
        val shops = listOf(merchant(MERCHANT, "Tienda"), merchant(OTHER_MERCHANT, ""))
        cache().save(TERRITORY, shops)
        cache().save(OTHER_TERRITORY, emptyList())
        now = 2_000
        cache().save(TERRITORY, shops.take(1))
        assertEquals(
            mapOf(TERRITORY to SavedMerchants(shops.take(1), 2_000), OTHER_TERRITORY to SavedMerchants(emptyList(), 1_000)),
            cache().all(),
        )
    }

    /** Con otro despliegue, esos comercios pueden no estar en el Pool, y el cobro fallaría. */
    @Test
    fun `la lista de otro Pool no vale`() = runTest {
        cache().save(TERRITORY, listOf(merchant(MERCHANT, "Tienda")))
        val contracts = V2Fixtures.deployments.contracts
        val other = V2Fixtures.deployments.copy(contracts = contracts.copy(pool = contracts.pool.copy(id = V2Fixtures.TREASURY)))
        assertEquals(emptyMap<String, Any>(), cache { RaizResult.Success(other) }.all())
        assertEquals(emptyMap<String, Any>(), cache { RaizResult.Error(RaizErrorCode.NETWORK_ERROR, "sin despliegue") }.all())
        assertEquals(1, cache().all().size)
    }

    @Test
    fun `una lista que no se entiende es como si no estuviera`() = runTest {
        cache().save(TERRITORY, listOf(merchant(MERCHANT, "Tienda")))
        val key = prefs.values.keys.single()
        for (broken in listOf<Any>("{", """{"merchants":[{"address":"G"}],"readAtMillis":1}""", 7L)) {
            prefs.values[key] = broken
            assertEquals("$broken", emptyMap<String, Any>(), cache().all())
        }
    }

    @Test
    fun `solo se guarda lo que se leyo entero`() = runTest {
        val fake = FakeContractInvoker()
        val pool = PoolClient(fake, V2Fixtures.source)
        fake.onSimulate("list_merchants") { ChainResult.Failed(ChainFailure.Network("sin red")) }
        assertTrue(pool.listMerchants(TERRITORY, cache()) is RaizResult.Error)
        assertEquals(emptyMap<String, Any>(), cache().all())

        fake.simulateReturns("list_merchants", Scv.toVec(listOf(onChain(MERCHANT, "Tienda"))))
        val read = (pool.listMerchants(TERRITORY, cache()) as RaizResult.Success).data
        assertEquals(mapOf(TERRITORY to SavedMerchants(read.merchants, now)), cache().all())
        assertEquals(listOf("Tienda"), read.merchants.map { it.name })
    }

    private fun onChain(address: String, name: String) = V2Fixtures.structValue(
        mapOf(
            "address" to ScWrite.address(address),
            "category" to Scv.toSymbol("cafe"),
            "consent" to Scv.toBytes(ByteArray(32) { 1 }),
            "lat_e3" to Scv.toInt32(4_598),
            "lng_e3" to Scv.toInt32(-74_076),
            "name" to Scv.toString(name),
            "registered_at" to ScWrite.u64(42L),
            "territory_id" to ScWrite.bytes32(TERRITORY),
        ),
    )

    private companion object {
        val OTHER_TERRITORY = "0f".repeat(32)
    }
}
