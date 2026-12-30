package com.raiz.app.ui.pocket

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertTouchHeightIsEqualTo
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.raiz.app.a11y.AppLanguage
import com.raiz.app.a11y.ScreenRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Las piezas de las pantallas del pago sin señal, a los tamaños de letra que se pueden elegir en Android. */
@RunWith(RobolectricTestRunner::class)
class PocketPartsTest {

    @get:Rule
    val screen = ScreenRule(AppLanguage.SPANISH)

    private var scale by mutableFloatStateOf(1f)

    /** Una fila en una tarjeta de un teléfono de 360 dp, con la letra a [scale]. */
    private fun show(scale: Float, onExplain: (() -> Unit)? = null) {
        this.scale = scale
        screen.show {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, this.scale)) {
                Box(modifier = Modifier.width(320.dp)) { PocketCard { DetailRow(LABEL, VALUE, onExplain = onExplain) } }
            }
        }
    }

    private fun bounds(text: String) = screen.compose.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    @Test
    fun `el dato va al lado de su rotulo`() {
        show(scale = 1f)
        assertTrue("${bounds(LABEL)} ${bounds(VALUE)}", bounds(VALUE).left >= bounds(LABEL).right)
    }

    /** [TM-PKT-209] A su lado, un plazo dejaba al rótulo unos 50 dp, y salía partido por letras. */
    @Test
    fun `con la letra grande va debajo, y se lee entero`() {
        show(scale = 2f)
        assertTrue("${bounds(LABEL)} ${bounds(VALUE)}", bounds(VALUE).top >= bounds(LABEL).bottom)
        val read = screen.compose.onNodeWithText(LABEL).fetchSemanticsNode().config[SemanticsProperties.Text].map { it.text }
        assertEquals("un lector de pantalla los sigue diciendo juntos", listOf(LABEL, VALUE), read)
    }

    /** Quien no ve el icono también tiene que saber que se puede tocar, y para qué. */
    @Test
    fun `el dato que se explica es un boton, tambien con la letra grande`() {
        var explained = 0
        show(scale = 1f, onExplain = { explained++ })
        for (letters in listOf(1f, 2f)) {
            scale = letters
            val row = screen.compose.onNodeWithText(LABEL).performClick()
            val config = row.fetchSemanticsNode().config
            assertEquals(Role.Button, config[SemanticsProperties.Role])
            assertEquals("ver qué quiere decir", config[SemanticsActions.OnClick].label)
            assertEquals("se dicen juntos", listOf(LABEL, VALUE), config[SemanticsProperties.Text].map { it.text })
        }
        assertEquals(2, explained)
    }

    /** El dedo necesita 48 dp, y un renglón mide menos. */
    @Test
    fun `se puede tocar alrededor del dato, sin que la fila crezca`() {
        show(scale = 1f, onExplain = {})
        val row = screen.compose.onNodeWithText(LABEL).assertTouchHeightIsEqualTo(48.dp)
        assertEquals("lo que mide su texto", bounds(LABEL).height, row.fetchSemanticsNode().boundsInRoot.height)
    }

    private companion object {
        const val LABEL = "Puedes cobrarla hasta"
        const val VALUE = "18 ene, 9:30 aprox."
    }
}
