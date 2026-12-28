package com.raiz.app.ui.pocket

import androidx.lifecycle.viewModelScope
import com.raiz.app.R
import com.raiz.app.data.chain.ChainFailure
import com.raiz.app.data.chain.ChainResult
import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.pocket.PayerWorld
import com.raiz.app.data.pocket.PayerWorld.Companion.CAP
import com.raiz.app.data.pocket.PayerWorld.Companion.ok
import com.raiz.app.data.pocket.PocketFixtures.POCKET
import com.raiz.app.data.pocket.PocketStage
import com.raiz.app.ui.i18n.UiText
import com.raiz.app.ui.i18n.toUiText
import com.raiz.app.ui.pay.MainDispatcherRule
import com.raiz.app.ui.pocket.PocketSamples.HOUR
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** El bolsillo en la pantalla: qué enseña en cada momento, y que solo se separe dinero cuando se ve cuánto y para qué. */
@OptIn(ExperimentalCoroutinesApi::class)
class PocketViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    private val world = PayerWorld()

    private fun text(id: Int) = UiText.Resource(id)

    private fun PocketViewModel.now() = state.value

    /** Cómo va el único pago que hay. */
    private fun PocketViewModel.payment(): SentState = now().run { stateOf(checkNotNull(money).sent.single()) }

    private fun PocketViewModel.write(cap: String, count: Int) {
        updateCap(cap)
        updateCount(count)
        main.waitForQuote()
    }

    // ── Separar dinero ──────────────────────────────────────────────────────────────────────

    /** [TM-PKT-111] */
    @Test
    fun `un sobre bloquea 26,52 y cinco 132,60`() = runTest {
        val screen = world.pocketViewModel()
        assertEquals(PocketView.FORM, screen.now().view)
        assertEquals("al llegar", 265_200_000L, screen.now().form.ready)
        screen.write("26", 5)
        assertEquals(1_326_000_000L, screen.now().form.ready)
        screen.open()

        assertEquals(PocketView.READY, screen.now().view)
        assertEquals(5, screen.now().left)
        assertEquals("lo que se separó es lo que se enseñó", 1_326_000_000L, world.contract.entries.values.single().remaining)
        assertEquals(1_326_000_000L, screen.now().pocket?.locked)
        assertNull(screen.now().problem)
    }

    /** [TM-PKT-112] */
    @Test
    fun `con otra clave u otro contrato en health no abre`() = runTest {
        val key = world.deployment.receiptKeys.single()
        listOf(
            """{"contract":"${V2Fixtures.POOL}","receiptKey":"$key"}""",
            """{"contract":"$POCKET","receiptKey":"${V2Fixtures.SIGNER}"}""",
            null,
        ).forEach { served ->
            val world = PayerWorld().apply { this.served = served }
            val screen = world.pocketViewModel()
            assertEquals("$served", RaizErrorCode.OFFLINE_PAYMENTS_OFF.toUiText(), screen.now().form.problem)
            assertNull("sin botón", screen.now().form.ready)
            screen.open()
            assertTrue(world.contract.entries.isEmpty() && world.mine().pockets.isEmpty())
        }
    }

    @Test
    fun `si lo que falla es la red, se puede volver a preguntar`() = runTest {
        world.relayerIsUp = false
        val screen = world.pocketViewModel()
        assertEquals(text(R.string.pocket_open_no_signal), screen.now().form.problem)
        assertTrue(screen.now().form.canRetry)
        world.relayerIsUp = true
        screen.retry()
        assertNull(screen.now().form.problem)
        assertEquals(265_200_000L, screen.now().form.ready)
    }

    @Test
    fun `sin saldo para tanto se dice, y no hay boton`() = runTest {
        world.contract.balance = 600_000_000
        val screen = world.pocketViewModel()
        screen.write("26", 5)
        assertEquals(text(R.string.pocket_open_not_enough), screen.now().form.problem)
        assertNull(screen.now().form.ready)
        assertFalse("preguntar otra vez no cambia nada", screen.now().form.canRetry)
        screen.write("26", 2)
        assertEquals(530_400_000L, screen.now().form.ready)
        screen.write("", 2)
        assertEquals(Cost.NoCap, screen.now().form.cost)
        assertNull(screen.now().form.ready)
    }

    /** Lo que se firma es la cifra que se ve: mientras no llegue la del formulario nuevo, no hay ninguna. */
    @Test
    fun `al cambiar el formulario, la cifra de antes ya no vale`() = runTest {
        val screen = world.pocketViewModel()
        screen.updateCount(3)
        assertNull(screen.now().form.ready)
        screen.open()
        assertTrue(world.contract.entries.isEmpty())
        main.waitForQuote()
        assertEquals(795_600_000L, screen.now().form.ready)
    }

    @Test
    fun `el numero de pagos va de uno a dieciseis`() = runTest {
        val screen = world.pocketViewModel()
        screen.updateCount(0)
        assertEquals(1, screen.now().form.count)
        screen.updateCount(17)
        assertEquals(1, screen.now().form.count)
        screen.write("1", 16)
        assertEquals(163_200_000L, screen.now().form.ready)
    }

    @Test
    fun `si el contrato pide otra cifra no se separa nada, y se vuelve a preguntar`() = runTest {
        val screen = world.pocketViewModel()
        world.contract.bps = 300
        screen.open()
        assertTrue(world.contract.entries.isEmpty())
        assertEquals(PocketView.FORM, screen.now().view)
        assertEquals(RaizErrorCode.CONTRIBUTION_CHANGED.toUiText(), screen.now().problem)
    }

    @Test
    fun `cerrar la pantalla mientras se separa no pierde el bolsillo`() = runTest {
        val screen = world.pocketViewModel()
        world.contract.onOpen = { screen.viewModelScope.cancel() }
        screen.open()
        val saved = world.mine().pockets.single()
        assertEquals(PocketStage.READY, saved.stage)
        assertEquals(1, world.contract.entries.size)
    }

    // ── Con un bolsillo ─────────────────────────────────────────────────────────────────────

    /** [TM-PKT-113] */
    @Test
    fun `con dinero separado no se ofrece separar mas`() = runTest {
        for (stage in PocketStage.entries) {
            val world = PayerWorld()
            val pocket = world.ready()
            ok(world.app.store.update(pocket) { it.copy(stage = stage) })
            val screen = world.pocketViewModel()
            val expected = when (stage) {
                PocketStage.OPENING -> PocketView.DOUBTFUL
                PocketStage.OPEN -> PocketView.NO_RECEIPTS
                PocketStage.READY -> PocketView.READY
                PocketStage.REJECTED -> PocketView.REJECTED
                // Ya volvió todo: se empieza de nuevo.
                PocketStage.REFUNDED -> PocketView.FORM
            }
            assertEquals("$stage", expected, screen.now().view)
            assertFalse("$stage", screen.now().canOpenAnother)
            screen.openAnother()
            assertEquals("$stage", expected, screen.now().view)
        }
    }

    @Test
    fun `gastado el bolsillo se puede separar mas, y volver atras`() = runTest {
        val pocket = world.ready()
        world.pay(pocket)
        val screen = world.pocketViewModel()
        assertEquals(PocketView.SPENT, screen.now().view)
        assertEquals("lo que sobró", 265_200_000L - 127_500_000, screen.now().leftover(pocket))
        assertFalse("se gastó, y el plazo sigue", screen.now().late)
        assertTrue(screen.now().canOpenAnother)

        screen.openAnother()
        assertEquals(PocketView.FORM, screen.now().view)
        screen.backToPocket()
        assertEquals(PocketView.SPENT, screen.now().view)

        world.passes(1)
        screen.openAnother()
        screen.open()
        assertEquals("el nuevo", PocketView.READY, screen.now().view)
        assertEquals("el de antes no se pierde de vista", listOf(pocket.key), screen.now().money?.others?.map { it.key })
    }

    @Test
    fun `lo que no se sabe si se separo se repite sin separar dos veces`() = runTest {
        world.contract.silent = true
        val screen = world.pocketViewModel()
        screen.open()
        assertEquals(PocketView.DOUBTFUL, screen.now().view)

        world.contract.silent = false
        screen.resume()
        assertEquals(PocketView.READY, screen.now().view)
        assertEquals(1, world.contract.entries.size)
        assertEquals("solo se mandó una vez", 1, world.kit.calls.count { it.function == "open" })
    }

    /** [TM-PKT-233] Conserva los plazos de la primera vez: el dinero se quedaría parado tres días por unos minutos para pagar. */
    @Test
    fun `lo que no se llego a separar no se separa cuando ya casi no queda plazo`() = runTest {
        world.contract.lost = true
        val screen = world.pocketViewModel()
        screen.open()
        assertEquals(PocketView.DOUBTFUL, screen.now().view)
        world.contract.lost = false

        val payUntil = checkNotNull(screen.now().pocket).times.payUntil
        world.phone.now = payUntil - HOUR + 1
        screen.resume()
        assertEquals("no se mandó nada más", 0, world.contract.entries.size)
        assertFalse(screen.now().canResume)

        world.phone.now = payUntil - HOUR
        screen.resume()
        assertEquals(1, world.contract.entries.size)
    }

    /** [TM-PKT-166] Quien intenta separar dinero no puede leer que «ya volvió». */
    @Test
    fun `si al repetirlo tampoco se sabe, no se habla de un reembolso`() = runTest {
        world.contract.silent = true
        val screen = world.pocketViewModel()
        screen.open()
        world.chain.onEntry = { _, _ -> ChainResult.Failed(ChainFailure.Network("sin red")) }
        screen.resume()
        assertEquals(PocketView.DOUBTFUL, screen.now().view)
        assertEquals(text(R.string.pocket_doubtful_still), screen.now().problem)
    }

    /** [TM-PKT-167] */
    @Test
    fun `pasado el plazo no se ofrece pagar, por muchos dias que pasen sin señal`() = runTest {
        world.ready()
        for (day in 1..2) {
            world.phone.elapsed += 24 * HOUR
            world.phone.now += 24 * HOUR
            val screen = world.pocketViewModel()
            assertEquals("día $day", PocketView.SPENT, screen.now().view)
            assertTrue("y se dice por qué", screen.now().late)
            assertTrue(screen.now().canOpenAnother)
        }
        world.phone.boots = 8
        assertEquals("recién reiniciado no se sabe", PocketView.READY, world.pocketViewModel().now().view)
    }

    /** [TM-PKT-114] El dinero está separado, y no sirve para pagar: hay que decir cuándo vuelve. */
    @Test
    fun `rechazado por el verificador no paga, y al acabar el plazo se recupera todo`() = runTest {
        world.rejects = "software_key"
        val screen = world.pocketViewModel()
        screen.open()
        val pocket = checkNotNull(screen.now().pocket)
        assertEquals(PocketView.REJECTED, screen.now().view)
        assertFalse(screen.now().now.canRefund(pocket))
        assertEquals(265_200_000L, screen.now().leftover(pocket))
        screen.refund(pocket)
        assertFalse("antes de tiempo no se manda nada", world.contract.entries.values.single().refunded)
        assertNull("ni se intenta: el contrato diría que no", screen.now().problem)

        world.afterTheDeadline(pocket)
        val later = world.pocketViewModel()
        assertEquals("sigue diciendo por qué", PocketView.REJECTED, later.now().view)
        later.refund(checkNotNull(later.now().pocket))
        assertEquals(UiText.Resource(R.string.pocket_refund_done, listOf(UiText.ExactUsdc(265_200_000))), later.now().done)
        assertEquals("se puede empezar de nuevo", PocketView.FORM, later.now().view)
    }

    @Test
    fun `sin recibos se piden desde la pantalla, y sin internet se dice`() = runTest {
        val screen = world.pocketViewModel()
        // El relayer da la comprobación de antes de abrir, y después se cae.
        world.contract.onOpen = { world.relayerIsUp = false }
        val opening = launch { screen.open() }
        testScheduler.advanceTimeBy(15_000)
        opening.join()
        assertEquals(PocketView.NO_RECEIPTS, screen.now().view)
        assertEquals(text(R.string.pocket_no_receipts_no_signal), screen.now().problem)

        world.relayerIsUp = true
        screen.askReceipts()
        assertEquals(PocketView.READY, screen.now().view)
        assertNull(screen.now().problem)
    }

    @Test
    fun `si no se sabe si el dinero volvio, se dice y no se da por hecho`() = runTest {
        val pocket = world.ready()
        world.afterTheDeadline(pocket)
        val screen = world.pocketViewModel()
        assertEquals(PocketView.SPENT, screen.now().view)
        world.contract.lost = true
        screen.refund(pocket)
        assertEquals(text(R.string.pocket_refund_unknown), screen.now().problem)
        assertNull(screen.now().done)
        assertEquals(PocketView.SPENT, screen.now().view)
    }

    // ── Los pagos ───────────────────────────────────────────────────────────────────────────

    @Test
    fun `un pago a medias se firma y se enseña, o se descarta`() = runTest {
        val pocket = world.ready(count = 2)
        val first = ok(world.app.signer.prepare(pocket, V2Fixtures.MERCHANT, "Café", 10_000_000, true))
        val screen = world.pocketViewModel()
        assertTrue(screen.now().canSign(first))
        assertEquals("su llave no se ofrece", 1, screen.now().left)
        screen.sign(first)
        assertEquals(first.key, screen.now().signed?.key)
        assertTrue(checkNotNull(screen.now().signed).signature != null)
        screen.shown()
        assertNull(screen.now().signed)

        val second = ok(world.app.signer.prepare(pocket, V2Fixtures.MERCHANT, "Café", 10_000_000, true))
        screen.discard(second)
        assertEquals(listOf(first.key), screen.now().money?.sent?.map { it.key })
        assertEquals("y su llave vuelve a servir", 1, screen.now().left)
    }

    @Test
    fun `pasado el plazo, un pago a medias ya no se firma`() = runTest {
        val pocket = world.ready(count = 2)
        val payment = ok(world.app.signer.prepare(pocket, V2Fixtures.MERCHANT, "Café", 10_000_000, true))
        world.passes(17_281)
        val screen = world.pocketViewModel()
        assertEquals(PocketView.SPENT, screen.now().view)
        assertFalse(screen.now().canSign(payment))
        screen.sign(payment)
        assertTrue(world.keys.signed.isEmpty())
    }

    /** [TM-PKT-115] */
    @Test
    fun `mientras se ve, un pago pasa a cobrado sin salir y volver a entrar`() = runTest {
        val pocket = world.ready()
        val (_, container) = world.pay(pocket)
        val screen = world.pocketViewModel()
        val watching = launch { screen.watch() }
        runCurrent()
        assertEquals(SentState.WAITING, screen.payment())

        world.contract.collect(container)
        testScheduler.advanceTimeBy(19_000)
        assertEquals("todavía no ha vuelto a preguntar", SentState.WAITING, screen.payment())
        testScheduler.advanceTimeBy(2_000)
        assertEquals(SentState.COLLECTED, screen.payment())
        assertTrue("y deja de preguntar", watching.isCompleted)
    }

    // ── Lo que no se puede ──────────────────────────────────────────────────────────────────

    @Test
    fun `si lo guardado no se puede leer no se ofrece separar mas`() = runTest {
        world.ready()
        world.disk.unreadable = true
        world.reopen()
        val screen = world.pocketViewModel()
        assertEquals(PocketView.BLOCKED, screen.now().view)
        assertEquals(RaizErrorCode.OFFLINE_STORE_UNREADABLE.toUiText(), screen.now().blocked)
    }

    @Test
    fun `un telefono que no sirve se entera antes, y su bolsillo de otro dia se sigue viendo`() = runTest {
        world.keys.phoneIsGood = false
        assertEquals(PocketView.UNSUPPORTED, world.pocketViewModel().now().view)
        world.keys.phoneIsGood = true
        world.ready()
        world.keys.phoneIsGood = false
        assertEquals(PocketView.READY, world.pocketViewModel().now().view)
    }

    @Test
    fun `cada wallet ve lo suyo, y sin wallet no hay nada`() = runTest {
        world.ready()
        assertEquals("la otra wallet del teléfono", PocketView.FORM, world.pocketViewModel(world.seed).now().view)
        assertEquals(PocketView.BLOCKED, world.pocketViewModel(wallet = null).now().view)
        assertTrue(world.pocketViewModel(unlock = true).now().requireUnlock)
        assertEquals(CAP, world.mine().current?.terms?.cap)
    }
}
