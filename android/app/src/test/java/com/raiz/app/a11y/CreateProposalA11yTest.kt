package com.raiz.app.a11y

import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.ui.governance.CreateProposalContent
import com.raiz.app.ui.governance.CreateProposalUiState
import com.raiz.app.ui.i18n.toUiText
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.ParameterizedRobolectricTestRunner.Parameters

/** Una propuesta nueva (C5). */
@RunWith(ParameterizedRobolectricTestRunner::class)
class CreateProposalA11yTest(private val sample: Sample<CreateProposalUiState>, language: AppLanguage) {

    @get:Rule
    val screen = ScreenRule(language)

    @Test
    fun `lo que se puede pulsar tiene texto o descripcion`() = screen.assertLabeled("propuesta nueva", sample) { state ->
        CreateProposalContent(
            state = state,
            onBack = {},
            onDescription = {},
            onAmount = {},
            onRecipient = {},
            onDuration = {},
            onSubmit = {},
            onDone = {},
            onOpenTx = {},
        )
    }

    companion object {
        private val TX_HASH = "ab".repeat(32)
        private val filled = CreateProposalUiState(description = "Propuesta de prueba", amountUsdc = "5", recipient = V2Fixtures.SIGNER)

        private val STATES = listOf(
            Sample("vacía", controls = 6, CreateProposalUiState()),
            Sample("completa", controls = 6, filled),
            Sample("con datos que no valen", controls = 6, filled.copy(amountUsdc = "0", recipient = "G")),
            Sample("con error", controls = 6, filled.copy(error = RaizErrorCode.NETWORK_ERROR.toUiText())),
            Sample("publicándose", controls = 6, filled.copy(submitting = true)),
            Sample("publicada", controls = 2, CreateProposalUiState(success = true, successProposalId = 7L, txHash = TX_HASH)),
            Sample("pendiente de confirmar", controls = 2, CreateProposalUiState(pending = true, txHash = TX_HASH)),
        )

        @JvmStatic
        @Parameters(name = "{0} · {1}")
        fun parameters(): List<Array<Any>> = STATES.inBothLanguages()
    }
}
