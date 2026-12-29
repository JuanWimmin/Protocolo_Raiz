package com.raiz.app.ui.cobros

import com.raiz.app.data.chain.V2Fixtures.MERCHANT
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.pocket.EnvelopeContainer
import com.raiz.app.data.pocket.MerchantPhone
import com.raiz.app.data.pocket.MerchantStanding
import com.raiz.app.data.pocket.OnlineCheck
import com.raiz.app.data.pocket.PayerWorld
import com.raiz.app.data.pocket.PayerWorld.Companion.ok
import com.raiz.app.data.pocket.ReceivedEnvelope
import com.raiz.app.data.pocket.Settlement
import com.raiz.app.data.wallet.WalletSigner
import com.raiz.app.ui.cobros.InboxBlock.Kind.FAILED
import com.raiz.app.ui.cobros.InboxBlock.Kind.PAID
import com.raiz.app.ui.cobros.InboxBlock.Kind.WAITING
import com.raiz.app.ui.i18n.toUiText
import com.raiz.app.ui.pay.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

/** Los pagos sin señal que se ven en Cobros, encima de las ventas y sin mezclarse con ellas. */
@OptIn(ExperimentalCoroutinesApi::class)
class EnvelopeInboxTest {

    @get:Rule
    val main = MainDispatcherRule()

    private val world = PayerWorld()

    /** Con passkey, que para cobrar no hace falta. */
    private val shop = MerchantPhone(world, WalletSigner.SmartAccount(MERCHANT) { error("cobrar no pide la passkey") })

    /** Pagos de estos montos, que el comercio aceptó uno detrás de otro. */
    private suspend fun accepted(vararg amounts: Long): List<EnvelopeContainer> {
        shop.connect()
        val pocket = world.ready(count = amounts.size)
        return amounts.map { amount ->
            shop.waits(1_000)
            world.pay(pocket, amount).second.also { ok(shop.app.settler.accept(it)) }
        }
    }

    private suspend fun settle(container: EnvelopeContainer, news: Settlement) =
        shop.app.store.update(shop.received().single { it.container == container }) { it.settled(news) }

    private fun EnvelopeInboxViewModel.now(): InboxState = state.value

    private fun InboxState.sums(sales: Set<String>? = emptySet()): Map<InboxBlock.Kind, Long> = blocks(sales).associate { it.kind to it.total }

    private fun TestScope.watching(screen: EnvelopeInboxViewModel): Job = launch { screen.watch() }.also { runCurrent() }

    /** [TM-PKT-190] */
    @Test
    fun `la suma por cobrar es la de las promesas, y al cobrarse sale de ahi`() = runTest {
        val (first, _) = accepted(125_000_000, 30_000_000)
        val screen = shop.inboxViewModel()
        assertEquals(mapOf(WAITING to 155_000_000L), screen.now().sums())
        assertEquals("lo último, arriba", listOf(30_000_000L, 125_000_000L), screen.now().waiting.map { it.container.envelope.amount })

        settle(first, Settlement.Collected("aa", 7, 2_500_000))
        assertEquals("aún no sale en las ventas", mapOf(WAITING to 30_000_000L, PAID to 125_000_000L), screen.now().sums())
        assertEquals("cobrado aparece una vez", mapOf(WAITING to 30_000_000L), screen.now().sums(sales = setOf("aa")))
        assertEquals(listOf(first), screen.now().finished.map { it.container })
    }

    /** [TM-PKT-191] El envío entró, la respuesta se perdió y la lista de ventas ya lo trae. */
    @Test
    fun `resultado desconocido que ya esta en ventas no suma dos veces`() = runTest {
        accepted(125_000_000)
        shop.app.store.update(shop.received().single()) { it.sent(shop.phone.now, "aa") }
        val screen = shop.inboxViewModel()
        assertEquals("las ventas no lo traen", mapOf(WAITING to 125_000_000L), screen.now().sums(sales = setOf("bb")))
        assertEquals(emptyMap<InboxBlock.Kind, Long>(), screen.now().sums(sales = setOf("aa")))
    }

    /** Sin la lista de ventas no se sabe qué hay en ella. Lo pagado se ve igual, y no se da por perdido. */
    @Test
    fun `con las ventas en error, lo pagado sin señal sigue a la vista`() = runTest {
        val (first, second) = accepted(125_000_000, 30_000_000)
        settle(first, Settlement.Collected("aa", 7, 2_500_000))
        settle(second, Settlement.Paid(lost = false))
        val shown = shop.inboxViewModel().now()
        assertEquals(mapOf(PAID to 155_000_000L), shown.sums(sales = null))
        assertEquals("con la lista delante, el que no se puede buscar en ella no se cuenta", mapOf(PAID to 125_000_000L), shown.sums(sales = emptySet()))
    }

    @Test
    fun `lo que no se pudo cobrar se dice aparte, y al cabo de unas semanas se olvida`() = runTest {
        val (first) = accepted(125_000_000)
        settle(first, Settlement.Void(OnlineCheck.Reason.EXPIRED))
        assertEquals(mapOf(FAILED to 125_000_000L), shop.inboxViewModel().now().sums())
        shop.waits(22L * 24 * 60 * 60 * 1_000)
        val later = shop.inboxViewModel().now()
        assertEquals(emptyMap<InboxBlock.Kind, Long>(), later.sums())
        assertEquals(emptyList<ReceivedEnvelope>(), later.finished)
    }

