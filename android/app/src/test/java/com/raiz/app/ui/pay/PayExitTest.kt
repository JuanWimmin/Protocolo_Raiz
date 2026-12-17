package com.raiz.app.ui.pay

import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.raiz.app.a11y.AppLanguage
import com.raiz.app.a11y.ScreenRule
import com.raiz.app.data.model.RaizErrorCode
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A dónde lleva el botón de cada final del pago. */
@RunWith(RobolectricTestRunner::class)
class PayExitTest {

    @get:Rule
    val screen = ScreenRule(AppLanguage.SPANISH)

    private var left = ""

    private fun tap(state: PayUiState, button: String): String {
        screen.show {
            PayContent(
                state = state,
                onAmountChange = {},
                onToggleContribution = {},
                onRetryQuote = {},
                onConfirm = {},
                onDone = { left = "atrás" },
                onHome = { left = "inicio" },
            )
        }
        screen.compose.onNodeWithText(button).performClick()
        return left
    }

    @Test
    fun `tras pagar, Volver al inicio lleva a Inicio`() {
        assertEquals("inicio", tap(PayUiState.PaidWithoutReceipt("ab".repeat(32)), "Volver al inicio"))
    }

    @Test
    fun `tras un error, Volver lleva a donde se estaba`() {
        assertEquals("atrás", tap(PayUiState.Error(RaizErrorCode.INSUFFICIENT_BALANCE), "Volver"))
    }
}
