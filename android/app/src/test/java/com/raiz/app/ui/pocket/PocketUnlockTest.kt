package com.raiz.app.ui.pocket

import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.raiz.app.a11y.AppLanguage
import com.raiz.app.a11y.ScreenRule
import com.raiz.app.data.chain.V2Fixtures.MERCHANT
import com.raiz.app.data.pocket.PayerWorld
import com.raiz.app.data.pocket.SentEnvelope
import com.raiz.app.ui.pay.MainDispatcherRule
import com.raiz.app.ui.security.DeviceConfirm
import com.raiz.app.ui.security.biometricConfirm
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Con el bloqueo de la app encendido, para pagar con el dinero separado hace falta la huella, el rostro o el PIN. Las pantallas van
 * enteras, como en la app: quien pide la huella son ellas.
 */
@RunWith(RobolectricTestRunner::class)
class PocketUnlockTest {

    @get:Rule(order = 0)
    val main = MainDispatcherRule()

    @get:Rule(order = 1)
    val screen = ScreenRule(AppLanguage.SPANISH)

    private val world = PayerWorld()

    /** Lo que se pidió confirmar, y lo que sigue si se confirma. */
    private val asked = mutableListOf<Pair<String, () -> Unit>>()
    private val confirm = DeviceConfirm { title, _, onSuccess -> asked += title to onSuccess }

    private val shown = mutableListOf<SentEnvelope>()

    private fun tap(button: String, below: Boolean = false) = screen.compose.run {
        onNode(hasText(button)).apply { if (below) performScrollTo() }.performClick()
        waitForIdle()
    }

    private fun identify() = screen.compose.run {
        runOnUiThread { asked.single().second() }
        waitForIdle()
    }

    private fun signed() = world.keys.signed.size

    /** El formulario, con 12,5 USDC para un comercio y a falta de firmar. */
    private fun readyToSign(unlock: Boolean) {
        runBlocking { world.ready() }
        val viewModel = world.payViewModel(MERCHANT, 125_000_000, unlock = unlock)
        screen.show { OfflinePayScreen(onShow = { shown += it }, onPocket = {}, viewModel = viewModel, confirm = confirm) }
    }

    /** [TM-PKT-271] */
    @Test
    fun `con el bloqueo encendido, un pago no se firma hasta que la persona se identifica`() {
        readyToSign(unlock = true)
        tap("Firmar y mostrar el QR")
        assertEquals(listOf("Firmar y mostrar el QR"), asked.map { it.first })
        assertEquals("sin la huella no hay firma, ni QR", 0 to 0, signed() to shown.size)
        identify()
        assertEquals(1 to 1, signed() to shown.size)
    }

    @Test
    fun `con el bloqueo apagado se firma sin pedir nada`() {
        readyToSign(unlock = false)
        tap("Firmar y mostrar el QR")
        assertEquals(1 to 1, signed() to shown.size)
        assertTrue(asked.isEmpty())
    }

    /** Es enseñar uno que ya se firmó: no se firma nada. */
    @Test
    fun `ver el QR que ya tiene ese comercio no pide la huella`() {
        val (first) = runBlocking { world.pay(world.ready(count = 2)) }
        val viewModel = world.payViewModel(MERCHANT, 125_000_000, unlock = true)
        screen.show { OfflinePayScreen(onShow = { shown += it }, onPocket = {}, viewModel = viewModel, confirm = confirm) }
        tap("Ver ese QR", below = true)
        assertEquals(listOf(first), shown)
        assertTrue(asked.isEmpty())
    }

    /** [TM-PKT-272] La ventana donde Android pide la huella es la de la app. Si no la hay, no se da por pedida. */
    @Test
    fun `si no hay donde pedir la huella, no se firma`() {
        var went = false
        biometricConfirm(activity = null, title = "", subtitle = "") { went = true }
        assertFalse(went)

        runBlocking { world.ready() }
        val viewModel = world.payViewModel(MERCHANT, 125_000_000, unlock = true)
        // Con quien la pide de verdad: la ventana de los tests no es de las que sirven.
        screen.show { OfflinePayScreen(onShow = { shown += it }, onPocket = {}, viewModel = viewModel) }
        tap("Firmar y mostrar el QR")
        assertEquals(0 to 0, signed() to shown.size)
    }

    private fun pocket(unlock: Boolean) {
        val viewModel = world.pocketViewModel(unlock = unlock)
        screen.show { PocketScreen(onPay = {}, onShow = { shown += it }, onRisks = {}, onHome = {}, viewModel = viewModel, confirm = confirm) }
    }

    /** [TM-PKT-273] */
    @Test
    fun `con el bloqueo encendido, tampoco se separa dinero sin identificarse`() {
        world.signedIn = world.passkey
        pocket(unlock = true)
        tap("Separar 26,52 USDC")
        assertEquals(listOf("Separar dinero"), asked.map { it.first })
        assertTrue(world.contract.entries.isEmpty())
        identify()
        assertEquals(1, world.contract.entries.size)
    }

    /** Si la red no contestó, repetirlo puede ser la primera vez que sale el dinero. */
    @Test
    fun `con el bloqueo encendido, repetir lo que quedo en duda tampoco sale sin identificarse`() {
        world.signedIn = world.passkey
        world.contract.lost = true
        pocket(unlock = true)
        tap("Separar 26,52 USDC")
        identify()
        assertTrue("no llegó a la red", world.contract.entries.isEmpty())

        asked.clear()
        world.contract.lost = false
        tap("Volver a intentarlo")
        assertEquals(listOf("Separar dinero"), asked.map { it.first })
        assertTrue("sin la huella", world.contract.entries.isEmpty())
        identify()
        assertEquals(1, world.contract.entries.size)
    }

    /** Un pago que se quedó a medias se firma desde Mis sobres. */
    @Test
    fun `con el bloqueo encendido, un pago a medias tampoco se firma sin identificarse`() {
        runBlocking {
            val payment = PayerWorld.ok(world.app.signer.prepare(world.ready(), MERCHANT, "Café", 125_000_000, contribute = true))
            assertNull(payment.signature)
        }
        pocket(unlock = true)
        tap("Firmar", below = true)
        assertEquals("sin la huella", 0 to 0, signed() to shown.size)
        identify()
        assertEquals(1 to 1, signed() to shown.size)
    }
}
