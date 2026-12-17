package com.raiz.app.ui.welcome

import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performClick
import com.raiz.app.a11y.AppLanguage
import com.raiz.app.a11y.ScreenRule
import com.raiz.app.data.stellar.SecureWalletStore
import com.raiz.app.data.stellar.WalletManager
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** El teclado con el que se escribe la frase de respaldo. */
@RunWith(RobolectricTestRunner::class)
class ImportKeyboardTest {

    @get:Rule
    val screen = ScreenRule(AppLanguage.SPANISH)

    @Test
    fun `el teclado trata la frase como una contrasena, ni la corrige ni la aprende`() {
        val viewModel = WelcomeViewModel(WalletManager(SecureWalletStore(RuntimeEnvironment.getApplication())))
        screen.show { ImportWalletScreen(onBack = {}, onWalletReady = {}, viewModel = viewModel) }
        screen.compose.onNode(hasSetTextAction()).performClick()
        screen.compose.waitForIdle()

        val asked = EditorInfo()
        screen.compose.runOnUiThread {
            screen.compose.activity.window.decorView.views().first { it.onCreateInputConnection(asked) != null }
        }
        assertEquals(InputType.TYPE_CLASS_TEXT, asked.inputType and InputType.TYPE_MASK_CLASS)
        assertEquals(InputType.TYPE_TEXT_VARIATION_PASSWORD, asked.inputType and InputType.TYPE_MASK_VARIATION)
        assertEquals(0, asked.inputType and InputType.TYPE_TEXT_FLAG_AUTO_CORRECT)
    }

    private fun View.views(): Sequence<View> = sequence {
        yield(this@views)
        if (this@views is ViewGroup) for (i in 0 until childCount) yieldAll(getChildAt(i).views())
    }
}
