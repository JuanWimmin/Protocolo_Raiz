package com.raiz.app.data.pocket

import com.raiz.app.data.chain.ChainFailure
import com.raiz.app.data.chain.ChainResult
import com.raiz.app.data.chain.FakeContractInvoker
import com.raiz.app.data.chain.PocketClient
import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.relayer.RelayerClient
import com.raiz.app.data.relayer.relayerHttpConfig
import com.raiz.app.data.wallet.FakeSignerWallet
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import java.io.IOException
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Lo que hace la app en cuanto tiene señal, sin que nadie entre en ninguna pantalla. */
@OptIn(ExperimentalCoroutinesApi::class)
class PocketSyncTest {
    private val chain = FakeContractInvoker()
    private val marks = FakeLedgerMarkStorage()
    private val scheduler = FakeSettleScheduler()
    private val disk = FakePocketStorage()
    private val phone = FakePhoneClock()
    private val log = MemoryLog()
    private val pocket = PocketClient(chain, V2Fixtures.source, PocketFixtures.source)
    private val clock = LedgerClock(phone, marks, pocket)
    private val settler = EnvelopeSettler(
        store = PocketStore(disk, EmptyCoroutineContext),
        tracker = EnvelopeTracker(OnlineReader(pocket, PocketFixtures.source), pocket, PocketFixtures.source),
        pocket = pocket,
        relayer = RelayerClient(
            HttpClient(MockEngine { throw IOException("sin relayer") }) { relayerHttpConfig() },
            baseUrl = "https://relayer.test",
            log = log,
        ),
        deployment = PocketFixtures.source,
        wallet = FakeSignerWallet(null),
        scheduler = scheduler,
        phone = phone,
        log = log,
    )
    private val sync = PocketSync(clock, settler, scheduler)

    private fun ledgerReads() = chain.records.count { it is FakeContractInvoker.LedgerRead }

    /** [TM-PKT-71] */
    @Test
    fun `abrir la app con señal deja estimacion, sin entrar en Cobros`() = runTest {
        assertNull(clock.estimate())
        val open = launch { sync.follow(flowOf(true)) }
        runCurrent()
        assertNotNull(clock.estimate())
        assertEquals("sin sobres no se pide trabajo de fondo", emptyList<String>(), scheduler.asked)
        open.cancel()
    }

    @Test
    fun `sin señal no se pregunta nada, y se pregunta cada vez que vuelve`() = runTest {
        val online = MutableStateFlow(false)
        val following = launch { sync.follow(online) }
        runCurrent()
        assertEquals(emptyList<Any>(), chain.records)
        for (times in 1..2) {
            online.value = true
            runCurrent()
            assertEquals(times, ledgerReads())
            online.value = false
            advanceTimeBy(10 * 60_000)
            assertEquals("sin señal no", times, ledgerReads())
        }
        following.cancel()
    }

    /** El comercio puede tener la app abierta todo el día. Lo que anotó por la mañana ya no le serviría al quedarse sin señal. */
    @Test
    fun `mientras hay señal el reloj de la red se pone en hora cada minuto, aunque una vez falle`() = runTest {
        chain.onLatestLedger = { ChainResult.Failed(ChainFailure.Network("se cortó")) }
        val open = launch { sync.follow(MutableStateFlow(true)) }
        runCurrent()
        assertNull(clock.estimate())
        for (ledger in listOf(100L, 112L)) {
            chain.onLatestLedger = { ChainResult.Ok(ledger) }
            advanceTimeBy(60_000)
            runCurrent()
            assertEquals(ledger, marks.mark?.ledger)
        }
        open.cancel()
    }

    @Test
    fun `con un sobre pendiente se intenta cobrar, y queda pedido por si se cierra`() = runTest {
        settler.accept(Envelopes.first)
        scheduler.asked.clear()
        chain.onSimulate("status") { ChainResult.Failed(ChainFailure.Network("sin red")) }
        val open = launch { sync.follow(flowOf(true)) }
        runCurrent()
        assertEquals(listOf("ensure"), scheduler.asked)
        assertTrue("se miró", chain.calls.any { it.function == "status" })
        assertTrue("y se dice que queda", sync.settle())
        open.cancel()
    }

    /** En un teléfono que nunca recibió un sobre no se pide nada. El trabajo que ya estaba pedido sí se repite. */
    @Test
    fun `si lo guardado no se puede leer no se pide trabajo de fondo, pero el que habia no se rinde`() = runTest {
        disk.unreadable = true
        val open = launch { sync.follow(flowOf(true)) }
        runCurrent()
        assertEquals(emptyList<String>(), scheduler.asked)
        assertTrue(sync.settle())
        open.cancel()
    }
}
