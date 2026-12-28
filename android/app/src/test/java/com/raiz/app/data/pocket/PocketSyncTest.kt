package com.raiz.app.data.pocket

import com.raiz.app.data.chain.ChainFailure
import com.raiz.app.data.chain.ChainResult
import com.raiz.app.data.chain.FakeContractInvoker
import com.raiz.app.data.chain.GovernanceClient
import com.raiz.app.data.chain.PocketClient
import com.raiz.app.data.chain.PoolClient
import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.relayer.RelayerClient
import com.raiz.app.data.relayer.relayerHttpConfig
import com.raiz.app.data.stellar.RoleResolver
import com.raiz.app.data.wallet.FakeSignerWallet
import com.raiz.app.data.wallet.SignerWallet
import com.raiz.app.ui.pay.PayFixtures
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
    private val store = PocketStore(disk, EmptyCoroutineContext)
    private val keys = FakeEnvelopeKeys()
    private val signer = EnvelopeSigner(store, keys, PocketFixtures.source, phone)
    private val tracker = EnvelopeTracker(OnlineReader(pocket, PocketFixtures.source), pocket, PocketFixtures.source)
    private val relayer = RelayerClient(
        HttpClient(MockEngine { throw IOException("sin relayer") }) { relayerHttpConfig() },
        baseUrl = "https://relayer.test",
        log = log,
    )
    private val keeper = PocketKeeper(
        store, keys, pocket, relayer, ReceiptCheck(PocketFixtures.source),
        ContributionCheck(pocket, PoolClient(chain, V2Fixtures.source), PocketFixtures.source), tracker, log,
    )
    private val pool = PoolClient(chain, V2Fixtures.source)
    private var walletIsReadable = true
    private val wallet = object : SignerWallet {
        override suspend fun signer() = error("no firma nada")
        override suspend fun address() = V2Fixtures.MERCHANT.also { if (!walletIsReadable) throw SecurityException("cifrado roto") }
        override fun redeemedTerritory(address: String): String? = null
    }
    private val merchants = MerchantCheck(
        pool, { RaizResult.Success(true) }, V2Fixtures.source, store, wallet,
        RoleResolver(GovernanceClient(chain, V2Fixtures.source), pool, wallet), phone,
    )
    private val settler = EnvelopeSettler(
        store = store,
        tracker = tracker,
        pocket = pocket,
        relayer = relayer,
        deployment = PocketFixtures.source,
        wallet = FakeSignerWallet(null),
        merchants = merchants,
        scheduler = scheduler,
        phone = phone,
        log = log,
    )
    private val sync = PocketSync(clock, settler, signer, keeper, merchants, scheduler)

    init {
        chain.simulateFails("get_merchant", 104, V2Fixtures.POOL)
    }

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

    /** [TM-PKT-231] Forzar el cierre borra el cobro de fondo, y quien vuelve a abrir la app puede seguir sin señal. */
    @Test
    fun `al abrir la app sin señal con un sobre pendiente se vuelve a pedir el cobro de fondo`() = runTest {
        settler.accept(Envelopes.first)
        scheduler.asked.clear()
        val open = launch { sync.follow(MutableStateFlow(false)) }
        runCurrent()
        assertEquals(listOf("ensure"), scheduler.asked)
        assertEquals("sin señal no se pregunta nada", emptyList<Any>(), chain.records)
        open.cancel()
    }

    /** [TM-PKT-109] Quien paga tampoco tiene que entrar en ninguna pantalla para que se sepa qué fue de su bolsillo. */
    @Test
    fun `al volver la señal tambien se pregunta por los bolsillos`() = runTest {
        val saved = (signer.newPocket(V2Fixtures.PAYER, 260_000_000, 1, latest = 100, locked = 1) as RaizResult.Success).data
        chain.onEntry = { _, _ -> ChainResult.Ok(null) }
        chain.ledger = saved.terms.validUntil + 1
        val open = launch { sync.follow(flowOf(true)) }
        runCurrent()
        assertEquals("la red dice que nunca se abrió", emptyList<SavedPocket>(), (store.read() as RaizResult.Success).data.pockets)
        open.cancel()
    }

    /** [TM-PKT-155] Un comercio que solo abre la app por la mañana tiene que poder aceptar pagos sin señal por la tarde. */
    @Test
    fun `al volver la señal se pregunta si la cuenta es de un comercio`() = runTest {
        chain.simulateReturns("get_merchant", PayFixtures.merchantValue)
        val open = launch { sync.follow(flowOf(true)) }
        runCurrent()
        assertEquals(MerchantStanding.CONFIRMED, merchants.saved(V2Fixtures.MERCHANT))
        open.cancel()
    }

    /** Ese trabajo pone en hora el reloj, y con él se aceptan pagos sin señal un día más. */
    @Test
    fun `el trabajo de fondo tambien pregunta si la cuenta sigue siendo de un comercio`() = runTest {
        chain.simulateReturns("get_merchant", PayFixtures.merchantValue)
        merchants.refresh()
        chain.simulateFails("get_merchant", 104, V2Fixtures.POOL)
        sync.settle()
        assertEquals(MerchantStanding.UNKNOWN, merchants.saved(V2Fixtures.MERCHANT))

        walletIsReadable = false
        assertEquals("sin poder leer la wallet, el trabajo acaba igual", false, sync.settle())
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

    /** [TM-PKT-94] */
    @Test
    fun `un pago a medias cuya llave ya no esta se ve tambien sin señal`() = runTest {
        val pocket = (signer.newPocket(V2Fixtures.PAYER, 260_000_000, 1, latest = 100, locked = 1) as RaizResult.Success).data
        store.update(pocket) { it.opened().withReceipts(emptyList()) }
        signer.prepare(pocket, V2Fixtures.MERCHANT, null, 5, contribute = false)
        keys.keepOnly(emptySet())
        sync.follow(flowOf(false))
        assertTrue((store.read() as RaizResult.Success).data.sent.single().lost)
        assertEquals("sin preguntar a la red", emptyList<Any>(), chain.records)
    }

    @Test
    fun `con el ledger que da la red se borran las llaves que ya no sirven, y sin el no`() = runTest {
        val pocket = (signer.newPocket(V2Fixtures.PAYER, 260_000_000, 1, latest = 100, locked = 1) as RaizResult.Success).data
        chain.onLatestLedger = { ChainResult.Failed(ChainFailure.Network("sin red")) }
        sync.settle()
        assertEquals(setOf(pocket.terms.pocketId), keys.pocketIds)
        chain.onLatestLedger = { ChainResult.Ok(pocket.terms.redeemUntil + 1) }
        sync.settle()
        assertEquals(emptySet<String>(), keys.pocketIds)
    }
}
