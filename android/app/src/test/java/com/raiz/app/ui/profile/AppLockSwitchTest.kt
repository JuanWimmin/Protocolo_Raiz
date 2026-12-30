package com.raiz.app.ui.profile

import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import com.raiz.app.a11y.AppLanguage
import com.raiz.app.a11y.ScreenRule
import com.raiz.app.ui.security.DeviceConfirm
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** El interruptor del bloqueo. Quien coja el teléfono con la app abierta no puede apagarlo, y pagar después. */
@RunWith(RobolectricTestRunner::class)
class AppLockSwitchTest {

    @get:Rule
    val screen = ScreenRule(AppLanguage.SPANISH)

    /** Lo que ha pedido la app, y lo que hace si la persona se identifica. */
    private val asked = mutableListOf<Pair<String, () -> Unit>>()
    private val confirm = DeviceConfirm { title, subtitle, onSuccess -> asked += "$title · $subtitle" to onSuccess }

    /** Cómo queda el bloqueo cada vez que cambia. */
    private val changes = mutableListOf<Boolean>()

    private val switch get() = screen.compose.onNodeWithContentDescription("Bloqueo biométrico")

    /** [TM-PKT-281] */
    @Test
    fun `apagar el bloqueo pide la huella, y sin ella sigue encendido`() {
        screen.show { SecuritySettingsCard(enabled = true, available = true, onToggle = { changes += it }, confirm = confirm) }
        switch.performClick()
        assertEquals(listOf("Apagar el bloqueo · Confirma que eres tú"), asked.map { it.first })
        assertEquals(emptyList<Boolean>(), changes)
        switch.assertIsOn()

        asked.single().second()
        assertEquals(listOf(false), changes)
    }

    @Test
    fun `si no hay donde pedirla, no se apaga`() {
        // Con quien la pide de verdad: la ventana de los tests no es de las que sirven.
        screen.show { SecuritySettingsCard(enabled = true, available = true, onToggle = { changes += it }) }
        switch.performClick()
        assertEquals(emptyList<Boolean>(), changes)
    }

    @Test
    fun `encenderlo no pide nada`() {
        screen.show { SecuritySettingsCard(enabled = false, available = true, onToggle = { changes += it }, confirm = confirm) }
        switch.performClick()
        assertEquals(0 to listOf(true), asked.size to changes)
    }
}
