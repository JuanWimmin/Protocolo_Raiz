package com.raiz.app.ui.pocket

import com.raiz.app.data.chain.V2Fixtures.MERCHANT
import com.raiz.app.data.pocket.EnvelopeContainer
import com.raiz.app.data.pocket.PayerWorld
import com.raiz.app.data.pocket.PayerWorld.Companion.ok
import com.raiz.app.data.pocket.Settlement
import com.raiz.app.ui.pay.MainDispatcherRule
import com.raiz.app.ui.pocket.PocketSamples.HOUR
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** El QR de un pago y, cuando se cobra, sus cifras de verdad. */
@OptIn(ExperimentalCoroutinesApi::class)
class EnvelopeViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    private val world = PayerWorld()

    /** [TM-PKT-123] */
    @Test
    fun `el QR lleva el sobre que se guardo, con su recibo`() = runTest {
        val (payment, container) = world.pay(world.ready())
        world.reopen()
        val shown = world.envelopeViewModel(payment).state.value
        assertEquals(EnvelopeView.QR, shown.view)
        assertEquals(container, EnvelopeContainer.decode(checkNotNull(shown.content)))
        assertEquals("lo que quedaría en el bolsillo", 265_200_000L - 127_500_000, shown.leftover)
    }

    /** [TM-PKT-124] */
    @Test
    fun `al cobrarse aparecen las cifras del contrato, y si el aporte es otro se dice`() = runTest {
        val (payment, container) = world.pay(world.ready())
        val screen = world.envelopeViewModel(payment)
        val watching = launch { screen.watch() }
        runCurrent()
        assertEquals(EnvelopeView.QR, screen.state.value.view)
        assertNull(screen.state.value.otherContribution)

        val hash = world.contract.collect(container, contribution = 3_750_000)
        testScheduler.advanceTimeBy(20_001)
        val shown = screen.state.value
        assertEquals(EnvelopeView.COLLECTED, shown.view)
        val collected = shown.payment?.settlement as Settlement.Collected
        assertEquals(hash to 3_750_000L, collected.txHash to collected.contribution)
        assertEquals("lo que había calculado el teléfono", 2_500_000L, shown.otherContribution)
        assertEquals("lo que queda es lo que dice la red", 265_200_000L - 125_000_000 - 3_750_000, shown.leftover)
        assertTrue(watching.isCompleted)
    }

    @Test
    fun `cobrado con el aporte que se calculo, no se dice nada mas`() = runTest {
        val (payment, container) = world.pay(world.ready())
        world.contract.collect(container)
        world.app.keeper.refresh()
        val shown = world.envelopeViewModel(payment).state.value
        assertEquals(EnvelopeView.COLLECTED, shown.view)
        assertNull(shown.otherContribution)
    }

    /** El contrato dice que está pagado, y la transacción aún no aparece: ya no es una promesa. */
    @Test
    fun `cobrado sin su transaccion ya no enseña el QR, y se sigue buscando`() = runTest {
        val (payment, _) = world.pay(world.ready())
        ok(world.app.store.update(payment) { it.settled(Settlement.Paid(lost = false)) })
        val shown = world.envelopeViewModel(payment).state.value
        assertEquals(EnvelopeView.CLOSED, shown.view)
        assertEquals(SentState.PAID, shown.how)
        assertEquals(true, shown.payment?.pending)
    }

    /** [TM-PKT-171] Sin señal, el teléfono solo tiene sus relojes. */
    @Test
    fun `cuando ya no lo puede cobrar nadie, el QR deja de enseñarse`() = runTest {
        val (payment, _) = world.pay(world.ready())
        fun after(hours: Int): EnvelopeUiState {
            world.phone.elapsed += hours * HOUR
            world.phone.now += hours * HOUR
            return world.envelopeViewModel(payment).state.value
        }
        assertFalse(after(hours = 10).late)
        val nextDay = after(hours = 12)
        assertEquals("un comercio con señal todavía lo cobra", EnvelopeView.QR, nextDay.view)
        assertTrue(nextDay.late)

        val over = after(hours = 51)
        assertEquals(EnvelopeView.CLOSED to SentState.OVERDUE, over.view to over.how)
        assertEquals("pudo cobrarse sin que este teléfono se entere", 265_200_000L - 127_500_000, over.leftover)
    }

    @Test
    fun `lo que no se cobro, no se firmo o no es de esta wallet no enseña un QR`() = runTest {
        val pocket = world.ready(count = 2)
        val (payment, _) = world.pay(pocket)
        assertEquals("de otra wallet", EnvelopeView.MISSING, world.envelopeViewModel(payment, world.seed).state.value.view)
        val unfinished = ok(world.app.signer.prepare(pocket, MERCHANT, "Café", 10_000_000, true))
        assertEquals("sin firmar", EnvelopeView.CLOSED, world.envelopeViewModel(unfinished).state.value.view)

        world.afterTheDeadline(pocket)
        world.app.keeper.refresh()
        val shown = world.envelopeViewModel(payment).state.value
        assertEquals(EnvelopeView.CLOSED, shown.view)
        assertEquals(SentState.EXPIRED, shown.how)
        assertEquals("vuelve todo", 530_400_000L, shown.leftover)

        world.disk.unreadable = true
        world.reopen()
        assertEquals(EnvelopeView.MISSING, world.envelopeViewModel(payment).state.value.view)
    }
}
