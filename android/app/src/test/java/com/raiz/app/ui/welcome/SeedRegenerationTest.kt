package com.raiz.app.ui.welcome

import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.raiz.app.a11y.AppLanguage
import com.raiz.app.a11y.ScreenRule
import com.raiz.app.data.stellar.SecureWalletStore
import com.raiz.app.data.stellar.WalletManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** "Regenerar", en la pantalla de las 12 palabras. */
@RunWith(RobolectricTestRunner::class)
class SeedRegenerationTest {

    @get:Rule
    val screen = ScreenRule(AppLanguage.SPANISH)

    private val viewModel by lazy { WelcomeViewModel(WalletManager(SecureWalletStore(RuntimeEnvironment.getApplication()))) }

    private fun words(): List<String> {
        screen.compose.waitUntil(timeoutMillis = 10_000) { viewModel.state.value.run { !generating && generatedWords.size == 12 } }
        return viewModel.state.value.generatedWords
    }

    @Test
    fun `regenerar da otra frase y hay que volver a confirmar que se guardo`() {
        screen.show { CreateWalletScreen(onBack = {}, onWalletReady = {}, viewModel = viewModel) }
        val first = words()
        screen.compose.onNode(isToggleable()).performClick().assertIsOn()

        screen.compose.onNodeWithContentDescription("Regenerar").performClick()
        val second = words()
        assertNotEquals(first, second)
        screen.compose.onNode(isToggleable()).assertIsOff()

        // Girar el teléfono vuelve a entrar en la pantalla: la frase apuntada no cambia.
        screen.compose.runOnUiThread { viewModel.generateNewSeed() }
        assertEquals(second, words())
    }

    @Test
    fun `tocar el texto tambien marca la casilla`() {
        screen.show { CreateWalletScreen(onBack = {}, onWalletReady = {}, viewModel = viewModel) }
        words()
        screen.compose.onNodeWithText("Ya las guardé en un lugar seguro").performClick()
        screen.compose.onNode(isToggleable()).assertIsOn()
    }
}
