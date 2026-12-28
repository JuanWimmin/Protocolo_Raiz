package com.raiz.app.ui.pocket

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET
import android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED
import com.raiz.app.data.network.ConnectivityMonitor
import com.raiz.app.data.pocket.PayerWorld
import com.raiz.app.data.pocket.PayerWorld.Companion.CAP
import com.raiz.app.data.pocket.PayerWorld.Companion.ok
import com.raiz.app.data.pocket.PocketStage
import com.raiz.app.data.pocket.ReceivedEnvelope
import com.raiz.app.data.pocket.Settlement
import com.raiz.app.data.wallet.WalletSigner
import com.raiz.app.ui.pay.MainDispatcherRule
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities

/** Lo que dicen del pago sin señal las demás pantallas. */
@RunWith(RobolectricTestRunner::class)
class OfflineHomeViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    private val world = PayerWorld()
    private val context: Context = RuntimeEnvironment.getApplication()

    private fun hasSignal(reaches: Boolean) {
        val networks = context.getSystemService(ConnectivityManager::class.java)
        val capabilities = ShadowNetworkCapabilities.newInstance()
        if (reaches) listOf(NET_CAPABILITY_INTERNET, NET_CAPABILITY_VALIDATED).forEach { shadowOf(capabilities).addCapability(it) }
        shadowOf(networks).setNetworkCapabilities(networks.activeNetwork, capabilities)
    }

    private fun home(wallet: WalletSigner = world.passkey) =
        OfflineHomeViewModel(world.inbox(wallet), world.app.signer, world.app.clock, world.phone, ConnectivityMonitor(context, world.log)).state.value

    /** [TM-PKT-125] */
    @Test
    fun `sin señal y con un pago listo, el QR de un comercio se paga con un sobre`() = runTest {
        hasSignal(false)
        assertFalse("no hay con qué", home().paysOffline)
        world.ready()
        assertTrue(home().paysOffline)
        assertFalse("el bolsillo es de la otra wallet", home(world.seed).paysOffline)
        hasSignal(true)
        assertFalse("con señal se paga como siempre", home().paysOffline)
        assertTrue("y se puede ofrecer si luego falla", home().canPay)
    }

    @Test
    fun `la fila dice lo que hay`() = runTest {
        assertEquals(HomeLine.None, home().line)
        val pocket = world.ready(count = 2)
        assertEquals(HomeLine.Ready(2, CAP), home().line)
        world.pay(pocket)
        assertEquals(HomeLine.Ready(1, CAP), home().line)
        world.pay(pocket)
        assertEquals(HomeLine.Spent, home().line)

        for ((stage, line) in listOf(PocketStage.OPENING to HomeLine.Doubtful, PocketStage.OPEN to HomeLine.NoReceipts, PocketStage.REJECTED to HomeLine.Rejected)) {
            ok(world.app.store.update(pocket) { it.copy(stage = stage) })
            assertEquals(line, home().line)
        }
        ok(world.app.store.update(pocket) { it.copy(stage = PocketStage.READY) })
        world.afterTheDeadline(pocket)
        assertEquals("los dos pagos aún no constan como perdidos", HomeLine.Refund(275_400_000), home().line)
        world.app.keeper.refresh()
        assertEquals("nadie los cobró", HomeLine.Refund(530_400_000), home().line)
        ok(world.app.store.update(pocket) { it.refunded() })
        assertEquals(HomeLine.None, home().line)
    }

    /** [TM-PKT-169] «No te quedan pagos» sería falso: le quedan, y ya no valen. */
    @Test
    fun `con el plazo pasado, la fila dice eso`() = runTest {
        world.ready()
        world.passes(17_281)
        assertEquals(HomeLine.Late, home().line)
        assertFalse(home().canPay)
        world.phone.boots = 8
        assertEquals("tras reiniciar no se sabe", HomeLine.Ready(1, CAP, mayBeLate = true), home().line)
        assertTrue("y no se impide", home().canPay)
    }

    @Test
    fun `poder pagar va antes que recuperar lo de un bolsillo viejo`() = runTest {
        val old = world.ready()
        world.afterTheDeadline(old)
        assertEquals(HomeLine.Refund(265_200_000), home().line)
        world.phone.now += 1
        world.ready()
        assertEquals(HomeLine.Ready(1, CAP), home().line)
    }

    /** [TM-PKT-126] */
    @Test
    fun `antes de cerrar la sesion se cuenta el dinero que aun se mueve`() = runTest {
        assertNull(home().unfinished)
        val pocket = world.ready()
        val (_, container) = world.pay(pocket)
        val payer = Unfinished(pockets = 1, inPockets = 137_700_000, sent = 1, promised = 125_000_000)
        assertEquals("lo que volverá, y lo prometido aparte", payer, home().unfinished)

        // Un sobre que esta wallet aceptó como comercio y no ha cobrado.
        val mine = container.copy(envelope = container.envelope.copy(merchant = world.passkey.address))
        ok(world.app.store.add(ReceivedEnvelope(mine, acceptedAtMillis = world.phone.now)))
        assertEquals(payer.copy(received = 1, toCollect = 125_000_000), home().unfinished)

        // Otro que ya está pagado, aunque falte encontrar su transacción: ese dinero ya le llegó.
        val paid = ReceivedEnvelope(mine.copy(pocketId = "ab".repeat(32)), world.phone.now, settlement = Settlement.Paid(lost = false))
        ok(world.app.store.add(paid))
        assertEquals("solo falta uno", payer.copy(received = 1, toCollect = 125_000_000), home().unfinished)

        world.afterTheDeadline(pocket)
        world.app.keeper.refresh()
        ok(world.app.store.update(pocket) { it.refunded() })
        assertEquals(Unfinished(received = 1, toCollect = 125_000_000), home().unfinished)
    }

    /** [TM-PKT-170] Con lo que sobra a cero, o sin saber si se separó, también hay dinero en el aire. */
    @Test
    fun `se avisa aunque no vaya a volver nada`() = runTest {
        val pocket = world.ready()
        ok(world.app.store.update(pocket) { it.copy(stage = PocketStage.OPENING) })
        assertEquals(Unfinished(doubtful = 265_200_000), home().unfinished)
        ok(world.app.store.update(pocket) { pocket })
        world.pay(pocket, amount = CAP)
        assertEquals(Unfinished(sent = 1, promised = CAP), home().unfinished)
    }

    @Test
    fun `si lo guardado no se puede leer, Inicio no promete nada`() = runTest {
        world.ready()
        world.disk.unreadable = true
        world.reopen()
        assertFalse(home().canPay)
        assertEquals(HomeLine.None, home().line)
    }
}
