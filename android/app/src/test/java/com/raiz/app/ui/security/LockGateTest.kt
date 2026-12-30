package com.raiz.app.ui.security

import androidx.activity.ComponentDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.remember
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import com.raiz.app.a11y.AppLanguage
import com.raiz.app.a11y.ScreenRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowDialog

/** Bloquear tapa la app sin quitarla. */
@RunWith(RobolectricTestRunner::class)
class LockGateTest {

    @get:Rule
    val screen = ScreenRule(AppLanguage.SPANISH)

    private val lock = LockState()
    private var starts = 0
    private var unlockRequests = 0
    private var exits = 0

    private fun start(locks: Boolean = false) {
        lock.start(locks)
        screen.show {
            LockGate(lock, onUnlock = { unlockRequests++ }, onLeave = { exits++ }) {
                remember { starts++ }
                Text(APP)
            }
        }
    }

    private fun change(block: () -> Unit) = screen.compose.run {
        runOnUiThread(block)
        waitForIdle()
    }

    private fun leave() = change { lock.leave(locks = true, turning = false) }

    /** Android dice que la pantalla de bloqueo ya se puede tocar, o que ya no. */
    private fun focus(on: Boolean = true) = change { ShadowDialog.getLatestDialog().window!!.decorView.dispatchWindowFocusChanged(on) }

    private fun assertShown(text: String) {
        screen.compose.onNodeWithText(text).assertExists()
    }

    private fun assertNotShown(text: String) = screen.compose.onNodeWithText(text).assertDoesNotExist()

    @Test
    fun `al bloquearse y desbloquearse, la app sigue donde estaba`() {
        start()
        leave()
        assertShown(LOCK)
        focus()
        assertEquals("pide la huella sin tocar nada", 1, unlockRequests)

        change { lock.unlock() }
        assertNotShown(LOCK)
        assertShown(APP)
        assertEquals(1, starts)
    }

    /** Hasta Android 10, el PIN de un pago se pone en otra pantalla, y al volver la app está bloqueada hasta que llega la respuesta. */
    @Test
    fun `si ya se ha pedido la huella, no la pide otra vez, pero el boton si`() {
        start()
        change {
            lock.ask {}
            lock.leave(locks = true, turning = false, atPin = true)
        }
        assertShown(LOCK)
        focus()
        assertEquals("la respuesta de la otra vale también para abrirla", 0, unlockRequests)

        screen.compose.onNodeWithText("Desbloquear", substring = true).performClick()
        assertEquals(1, unlockRequests)
    }

    /**
     * [TM-PKT-286] Compose compone también con la app detrás. Pedida ahí, Android no enseña nada, y al volver ya no se pedía. Y nada más volver,
     * Android puede no contar aún con que la app esté delante, y descartarla.
     */
    @Test
    fun `al salir se bloquea, y la huella se pide sola cada vez que se vuelve`() {
        start()
        val activity = screen.compose.activityRule.scenario
        fun away() {
            activity.moveToState(Lifecycle.State.CREATED)
            leave()
            focus()
        }
        fun back() {
            focus(false)
            activity.moveToState(Lifecycle.State.RESUMED)
            screen.compose.waitForIdle()
        }
        away()
        assertEquals("con la app detrás no se pide", 0, unlockRequests)
        back()
        assertEquals("nada más volver, tampoco", 0, unlockRequests)
        focus()
        assertEquals("cuando ya se puede tocar, sin tocar nada", 1, unlockRequests)

        away()
        back()
        focus()
        assertEquals("se fue sin desbloquearla: al volver, otra vez", 2, unlockRequests)

        change { lock.ask {} }
        away()
        back()
        focus()
        assertEquals("con la respuesta pendiente, no", 2, unlockRequests)
        change { lock.refuse() }
        assertEquals("era que se había ido: con la app ya delante, sí", 3, unlockRequests)
    }

    @Test
    fun `un arranque bloqueado no empieza la app hasta que se desbloquea`() {
        start(locks = true)
        assertShown(LOCK)
        assertEquals(0, starts)

        change { lock.unlock() }
        assertShown(APP)
        assertEquals(1, starts)
    }

    @Test
    fun `la hora y los botones del sistema se ven sobre la pantalla de bloqueo`() {
        start()
        leave()
        val window = ShadowDialog.getLatestDialog().window!!
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        assertTrue("la hora, en oscuro", bars.isAppearanceLightStatusBars)
        assertTrue("los botones, en oscuro", bars.isAppearanceLightNavigationBars)
    }

    @Test
    fun `con la app bloqueada, Atras sale de la app y no la desbloquea`() {
        start()
        leave()
        change { (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed() }
        assertEquals(1, exits)
        assertShown(LOCK)
    }

    private companion object {
        const val APP = "el recibo que se estaba viendo"
        const val LOCK = "RAÍZ está bloqueada"
    }
}
