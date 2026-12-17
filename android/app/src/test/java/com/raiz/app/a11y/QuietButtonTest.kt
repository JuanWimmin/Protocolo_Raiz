package com.raiz.app.a11y

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.raiz.app.ui.welcome.CrearCuentaScreen
import com.raiz.app.ui.welcome.WelcomeScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/** Lo que se toca sin efecto visual también es un botón para un lector de pantalla (`quietButton`). */
@RunWith(RobolectricTestRunner::class)
class QuietButtonTest {

    @get:Rule
    val screen = ScreenRule(AppLanguage.SPANISH)

    private val tapped = mutableListOf<String>()

    private fun assertButton(text: String) {
        screen.compose.onNodeWithText(text, substring = true)
            .assertHasClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .performClick()
    }

    @Test
    fun `las dos formas de crear la cuenta son botones`() {
        screen.show { CrearCuentaScreen(true, onBack = {}, onPasskey = { tapped += "passkey" }, onSeedPhrase = { tapped += "semilla" }) }

        assertButton("Con passkey")
        assertButton("Con frase semilla")

        assertEquals(listOf("passkey", "semilla"), tapped)
    }

    @Test
    fun `la transparencia de la bienvenida es un boton`() {
        screen.show { WelcomeScreen(onSignIn = {}, onCreateAccount = {}, onSeeDashboard = { tapped += "transparencia" }) }

        assertButton("Ver transparencia del territorio")

        assertEquals(listOf("transparencia"), tapped)
    }

    @Test
    fun `ninguna pantalla recibe toques sin decirselo a un lector de pantalla`() {
        val sources = File("src/main/java/com/raiz/app/ui").walkTopDown().filter { it.extension == "kt" }.toList()
        assertTrue("no encuentro las pantallas", sources.size > 30)

        assertEquals(emptyList<String>(), sources.filter { "detectTapGestures" in it.readText() }.map { it.name })
    }
}
