package com.raiz.app.data.chain

import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.model.v2.BlendReserve
import com.soneso.stellar.sdk.scval.Scv
import com.soneso.stellar.sdk.xdr.SCValXdr
import com.soneso.stellar.sdk.xdr.toXdrBase64
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** El pool de Blend y el APY del adaptador: lo que la pantalla de rendimiento dice del origen del yield. */
class YieldSourceClientTest {
    private val fake = FakeContractInvoker()
    private val source = YieldSourceClient(fake, V2Fixtures.source)

    private fun reserve(bSupply: Long, bRate: Long, dSupply: Long, dRate: Long, without: String? = null): SCValXdr {
        val data = mapOf(
            "b_rate" to ScWrite.i128(bRate),
            "b_supply" to ScWrite.i128(bSupply),
            "d_rate" to ScWrite.i128(dRate),
            "d_supply" to ScWrite.i128(dSupply),
        )
        return V2Fixtures.structValue(mapOf("data" to V2Fixtures.structValue(data - setOfNotNull(without))))
    }

    @Test
    fun `lee la reserva que devuelve Blend en testnet`() = runTest {
        fake.simulateReturns("get_reserve", V2Fixtures.scVal(TESTNET_RESERVE))

        val read = source.blendReserve()

        // 1 613 936 274 787 × 1 079 246 970 547 / 1e12, y la deuda (1 511 955 935 123) entre ese total.
        assertEquals(RaizResult.Success(BlendReserve(suppliedStroops = 1_741_835_835_219L, utilizationBps = 8_680L)), read)
        val call = fake.calls.single()
        assertEquals("se lee el pool del despliegue", V2Fixtures.BLEND_POOL, call.contractId)
        assertEquals("del activo del despliegue", ScWrite.address(V2Fixtures.ASSET).toXdrBase64(), call.argXdr("asset"))
    }

    @Test
    fun `un pool sin depositos no tiene nada en uso`() = runTest {
        fake.simulateReturns("get_reserve", reserve(bSupply = 0L, bRate = SCALE, dSupply = 0L, dRate = SCALE))

        assertEquals(RaizResult.Success(BlendReserve(suppliedStroops = 0L, utilizationBps = 0L)), source.blendReserve())
    }

    @Test
    fun `una reserva sin alguno de sus cuatro datos es un error, no un cero`() = runTest {
        for (missing in listOf("b_rate", "b_supply", "d_rate", "d_supply")) {
            fake.simulateReturns("get_reserve", reserve(10L, SCALE, 5L, SCALE, without = missing))

            val read = source.blendReserve()

            assertTrue("sin $missing: $read", read is RaizResult.Error)
            assertEquals(missing, RaizErrorCode.PARSE_ERROR, (read as RaizResult.Error).code)
        }
    }

    @Test
    fun `un total que no cabe en un Long es un error`() = runTest {
        fake.simulateReturns("get_reserve", reserve(bSupply = Long.MAX_VALUE, bRate = 2 * SCALE, dSupply = 0L, dRate = SCALE))

        assertEquals(RaizErrorCode.PARSE_ERROR, (source.blendReserve() as RaizResult.Error).code)
    }

    @Test
    fun `el APY sale del adaptador, en puntos basicos`() = runTest {
        fake.simulateReturns("apy_hint", Scv.toUint32(1_863u))

        assertEquals(RaizResult.Success(1_863L), source.apyHintBps())
        assertEquals(V2Fixtures.YIELD_ADAPTER, fake.calls.single().contractId)
    }

    private companion object {
        const val SCALE = 1_000_000_000_000L

        /**
         * `get_reserve` del pool de Blend de testnet para su USDC, tal como lo devolvió el RPC en el
         * ledger 6 290 619 (2026-12-16).
         */
        const val TESTNET_RESERVE =
            "AAAAEQAAAAEAAAAEAAAADwAAAAVhc3NldAAAAAAAABIAAAABICLVbgq6ZFFvbmJgTSliMr6GT/37hNWGE+dCPKzgKygAAAAPAAAABmNvbmZpZw" +
            "AAAAAAEQAAAAEAAAANAAAADwAAAAhjX2ZhY3RvcgAAAAMAkPVgAAAADwAAAAhkZWNpbWFscwAAAAMAAAAHAAAADwAAAAdlbmFibGVkAAAAAAAA" +
            "AAABAAAADwAAAAVpbmRleAAAAAAAAAMAAAADAAAADwAAAAhsX2ZhY3RvcgAAAAMAkPVgAAAADwAAAAhtYXhfdXRpbAAAAAMAkPVgAAAADwAAAA" +
            "ZyX2Jhc2UAAAAAAAMAABOIAAAADwAAAAVyX29uZQAAAAAAAAMABJPgAAAADwAAAAdyX3RocmVlAAAAAAMAmJaAAAAADwAAAAVyX3R3bwAAAAAA" +
            "AAMAD0JAAAAADwAAAApyZWFjdGl2aXR5AAAAAAADAAAAFAAAAA8AAAAKc3VwcGx5X2NhcAAAAAAACn////////////////////8AAAAPAAAABH" +
            "V0aWwAAAADAGrPwAAAAA8AAAAEZGF0YQAAABEAAAABAAAABwAAAA8AAAAGYl9yYXRlAAAAAAAKAAAAAAAAAAAAAAD7SCHeswAAAA8AAAAIYl9z" +
            "dXBwbHkAAAAKAAAAAAAAAAAAAAF3xhktYwAAAA8AAAAPYmFja3N0b3BfY3JlZGl0AAAAAAoAAAAAAAAAAAAAAAE9pCxoAAAADwAAAAZkX3JhdG" +
            "UAAAAAAAoAAAAAAAAAAAAAAQAVpDhkAAAADwAAAAhkX3N1cHBseQAAAAoAAAAAAAAAAAAAAUAQPP6MAAAADwAAAAZpcl9tb2QAAAAAAAoAAAAA" +
            "AAAAAAAAAAABdHAMAAAADwAAAAlsYXN0X3RpbWUAAAAAAAAFAAAAAGsjUY0AAAAPAAAABnNjYWxhcgAAAAAACgAAAAAAAAAAAAAAAACYloA="
    }
}
