package com.raiz.app.data.pocket

import com.raiz.app.data.chain.ChainFailure
import com.raiz.app.data.chain.ChainResult
import com.raiz.app.data.chain.FakeContractInvoker
import com.raiz.app.data.chain.PocketClient
import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.model.RaizResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Qué ledger es sin preguntar a la red (especificación, sección 9.2). Ante la duda, ninguno. */
class LedgerClockTest {
    private val phone = FakePhoneClock()
    private val storage = FakeLedgerMarkStorage()
    private val chain = FakeContractInvoker()

    private fun clock() = LedgerClock(phone, storage, PocketClient(chain, V2Fixtures.source, PocketFixtures.source))

    private fun networkSays(ledger: Long, tookMillis: Long = 0) {
        chain.onLatestLedger = {
            phone.elapsed += tookMillis
            ChainResult.Ok(ledger)
        }
    }

    @Test
    fun `sin haber tenido señal no hay estimacion`() = runTest {
        assertNull(clock().estimate())
        chain.onLatestLedger = { ChainResult.Failed(ChainFailure.Network("sin red")) }
        assertTrue(clock().sync() is RaizResult.Error)
        assertNull(clock().estimate())
    }

    /** [TM-PKT-69] Un ledger cada 4 segundos, siempre hacia arriba, y 12 más. */
    @Test
    fun `redondea hacia arriba y suma doce`() = runTest {
        networkSays(1_000)
        assertEquals(RaizResult.Success(1_000L), clock().sync())
        val start = phone.elapsed
        for ((passed, ledger) in listOf(0L to 1_012L, 1L to 1_013L, 4_000L to 1_013L, 4_001L to 1_014L, 60_000L to 1_027L)) {
            phone.elapsed = start + passed
            assertEquals("a los $passed ms", ledger, clock().estimate())
        }
    }

    /** Lo que tarda la respuesta es tiempo que ya pasó. */
    @Test
    fun `el reloj se mira antes de pedir el ledger`() = runTest {
        networkSays(1_000, tookMillis = 8_000)
        clock().sync()
        assertEquals(1_000L + 2 + 12, clock().estimate())
    }

    /** [TM-PKT-70] */
    @Test
    fun `tras un reinicio no hay estimacion, aunque el reloj ya vaya por delante`() = runTest {
        networkSays(1_000)
        clock().sync()
        phone.boots = 8
        assertNull(clock().estimate())
        phone.elapsed += 1_000
        assertNull(clock().estimate())
        clock().sync()
        assertEquals("con señal vuelve", 1_012L, clock().estimate())
    }

    /** [TM-PKT-261] La hora la puede cambiar cualquiera en los ajustes. El plazo se mide con lo que lleva encendido. */
    @Test
    fun `cambiar la hora del telefono no cambia que ledger es`() = runTest {
        networkSays(1_000)
        clock().sync()
        phone.elapsed += 60_000
        val hour = phone.now
        for (days in listOf(-30L, 30L)) {
            phone.now = hour + days * 24 * 60 * 60 * 1_000
            assertEquals("$days días", 1_027L, clock().estimate())
            assertEquals("$days días", 1_012L, clock().reached())
        }
    }

    @Test
    fun `sin el contador de arranques no hay estimacion`() = runTest {
        networkSays(1_000)
        phone.boots = null
        assertEquals("el ledger se sabe igual", RaizResult.Success(1_000L), clock().sync())
        assertNull(storage.mark)
        phone.boots = 7
        clock().sync()
        phone.boots = null
        assertNull(clock().estimate())
    }

    @Test
    fun `a las 24 horas justas vale, y despues no`() = runTest {
        networkSays(1_000)
        clock().sync()
        phone.elapsed += LedgerClock.MAX_AGE_MILLIS
        assertEquals(1_000L + 21_600 + 12, clock().estimate())
        phone.elapsed += 1
        assertNull(clock().estimate())
    }

    /** [TM-PKT-158] Es para lo que no se puede hasta que pasa un plazo: no puede ir por delante, y no caduca. */
    @Test
    fun `el ledger por el que la red ya paso va por detras, y vale los dias que haga falta`() = runTest {
        assertNull("sin haber tenido señal", clock().reached())
        networkSays(1_000)
        clock().sync()
        val start = phone.elapsed
        val threeDays = 3 * 24 * 60 * 60 * 1_000L
        for ((passed, ledger) in listOf(0L to 1_000L, 4_999L to 1_000L, 5_000L to 1_001L, threeDays to 1_000L + 51_840)) {
            phone.elapsed = start + passed
            assertEquals("a los $passed ms", ledger, clock().reached())
        }
        phone.boots = 8
        assertNull("tras un reinicio no se sabe", clock().reached())
    }

    @Test
    fun `una lectura que falla no borra la anterior`() = runTest {
        networkSays(1_000)
        clock().sync()
        chain.onLatestLedger = { ChainResult.Failed(ChainFailure.Network("sin red")) }
        clock().sync()
        assertEquals(1_012L, clock().estimate())
    }

    @Test
    fun `un reloj que va hacia atras no sirve`() = runTest {
        networkSays(1_000)
        clock().sync()
        phone.elapsed -= 1
        assertNull(clock().estimate())
        assertNull(clock().reached())
    }

    /** [TM-PKT-152] Lo que dice Cobros antes de escanear, y la hora hasta la que se puede cobrar. */
    @Test
    fun `se sabe hasta que hora puede estimar, y a que hora llegaria un ledger`() = runTest {
        assertNull(clock().estimatesUntil())
        networkSays(1_000)
        clock().sync()
        phone.elapsed += 60_000
        phone.now += 60_000
        assertEquals(phone.now + LedgerClock.MAX_AGE_MILLIS - 60_000, clock().estimatesUntil())
        assertEquals(phone.now + 40_000, clock().hourOf(1_025, from = 1_015))
        phone.boots = 8
        assertNull("tras un reinicio, ninguna", clock().estimatesUntil())
    }
}
