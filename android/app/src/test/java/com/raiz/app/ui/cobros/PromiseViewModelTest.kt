package com.raiz.app.ui.cobros

import com.raiz.app.R
import com.raiz.app.data.chain.V2Fixtures.MERCHANT
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.pocket.EnvelopeContainer
import com.raiz.app.data.pocket.EnvelopeSettler.Companion.IN_FLIGHT_MILLIS
import com.raiz.app.data.pocket.MerchantPhone
import com.raiz.app.data.pocket.OnlineCheck
import com.raiz.app.data.pocket.PayerWorld
import com.raiz.app.data.pocket.PayerWorld.Companion.ok
import com.raiz.app.data.pocket.Settlement
import com.raiz.app.data.wallet.WalletSigner
import com.raiz.app.ui.i18n.UiText
import com.raiz.app.ui.i18n.toUiText
import com.raiz.app.ui.pay.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Un pago aceptado, desde que se guarda hasta que se cobra. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class PromiseViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    private val world = PayerWorld()

    /** Con frase semilla. */
    private val seedShop = MerchantPhone(world)

    /** Con passkey, que para cobrar no hace falta. */
    private val shop = MerchantPhone(world, WalletSigner.SmartAccount(MERCHANT) { error("cobrar no pide la passkey") })

    /** 12,5 que ese comercio aceptó. */
    private suspend fun accepted(shop: MerchantPhone = this.shop): EnvelopeContainer {
        shop.connect()
        val container = world.pay(world.ready()).second
        ok(shop.app.settler.accept(container))
        return container
    }

    private fun PromiseViewModel.now(): PromiseUiState = state.value

    private fun TestScope.watching(screen: PromiseViewModel): Job = launch { screen.watch() }.also { runCurrent() }

    private fun posts() = world.asked.count { it == "/v1/envelopes" }

    /** [TM-PKT-185] */
    @Test
    fun `con señal se cobra al abrirla, y se ve la transaccion`() = runTest {
        for (shop in listOf(shop, seedShop)) {
            shop.signal(true)
            val container = accepted(shop)
            val screen = shop.promiseViewModel(container)
            assertEquals(PromiseView.WAITING, screen.now().view)
            val watching = watching(screen)
            assertEquals(PromiseView.COLLECTED, screen.now().view)
            val (txHash, _) = world.contract.entries.getValue(container.pocketId).paid.getValue(0)
            assertEquals(txHash, (screen.now().promise?.settlement as Settlement.Collected).txHash)
            assertTrue("ya no hay nada que mirar", watching.isCompleted)
        }
        assertEquals("los dos por el relayer", 2, posts())
    }

    /** [TM-PKT-246] La persona no tiene que hacer nada, ni enterarse de por dónde se cobra. */
    @Test
    fun `si el servicio no contesta lo cobra este telefono, y mientras tanto se ve que lo esta cobrando`() = runTest {
        val container = accepted()
        shop.signal(true)
        world.relayerIsUp = false
        val account = CompletableDeferred<Unit>()
        shop.accounts.before = { account.await() }
        val screen = shop.promiseViewModel(container)
        val watching = watching(screen)
        assertEquals(PromiseState.SENDING, screen.now().promise?.state(shop.phone.now))
        account.complete(Unit)
        runCurrent()
        assertEquals(PromiseView.COLLECTED, screen.now().view)
        val (txHash, _) = world.contract.entries.getValue(container.pocketId).paid.getValue(0)
        assertEquals(txHash, (screen.now().promise?.settlement as Settlement.Collected).txHash)
        assertTrue(watching.isCompleted)
    }

    /** [TM-PKT-186] */
    @Test
    fun `sin señal sigue en camino, y se cobra sola cuando vuelve`() = runTest {
        val container = accepted()
        shop.signal(false)
        val screen = shop.promiseViewModel(container)
        val watching = watching(screen)
        assertEquals(PromiseView.WAITING, screen.now().view)
        assertEquals(PromiseState.WAITING, screen.now().promise?.state(shop.phone.now))
        shop.signal(true)
        testScheduler.advanceTimeBy(10_001)
        assertEquals(PromiseView.COLLECTED, screen.now().view)
        assertTrue(watching.isCompleted)
    }

    /** [TM-PKT-269] Con dos firmas de la misma llave solo cobra la primera que llega. Si fue la otra, este se entera al volver la señal. */
    @Test
    fun `si la llave ya pago otra cosa se dice, y no se envia nada`() = runTest {
        val container = accepted()
        shop.signal(false)
        val screen = shop.promiseViewModel(container)
        val watching = watching(screen)
        world.contract.collect(container.copy(envelope = container.envelope.copy(amount = 1)))
        shop.signal(true)
        testScheduler.advanceTimeBy(10_001)
        assertEquals(PromiseView.CLOSED, screen.now().view)
        assertEquals(Settlement.Void(OnlineCheck.Reason.USED), screen.now().promise?.settlement)
        assertEquals(0 to 0, posts() to shop.accounts.asked)
        assertTrue(watching.isCompleted)
    }

    /** Lo cobró otro teléfono con el QR que enseñaba este. */
    @Test
    fun `si lo cobra otro telefono, este se entera`() = runTest {
        val container = accepted()
        world.relayerIsUp = false
        shop.accounts.isUp = false
        val screen = shop.promiseViewModel(container)
        val watching = watching(screen)
        assertEquals(PromiseView.WAITING, screen.now().view)
        val txHash = world.contract.collect(container)
        testScheduler.advanceTimeBy(10_001)
        assertEquals(txHash, (screen.now().promise?.settlement as? Settlement.Collected)?.txHash)
        watching.cancel()
    }

    /** [TM-PKT-187] Pedido a mano se contesta siempre: un botón que no dice nada parece roto. */
    @Test
    fun `cobrarlo a mano dice por que no se pudo`() = runTest {
        val container = accepted()
        shop.signal(false)
        val screen = shop.promiseViewModel(container)
        screen.collect()
        assertEquals(UiText.Resource(R.string.collect_now_no_signal), screen.now().problem)
        assertFalse(screen.now().working)

        // Con señal de Android, y sin que conteste nadie.
        shop.signal(true)
        shop.hasSignal = false
        screen.collect()
        assertEquals(UiText.Resource(R.string.collect_now_no_answer), screen.now().problem)

        // Contesta la red, el servicio que los cobra dice que no, y desde aquí tampoco se puede.
        shop.hasSignal = true
        shop.accounts.isUp = false
        world.insteadOfSettling = { world.refusal(503, "TX_OUTCOME_UNKNOWN") }
        screen.collect()
        assertEquals(UiText.Resource(R.string.collect_now_same), screen.now().problem)
        assertEquals(RaizErrorCode.OUTCOME_UNKNOWN, screen.now().promise?.problem)

        world.insteadOfSettling = null
        screen.collect()
        assertEquals(PromiseView.COLLECTED, screen.now().view)
        assertNull("cobrado, ya no hay nada que explicar", screen.now().problem)
    }

    /** Lo que se dijo al tocar el botón era de entonces. */
    @Test
    fun `el aviso desaparece cuando el pago cambia`() = runTest {
        val container = accepted()
        shop.signal(false)
        val screen = shop.promiseViewModel(container)
        screen.collect()
        assertEquals(UiText.Resource(R.string.collect_now_no_signal), screen.now().problem)
        shop.signal(true)
        shop.accounts.isUp = false
        world.insteadOfSettling = { world.paid("ab".repeat(32)) }
        val watching = watching(screen)
        assertEquals(PromiseState.SENDING, screen.now().promise?.state(shop.phone.now))
        assertNull(screen.now().problem)
        watching.cancel()
    }

    /** [TM-PKT-218] Con el servicio sin contestar, a cada pago se le espera medio minuto. */
    @Test
    fun `el que se mira se cobra antes que los demas`() = runTest {
        shop.connect()
        val pocket = world.ready(count = 3)
        val payments = List(3) { world.pay(pocket).second.also { ok(shop.app.settler.accept(it)) } }
        shop.signal(true)
        // El primero que llega se cobra. A los demás no les contesta nadie.
        world.insteadOfSettling = { if (posts() > 1) awaitCancellation() else null }
        val screen = shop.promiseViewModel(payments.last())
        val watching = watching(screen)
        assertEquals(setOf(2), world.contract.entries.getValue(pocket.terms.pocketId).paid.keys)
        assertEquals(PromiseView.COLLECTED, screen.now().view)
        watching.cancel()
    }

    /** [TM-PKT-219] */
    @Test
    fun `pedirlo a mano no espera a que acaben todos los demas`() = runTest {
        shop.connect()
        val pocket = world.ready(count = 4)
        val payments = List(4) { world.pay(pocket).second.also { ok(shop.app.settler.accept(it)) } }
        shop.signal(true)
        shop.accounts.isUp = false
        val answers = List(4) { CompletableDeferred<Unit>() }
        world.insteadOfSettling = {
            answers[posts() - 1].await()
            world.refusal(503, "RPC_UNREACHABLE")
        }
        val all = launch { shop.app.settler.settleAll() }
        runCurrent()
        val screen = shop.promiseViewModel(payments.last())
        screen.collect()
        for (answer in answers.take(2)) {
            assertTrue(screen.now().working)
            answer.complete(Unit)
            runCurrent()
        }
        assertFalse("esperó al que ya había empezado, y nada más", screen.now().working)
        assertEquals(UiText.Resource(R.string.collect_now_same), screen.now().problem)
        all.cancel()
    }

    /** [TM-PKT-188] El relayer acepta tres intentos fallidos por llave: insistir cada poco gasta los de otro teléfono. */
    @Test
    fun `si alguien dijo que no, se insiste con mas calma`() = runTest {
        val container = accepted()
        world.insteadOfSettling = { world.refusal(422, "CONTRACT_ERROR") }
        shop.accounts.isUp = false
        shop.signal(true)
        val screen = shop.promiseViewModel(container)
        val watching = watching(screen)
        assertEquals(1, posts())
        assertTrue("se propone otro teléfono", screen.now().promise?.isStuck(shop.phone.now) == true)
        testScheduler.advanceTimeBy(50_000)
        assertEquals("aún no toca", 1, posts())
        testScheduler.advanceTimeBy(10_001)
        assertEquals(2, posts())
        watching.cancel()
    }

    /** [TM-PKT-220] Si cada reenvío dijera «Cobrando», el botón estaría apagado siempre, y nadie probaría con otro teléfono. */
    @Test
    fun `si el servicio no contesta se dice desde el primer intento, y se sigue diciendo`() = runTest {
        val container = accepted()
        shop.signal(true)
        world.insteadOfSettling = { world.refusal(503, "RPC_UNREACHABLE") }
        shop.accounts.isUp = false
        val screen = shop.promiseViewModel(container)
        val watching = watching(screen)
        val seen = mutableSetOf<PromiseState?>()
        val seeing = launch { screen.state.collect { seen += it.promise?.state(it.nowMillis) } }
        repeat(15) {
            shop.waits(10_000)
            testScheduler.advanceTimeBy(10_000)
            runCurrent()
            assertTrue("se propone otro teléfono", screen.now().run { promise?.isStuck(nowMillis) } == true)
        }
        assertEquals("se reenvió cada minuto", 3, posts())
        assertEquals(setOf<PromiseState?>(PromiseState.UNANSWERED), seen)
        seeing.cancel()
        watching.cancel()
    }

    /** [TM-PKT-189] La respuesta se perdió: no se dice ni que sí ni que no. */
    @Test
    fun `enviado y sin respuesta no es cobrado ni fallido`() = runTest {
        val container = accepted()
        world.insteadOfSettling = { world.paid("ab".repeat(32)) }
        shop.accounts.isUp = false
        shop.signal(true)
        val screen = shop.promiseViewModel(container)
        val watching = watching(screen)
        assertEquals(PromiseState.SENDING, screen.now().promise?.state(shop.phone.now))
        assertEquals("sigue a la vista, por si hay que cobrarlo con otro", PromiseView.WAITING, screen.now().view)
        assertEquals(PromiseState.UNANSWERED, screen.now().promise?.state(shop.phone.now + IN_FLIGHT_MILLIS))
        assertTrue(screen.now().promise?.isStuck(shop.phone.now + IN_FLIGHT_MILLIS) == true)
        watching.cancel()
    }

    @Test
    fun `el contrato dice que esta pagado, y falta la transaccion`() = runTest {
        val container = accepted()
        ok(shop.app.store.update(shop.received().single()) { it.settled(Settlement.Paid(lost = false)) })
        val shown = shop.promiseViewModel(container).now()
        assertEquals("sin transacción no se dice «cobrado»", PromiseView.CLOSED, shown.view)
        assertEquals(PromiseState.PAID, shown.promise?.state(shop.phone.now))
    }

    @Test
    fun `si ya no se puede cobrar se dice, y se deja de intentar`() = runTest {
        val container = accepted()
        world.chain.ledger = container.receipt.redeemUntil + 1
        shop.signal(true)
        val screen = shop.promiseViewModel(container)
        assertTrue(watching(screen).isCompleted)
        assertEquals(PromiseView.CLOSED, screen.now().view)
        assertEquals(PromiseState.FAILED, screen.now().promise?.state(shop.phone.now))
    }

    @Test
    fun `lo que no es de esta wallet no se enseña`() = runTest {
        val container = accepted()
        assertEquals("otra llave", PromiseView.MISSING, shop.promiseViewModel(container.copy(envelope = container.envelope.copy(keyIndex = 3))).now().view)

        shop.disk.unreadable = true
        shop.reopen()
        val screen = shop.promiseViewModel(container)
        assertEquals(PromiseView.MISSING, screen.now().view)
        assertEquals(RaizErrorCode.OFFLINE_STORE_UNREADABLE.toUiText(), screen.now().blocked)
    }

    /** El reloj del teléfono se puede mover, y la red de prueba va a su ritmo: la hora sola no cierra un cobro. */
    @Test
    fun `pasada la hora se avisa, y se sigue intentando`() = runTest {
        shop.connect()
        val container = world.pay(world.ready()).second
        ok(shop.app.settler.accept(container, collectByMillis = shop.phone.now + 1_000))
        shop.signal(false)
        val screen = shop.promiseViewModel(container)
        assertFalse(checkNotNull(screen.now().promise).isLate(shop.phone.now))
        shop.waits(2_000)
        assertTrue(checkNotNull(screen.now().promise).isLate(shop.phone.now))
        assertEquals(PromiseView.WAITING, screen.now().view)
        shop.signal(true)
        screen.collect()
        assertEquals(PromiseView.COLLECTED, screen.now().view)
    }
}
