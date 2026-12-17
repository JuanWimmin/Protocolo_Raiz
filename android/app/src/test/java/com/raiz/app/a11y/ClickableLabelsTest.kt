package com.raiz.app.a11y

import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.raiz.app.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.ParameterizedRobolectricTestRunner.Parameters

/** Que la regla de [ClickableLabels] sabe fallar, y que su mensaje lleva al nodo. Con contenido de prueba, no de la app. */
@RunWith(ParameterizedRobolectricTestRunner::class)
class ClickableLabelsTest(private val language: AppLanguage) {

    @get:Rule
    val screen = ScreenRule(language)

    private fun problem(controls: Int = 1, content: @Composable () -> Unit): String? =
        screen.findProblem("prueba", "de ejemplo", controls, content)

    @Test
    fun `un boton sin etiqueta falla con pantalla, estado, idioma y testTag`() {
        val message = problem {
            IconButton(onClick = {}, modifier = Modifier.testTag("sample_refresh")) {
                Icon(Icons.Outlined.Refresh, contentDescription = null)
            }
        }.orEmpty()
        listOf("pantalla \"prueba\"", "estado \"de ejemplo\"", "idioma $language", "testTag \"sample_refresh\"").forEach { part ->
            assertTrue("falta $part en:\n$message", part in message)
        }
    }

    @Test
    fun `sin testTag el fallo da la posicion en el arbol y el texto de antes`() {
        val message = problem {
            Column {
                Text("Uno")
                Button(onClick = {}) { Text("Dos") }
                Switch(checked = true, onCheckedChange = {})
            }
        }.orEmpty()
        assertTrue(message, "1 de 2 nodos" in message)
        assertTrue(message, "sin testTag, posición 0.2 del árbol, Switch, después de \"Dos\"" in message)
    }

    @Test
    fun `fallan sin etiqueta el interruptor, la casilla, el deslizador, el campo y el boton que solo enseña progreso`() {
        val message = problem {
            Column {
                Switch(checked = true, onCheckedChange = {})
                Checkbox(checked = false, onCheckedChange = {})
                Slider(value = 0f, onValueChange = {})
                // Lo escrito en el campo no dice qué campo es.
                OutlinedTextField(value = "Calle 1", onValueChange = {}, placeholder = { Text("Ejemplo") })
                Button(onClick = {}, enabled = false) { CircularProgressIndicator() }
            }
        }.orEmpty()
        assertTrue(message, "5 de 5 nodos" in message)
        listOf("Switch", "Checkbox", "deslizador", "campo de texto", "Button deshabilitado").forEach { kind ->
            assertTrue("falta $kind en:\n$message", kind in message)
        }
    }

    @Test
    fun `pasan un texto, una descripcion y la etiqueta de un campo`() {
        var title = ""
        val message = problem(controls = 4) {
            title = stringResource(R.string.common_back)
            Column {
                Button(onClick = {}) { Text(title) }
                IconButton(onClick = {}) { Icon(Icons.Outlined.Refresh, contentDescription = title) }
                Switch(checked = true, onCheckedChange = {}, modifier = Modifier.semantics { contentDescription = title })
                OutlinedTextField(value = "Calle 1", onValueChange = {}, label = { Text(title) })
            }
        }
        assertNull(message)
        // Los textos salen de los recursos del idioma pedido.
        assertEquals(if (language == AppLanguage.SPANISH) "Atrás" else "Back", title)
    }

    @Test
    fun `un estado con menos que pulsar de lo esperado falla`() {
        val message = problem(controls = 2) { Button(onClick = {}) { Text("Uno") } }.orEmpty()
        assertTrue(message, "se esperaban al menos 2 nodos que se pueden pulsar y hay 1" in message)
    }

    companion object {
        @JvmStatic
        @Parameters(name = "{0}")
        fun parameters(): List<Any> = AppLanguage.entries
    }
}
