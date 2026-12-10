package com.raiz.app.data.chain

import com.raiz.app.data.chain.V2Fixtures.MERCHANT
import com.raiz.app.data.chain.V2Fixtures.TERRITORY
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.soneso.stellar.sdk.Address
import com.soneso.stellar.sdk.scval.Scv
import com.soneso.stellar.sdk.xdr.SCValXdr
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Test 6 del encargo: `listMerchants` pide páginas de 50 hasta una más corta, con 0, 1, 50, 51 y
 * 120 comercios; respeta su tope; y una página que falla a mitad hace fallar todo.
 */
class MerchantPaginationTest {
    private val fake = FakeContractInvoker()
    private val pool = PoolClient(fake, V2Fixtures.source)

    private fun merchant(index: Long): SCValXdr = V2Fixtures.structValue(
        mapOf(
            "address" to Address(MERCHANT).toSCVal(),
            "category" to Scv.toSymbol("cafe"),
            "consent" to Scv.toBytes(ByteArray(32) { 1 }),
            "lat_e3" to Scv.toInt32(4_598),
            "lng_e3" to Scv.toInt32(-74_071),
            "name" to Scv.toString("Comercio $index"),
            "registered_at" to Scv.toUint64(1_700_000_000uL),
            "territory_id" to Scv.toBytes(ByteArray(32) { 2 }),
        ),
    )

    private fun ContractCall.u32(index: Int): Long = (args[index].value as SCValXdr.U32).value.value.toLong()

    /** El contrato con [total] comercios; la página que empieza en [failAt] falla. */
    private fun serve(total: Long, failAt: Long? = null, extra: Int = 0) {
        fake.onSimulate("list_merchants") { call ->
            val start = call.u32(1)
            val limit = call.u32(2)
            if (start == failAt) {
                ChainResult.Failed(ChainFailure.Network("la red se cayó a mitad"))
            } else {
                val end = minOf(start + limit, total)
                ChainResult.Ok(Scv.toVec((start until end).map(::merchant) + List(extra) { merchant(-1L) }))
            }
        }
    }

    private fun requests(): List<Pair<Long, Long>> = fake.calls.map { it.u32(1) to it.u32(2) }

    @Test
    fun everySizeComesBackComplete() = runTest {
        val expectedStarts = mapOf(0L to listOf(0L), 1L to listOf(0L), 50L to listOf(0L, 50L), 51L to listOf(0L, 50L), 120L to listOf(0L, 50L, 100L))
        for ((total, starts) in expectedStarts) {
            fake.records.clear()
            serve(total)
            val result = pool.listMerchants(TERRITORY)
            val listing = (result as RaizResult.Success).data
            assertEquals("$total comercios", (0 until total).map { "Comercio $it" }, listing.merchants.map { it.name })
            assertEquals(false, listing.truncated)
            assertEquals("$total comercios", starts.map { it to 50L }, requests())
        }
    }

    @Test
    fun theCapStopsTheListAndSaysSo() = runTest {
        serve(total = 10_000L)
        val listing = (pool.listMerchants(TERRITORY) as RaizResult.Success).data
        assertEquals(PoolClient.MAX_MERCHANT_PAGES, fake.calls.size)
        assertEquals(PoolClient.MAX_MERCHANT_PAGES * PoolClient.PAGE_LIMIT.toInt(), listing.merchants.size)
        assertTrue(listing.truncated)
        assertTrue(requests().all { (_, limit) -> limit <= 50L })
    }

    @Test
    fun aPageThatFailsHalfwayFailsTheWholeList() = runTest {
        serve(total = 120L, failAt = 50L)
        val result = pool.listMerchants(TERRITORY)
        assertEquals(RaizErrorCode.NETWORK_ERROR, (result as RaizResult.Error).code)
        assertEquals(listOf(0L to 50L, 50L to 50L), requests())
    }

    @Test
    fun aPageLongerThanItsLimitIsMalformed() = runTest {
        serve(total = 10L, extra = 50)
        val result = pool.listMerchants(TERRITORY)
        assertEquals(RaizErrorCode.PARSE_ERROR, (result as RaizResult.Error).code)
    }

    @Test
    fun aLimitAboveFiftyIsNeverSent() = runTest {
        serve(total = 10L)
        val result = pool.listMerchantsPage(TERRITORY, start = 0L, limit = 51L)
        assertEquals(RaizErrorCode.PARSE_ERROR, (result as RaizResult.Error).code)
        assertTrue(fake.calls.isEmpty())
    }
}
