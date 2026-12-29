package com.raiz.app.ui.cobros

import androidx.lifecycle.viewModelScope
import com.raiz.app.R
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.pocket.AttestationLevel
import com.raiz.app.data.pocket.EnvelopeContainer
import com.raiz.app.data.pocket.IncomingEnvelope
import com.raiz.app.data.pocket.MerchantPhone
import com.raiz.app.data.pocket.PayerWorld
import com.raiz.app.data.pocket.Reading
import com.raiz.app.data.pocket.ReceivedEnvelope
import com.raiz.app.data.pocket.Refusal
import com.raiz.app.data.pocket.Settlement
import com.raiz.app.ui.i18n.UiText
import com.raiz.app.ui.i18n.toUiText
import com.raiz.app.ui.pay.MainDispatcherRule
import com.raiz.app.ui.pay.PayFixtures
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Lo que pasa al escanear un pago sin señal, hasta que la persona lo acepta. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class ReceiveEnvelopeViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    private val world = PayerWorld()
    private val shop = MerchantPhone(world)

    private fun ReceiveEnvelopeViewModel.now(): ReceiveState = state.value

    private fun ReceiveEnvelopeViewModel.mine(): IncomingEnvelope = (now().reading as Reading.Mine).envelope

    @Before
    fun connected() = shop.signal(true)

    /** 12,5 para este comercio, que se queda sin señal después de haberla tenido. */
    private suspend fun signedOffline(): EnvelopeContainer {
        shop.connect()
        return world.pay(world.ready()).second.also { shop.signal(false) }
    }

    // ── Aceptar ─────────────────────────────────────────────────────────────────────────────

    /** [TM-PKT-178] */
    @Test
    fun `sin confirmar no se guarda, y al confirmar se guarda lo que se veia`() = runTest {
        val container = signedOffline()
        val screen = shop.receiveViewModel(container.encode())
        assertEquals(ReceiveView.MINE, screen.now().view)
        assertEquals("todavía no se guarda nada", emptyList<ReceivedEnvelope>(), shop.received())

        val shown = screen.mine()
        screen.accept(shown.copy(container = shown.container.copy(envelope = shown.container.envelope.copy(amount = 1))))
        assertEquals("solo vale lo que se veía", emptyList<ReceivedEnvelope>(), shop.received())

        screen.accept(shown)
        val saved = ReceivedEnvelope(container, shop.phone.now, AttestationLevel.B, shown.collectByMillis)
        assertEquals(listOf(saved), shop.received())
        assertEquals("con eso se pasa a ver cómo va", saved, screen.now().accepted)
        assertEquals("y se cobrará solo al volver la señal", listOf("schedule"), shop.scheduler.asked)

        screen.accept(shown)
        assertEquals("otro toque no hace nada", 1, shop.received().size)
        assertNull(screen.now().problem)
    }

    /** [TM-PKT-179] El relayer puede cobrarlo y la respuesta perderse: lo que hay que recordar se guarda antes de pedir nada. */
    @Test
    fun `con señal tambien se anota la llave antes de enviar`() = runTest {
        shop.connect()
        val container = world.pay(world.ready()).second
        val screen = shop.receiveViewModel(container.encode())
        assertTrue(screen.mine().online)
        screen.accept(screen.mine())
        assertEquals(listOf(container), shop.received().map { it.container })
        assertEquals("todavía no se ha enviado", emptyList<String>(), world.asked.filter { it == "/v1/envelopes" })
        assertEquals("esa llave ya no se acepta otra vez", ReceiveView.KNOWN, shop.receiveViewModel(container.encode()).now().view)
    }

    /** Aunque el disco esté guardando otra cosa y todavía no haya empezado con esta. */
    @Test
    fun `si se cierra la pantalla al aceptar, queda guardado`() = runTest {
        val shop = MerchantPhone(world, storage = StandardTestDispatcher(testScheduler))
        shop.connect()
        val pocket = world.ready(count = 2)
        val (one, other) = List(2) { world.pay(pocket).second }
        shop.signal(false)
        val screen = shop.receiveViewModel(one.encode())
        runCurrent()
        launch(start = CoroutineStart.UNDISPATCHED) { shop.app.settler.accept(other) }
        screen.accept(screen.mine())
        assertTrue(screen.now().working)
        screen.viewModelScope.cancel()
        runCurrent()
        assertEquals(setOf(one, other), shop.received().map { it.container }.toSet())
        assertEquals("y se cobrarán al volver la señal", listOf("schedule", "schedule"), shop.scheduler.asked)
    }

    /** [TM-PKT-180] La venta se entrega al ver «aceptado»: si no quedó guardado, no se puede decir. */
    @Test
    fun `si el disco falla no se acepta`() = runTest {
        val screen = shop.receiveViewModel(signedOffline().encode())
        shop.disk.full = true
        screen.accept(screen.mine())
        assertNull(screen.now().accepted)
        assertFalse(screen.now().working)
        assertEquals(RaizErrorCode.OFFLINE_NOT_SAVED.toUiText(), screen.now().problem)

        shop.disk.full = false
        screen.accept(screen.mine())
        assertEquals("se puede repetir", 1, shop.received().size)
        assertNull(screen.now().problem)
    }

    /** [TM-PKT-181] */
    @Test
    fun `si el monto no es el que se puso en Cobros, avisa`() = runTest {
        val text = signedOffline().encode()
        assertEquals(130_000_000L, shop.receiveViewModel(text, amount = 130_000_000).now().otherAmount)
        assertNull("es el mismo", shop.receiveViewModel(text, amount = 125_000_000).now().otherAmount)
        assertNull("no se puso ninguno", shop.receiveViewModel(text).now().otherAmount)
    }

    /** [TM-PKT-182] El contrato no le pagaría, y para entonces la venta ya está entregada. */
    @Test
    fun `una cuenta que no es comercio no acepta sobres`() = runTest {
        val container = world.pay(world.ready()).second
        world.contract.merchants.clear()
        val screen = shop.receiveViewModel(container.encode())
        assertEquals(ReceiveView.REFUSED to Reading.Refused(Refusal.NOT_A_MERCHANT), screen.now().view to screen.now().reading)
        screen.accept(IncomingEnvelope(container, level = null, collectByMillis = 0, online = true))
        assertEquals(emptyList<ReceivedEnvelope>(), shop.received())
    }

    // ── Leer ────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `mientras se comprueba se dice, y no se puede aceptar nada`() = runTest {
        shop.connect()
        val container = world.pay(world.ready()).second
        val answer = CompletableDeferred<Unit>()
        shop.antenna.before = { answer.await() }
        val screen = shop.receiveViewModel(container.encode())
        assertEquals(ReceiveView.READING, screen.now().view)
        answer.complete(Unit)
        assertEquals(ReceiveView.MINE, screen.now().view)
    }

    /** Se quedó sin saber el ledger, y basta con un momento de internet. */
    @Test
    fun `al volver la señal se comprueba otra vez lo mismo`() = runTest {
        val container = signedOffline()
        shop.phone.boots = 8
        val screen = shop.receiveViewModel(container.encode(), amount = 1)
        assertEquals(Reading.Refused(Refusal.NO_ESTIMATE), screen.now().reading)
        shop.signal(true)
        screen.check()
        assertEquals(container, screen.mine().container)
        assertEquals("con el monto que se había puesto", 1L, screen.now().otherAmount)
    }

    @Test
    fun `escanear otro desde aqui sustituye al anterior`() = runTest {
        shop.connect()
        val pocket = world.ready(count = 2)
        val (one, other) = List(2) { world.pay(pocket).second }
        val screen = shop.receiveViewModel("cualquier otra cosa")
        assertEquals(Reading.Refused(Refusal.FORMAT), screen.now().reading)
        screen.scanned(one.encode())
        assertEquals(one, screen.mine().container)
        val before = screen.mine()
        screen.scanned(other.encode())
        assertEquals(other, screen.mine().container)
        screen.accept(before)
        assertEquals("aceptar el de antes no hace nada", emptyList<ReceivedEnvelope>(), shop.received())
        screen.check()
        assertEquals("comprobar otra vez es con el último", other, screen.mine().container)
    }

    /** Se acaba de abrir, y el servidor que contesta va un poco por detrás. */
    @Test
    fun `si la red aun no conoce el bolsillo se puede comprobar otra vez`() = runTest {
        shop.connect()
        val container = world.pay(world.ready()).second
        val entry = checkNotNull(world.contract.entries.remove(container.pocketId))
        val screen = shop.receiveViewModel(container.encode())
        assertEquals(ReceiveView.BLOCKED to RaizErrorCode.POCKET_NOT_FOUND.toUiText(), screen.now().run { view to blocked })
        world.contract.entries[container.pocketId] = entry
        screen.check()
        assertEquals(container, screen.mine().container)
    }

    @Test
    fun `si no se puede leer lo guardado se dice, y no se acepta a ciegas`() = runTest {
        val container = signedOffline()
        shop.disk.unreadable = true
        shop.reopen()
        val screen = shop.receiveViewModel(container.encode())
        assertEquals(ReceiveView.BLOCKED, screen.now().view)
        assertEquals(RaizErrorCode.OFFLINE_STORE_UNREADABLE.toUiText(), screen.now().blocked)
    }

    // ── El de otro comercio ─────────────────────────────────────────────────────────────────

    private val helper = MerchantPhone(world, world.seed)

    private fun ReceiveEnvelopeViewModel.another(): IncomingEnvelope = (now().reading as Reading.Another).envelope

    private suspend fun TestScope.helped(container: EnvelopeContainer): ReceiveEnvelopeViewModel =
        helper.receiveViewModel(container.encode()).also {
            it.help(it.another())
            runCurrent()
        }

    /** [TM-PKT-183] */
    @Test
    fun `el pago de otro comercio se cobra para el, sin guardarlo aqui`() = runTest {
        val container = world.pay(world.ready()).second
        val before = helper.receiveViewModel(container.encode())
        assertEquals(ReceiveView.ANOTHER, before.now().view)
        assertEquals("con el nombre que dice la red", PayFixtures.MERCHANT_NAME, before.now().merchantText)
        assertEquals("solo con mirarlo no se cobra", 0, world.contract.entries.getValue(container.pocketId).paid.size)

        val screen = helped(container)
        assertEquals(ReceiveView.HELPED, screen.now().view)
        assertEquals(world.contract.entries.getValue(container.pocketId).paid.getValue(0).first, (screen.now().outcome as Settlement.Collected).txHash)
        assertEquals("aquí no queda nada", emptyMap<String, String>(), helper.disk.entries)
    }

    /** [TM-PKT-247] Se llega aquí porque el otro teléfono no pudo: que falle el servicio es lo normal. */
    @Test
    fun `sin el servicio tambien se cobra el de otro comercio`() = runTest {
        val container = world.pay(world.ready()).second
        world.relayerIsUp = false
        val screen = helped(container)
        assertEquals(ReceiveView.HELPED, screen.now().view)
        assertEquals(world.contract.entries.getValue(container.pocketId).paid.getValue(0).first, (screen.now().outcome as Settlement.Collected).txHash)
        assertNull(screen.now().problem)
    }

    @Test
    fun `sin el nombre del otro comercio se ve su direccion abreviada`() = runTest {
        val container = world.pay(world.ready()).second
        world.contract.merchants.clear()
        assertEquals(ReceiveView.ANOTHER, helper.receiveViewModel(container.encode()).now().view)
        val merchant = container.envelope.merchant
        assertTrue(helper.receiveViewModel(container.encode()).now().merchantText.run { startsWith(merchant.take(4)) && endsWith(merchant.takeLast(4)) })
    }

    /** [TM-PKT-184] «Enviado» no es «cobrado». Se espera un poco a que se vea, y si no, se puede mirar otra vez. */
    @Test
    fun `si la red aun no lo muestra no se dice cobrado, y se puede mirar otra vez`() = runTest {
        val container = world.pay(world.ready()).second
        world.insteadOfSettling = { world.paid("ab".repeat(32)) }
        helper.accounts.isUp = false
        val screen = helper.receiveViewModel(container.encode())
        screen.help(screen.another())
        assertTrue(screen.now().working)
        testScheduler.advanceTimeBy(8_001)
        assertEquals("se miró tres veces, en ocho segundos", 3, world.asked.count { it == "/v1/envelopes" })
        assertEquals(ReceiveView.HELPED, screen.now().view)
        assertFalse(screen.now().working)
        assertNull(screen.now().outcome)

        world.contract.collect(container)
        screen.help(screen.another())
        assertTrue(screen.now().outcome is Settlement.Collected)
        assertEquals(1, world.contract.entries.getValue(container.pocketId).paid.size)
    }

    @Test
    fun `si no se pudo cobrar para otro se dice por que`() = runTest {
        val container = world.pay(world.ready()).second
        world.relayerIsUp = false
        helper.accounts.isUp = false
        val screen = helped(container)
        assertEquals(ReceiveView.ANOTHER, screen.now().view)
        assertEquals("no es verdad que haya que mirar si salió: repetirlo no lo cobra dos veces",
            UiText.Resource(R.string.collect_help_no_answer), screen.now().problem)
        world.relayerIsUp = true
        world.insteadOfSettling = { world.refusal(429, "RATE_LIMITED") }
        assertEquals(RaizErrorCode.RATE_LIMITED.toUiText(), helped(container).now().problem)
        // Repetirlo no sirve, ni desde aquí ni desde otro teléfono: todos usan el mismo servicio.
        for ((status, code) in listOf(503 to "TX_OUTCOME_UNKNOWN", 404 to "NOT_FOUND")) {
            world.insteadOfSettling = { world.refusal(status, code) }
            assertEquals(code, UiText.Resource(R.string.collect_problem_service), helped(container).now().problem)
        }
    }

    /** Dos teléfonos lo cobran a la vez, o quien lo aceptó ya tuvo señal. */
    @Test
    fun `si el otro comercio ya lo cobro, se dice`() = runTest {
        val container = world.pay(world.ready()).second
        world.contract.collect(container)
        val screen = helper.receiveViewModel(container.encode())
        assertEquals(ReceiveView.PAID, screen.now().view)
        assertFalse("no es de esta cuenta", container.envelope.merchant == screen.now().address)
    }
}