    @Test
    fun `mientras se ve, se cobra lo pendiente`() = runTest {
        val (first) = accepted(125_000_000)
        shop.hasSignal = false
        val screen = shop.inboxViewModel()
        val watching = watching(screen)
        assertEquals(mapOf(WAITING to 125_000_000L), screen.now().sums())
        shop.hasSignal = true
        testScheduler.advanceTimeBy(20_001)
        val (txHash, _) = world.contract.entries.getValue(first.pocketId).paid.getValue(0)
        assertEquals(mapOf(PAID to 125_000_000L), screen.now().sums())
        assertEquals(txHash, (screen.now().finished.single().settlement as Settlement.Collected).txHash)
        watching.cancel()
    }

    @Test
    fun `si alguno se rechazo, se insiste con mas calma`() = runTest {
        accepted(125_000_000)
        world.insteadOfSettling = { world.refusal(422, "CONTRACT_ERROR") }
        shop.accounts.isUp = false
        val watching = watching(shop.inboxViewModel())
        fun posts() = world.asked.count { it == "/v1/envelopes" }
        assertEquals(1, posts())
        testScheduler.advanceTimeBy(59_000)
        assertEquals(1, posts())
        testScheduler.advanceTimeBy(1_001)
        assertEquals(2, posts())
        watching.cancel()
    }

    // ── Qué puede comprobar este teléfono ───────────────────────────────────────────────────

    /** [TM-PKT-192] Se dice antes de quedarse sin señal, que es cuando aún se puede arreglar. */
    @Test
    fun `antes de escanear se sabe hasta cuando puede comprobar este telefono`() = runTest {
        val fresh = shop.inboxViewModel()
        assertEquals(MerchantStanding.UNKNOWN to null, fresh.now().run { standing to checksUntil })
        val watching = watching(fresh)
        assertEquals("la red lo confirma", MerchantStanding.CONFIRMED, fresh.now().standing)
        assertNull("y falta saber el ledger", fresh.now().checksUntil)
        watching.cancel()

        shop.connect()
        shop.hasSignal = false
        shop.reopen()
        val offline = shop.inboxViewModel()
        assertEquals(MerchantStanding.CONFIRMED to shop.app.clock.estimatesUntil(), offline.now().run { standing to checksUntil })
        assertEquals("un día desde que tuvo señal", shop.phone.now + 24L * 60 * 60 * 1_000, offline.now().checksUntil)

        shop.phone.boots = 8
        assertNull("recién reiniciado no puede", shop.inboxViewModel().now().checksUntil)

        val unsure = MerchantPhone(world)
        unsure.receives = null
        ok(unsure.app.clock.sync())
        val asking = watching(unsure.inboxViewModel())
        assertEquals("sabe el ledger, y no si su cuenta puede cobrar", MerchantStanding.UNKNOWN to null, unsure.inboxViewModel().now().run { standing to checksUntil })
        asking.cancel()
    }

    /** [TM-PKT-221] Cobros sigue abierto debajo de lo escaneado, y al volver no puede prometer lo de antes. */
    @Test
    fun `si al escanear se sabe que la cuenta ya no puede cobrar, Cobros deja de prometerlo`() = runTest {
        val container = accepted(125_000_000).single()
        val screen = shop.inboxViewModel()
        val watching = watching(screen)
        assertEquals(MerchantStanding.CONFIRMED to shop.app.clock.estimatesUntil(), screen.now().run { standing to checksUntil })
        world.contract.merchants.clear()
        shop.scan(container.copy(envelope = container.envelope.copy(amount = 1)))
        assertEquals(MerchantStanding.UNKNOWN to null, screen.now().run { standing to checksUntil })
        testScheduler.advanceTimeBy(20_001)
        assertEquals("y lo pregunta", MerchantStanding.NOT_A_MERCHANT, screen.now().standing)
        watching.cancel()
    }

    /** [TM-PKT-193] Se registra en otra pantalla y vuelve a esta. */
    @Test
    fun `que no es comercio se vuelve a preguntar al volver a la pantalla`() = runTest {
        world.contract.merchants.clear()
        val screen = shop.inboxViewModel()
        val first = watching(screen)
        assertEquals(MerchantStanding.NOT_A_MERCHANT, screen.now().standing)
        val asked = shop.antenna.tries
        testScheduler.advanceTimeBy(20_001)
        assertEquals("mientras se mira, no se insiste", asked, shop.antenna.tries)
        first.cancel()

        world.contract.merchants += shop.address
        shop.receives = false
        val second = watching(screen)
        assertEquals("ya es comercio, y no puede recibir USDC", MerchantStanding.CANNOT_RECEIVE, screen.now().standing)
        second.cancel()

        shop.receives = true
        val third = watching(screen)
        assertEquals(MerchantStanding.CONFIRMED, screen.now().standing)
        third.cancel()
    }

    @Test
    fun `si lo guardado no se puede leer, se dice`() = runTest {
        shop.disk.unreadable = true
        assertEquals(RaizErrorCode.OFFLINE_STORE_UNREADABLE.toUiText(), shop.inboxViewModel().now().blocked)
    }
}
