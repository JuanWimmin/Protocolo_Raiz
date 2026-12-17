package com.raiz.app.ui.security

import androidx.activity.ComponentDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.onNodeWithText
import com.raiz.app.a11y.AppLanguage
import com.raiz.app.a11y.ScreenRule
import org.junit.Assert.assertEquals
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

    private var opened by mutableStateOf(true)
    private var locked by mutableStateOf(false)
    private var starts = 0
    private var unlockRequests = 0
    private var exits = 0

    private fun start() = screen.show {
        LockGate(opened, locked, onUnlock = { unlockRequests++ }, onLeave = { exits++ }) {
            remember { starts++ }
            Text(APP)
        }
    }

    private fun change(block: () -> Unit) = screen.compose.run {
        runOnUiThread(block)
        waitForIdle()
    }

    private fun assertShown(text: String) {
        screen.compose.onNodeWithText(text).assertExists()
    }

    private fun assertNotShown(text: String) = screen.compose.onNodeWithText(text).assertDoesNotExist()

    @Test
    fun `al bloquearse y desbloquearse, la app sigue donde estaba`() {
        start()
        change { locked = true }
        assertShown(LOCK)
        assertEquals("pide la huella sin tocar nada", 1, unlockRequests)

        change { locked = false }
        assertNotShown(LOCK)
        assertShown(APP)
        assertEquals(1, starts)
    }

    @Test
    fun `un arranque bloqueado no empieza la app hasta que se desbloquea`() {
        opened = false
        locked = true
        start()
        assertShown(LOCK)
        assertEquals(0, starts)

        change {
            opened = true
            locked = false
        }
        assertShown(APP)
        assertEquals(1, starts)
    }

    @Test
    fun `con la app bloqueada, Atras sale de la app y no la desbloquea`() {
        start()
        change { locked = true }
        change { (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed() }
        assertEquals(1, exits)
        assertShown(LOCK)
    }

    private companion object {
        const val APP = "el recibo que se estaba viendo"
        const val LOCK = "RAÍZ está bloqueada"
    }
}
