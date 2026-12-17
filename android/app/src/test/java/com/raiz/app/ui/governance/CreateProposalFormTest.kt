package com.raiz.app.ui.governance

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import com.raiz.app.a11y.AppLanguage
import com.raiz.app.a11y.ScreenRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** El formulario de una propuesta: lo que se entendió del monto y los días que se pueden elegir. */
@RunWith(RobolectricTestRunner::class)
class CreateProposalFormTest {

    @get:Rule
    val screen = ScreenRule(AppLanguage.SPANISH)

    private var state by mutableStateOf(CreateProposalUiState())

    private fun start() = screen.show {
        CreateProposalContent(
            state = state,
            onBack = {},
            onDescription = {},
            onAmount = {},
            onRecipient = {},
            onDuration = { state = state.copy(durationDays = it) },
            onSubmit = {},
            onDone = {},
            onOpenTx = {},
        )
    }

    @Test
    fun `se dice en USDC cuanto se va a pedir`() {
        // Con el punto de miles del español se lee un 1, no mil: hay que verlo antes de publicar.
        state = CreateProposalUiState(amountUsdc = "1.000")
        start()
        screen.compose.onNodeWithText("La propuesta pedirá 1 USDC").assertExists()
    }

    @Test
    fun `se puede elegir cada numero de dias, de 3 a 14`() {
        start()
        val slider = screen.compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress)).performScrollTo()
        for (days in 3..14) {
            slider.performSemanticsAction(SemanticsActions.SetProgress) { setProgress -> setProgress(days.toFloat()) }
            screen.compose.waitForIdle()
            assertEquals(days, state.durationDays)
        }
    }
}
