package com.raiz.app.a11y

import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.ui.i18n.toUiText
import com.raiz.app.ui.invite.CredentialOnChain
import com.raiz.app.ui.invite.RedeemInviteContent
import com.raiz.app.ui.invite.RedeemInviteUiState
import com.raiz.app.ui.invite.RedeemPhase
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.ParameterizedRobolectricTestRunner.Parameters

/** El canje del código de invitación (C3). */
@RunWith(ParameterizedRobolectricTestRunner::class)
class RedeemInviteA11yTest(private val sample: Sample<RedeemInviteUiState>, language: AppLanguage) {

    @get:Rule
    val screen = ScreenRule(language)

    @Test
    fun `lo que se puede pulsar tiene texto o descripcion`() = screen.assertLabeled("canje", sample) { state ->
        RedeemInviteContent(state = state, onTyped = {}, onRedeem = {}, onBack = {}, onDone = {})
    }

    companion object {
        /** Con algo escrito: la etiqueta del campo tiene que seguir ahí. No es un código de verdad. */
        private val typed = RedeemInviteUiState(typed = "AAAAA-BBBBB", grouped = "AAAAA-BBBBB")

        private val STATES = listOf(
            Sample("vacío", controls = 3, RedeemInviteUiState()),
            Sample("código escrito", controls = 3, typed),
            Sample("error que se puede repetir", controls = 3, typed.copy(error = RaizErrorCode.NETWORK_ERROR.toUiText(), retryable = true)),
            Sample("relayer sin configurar", controls = 3, RedeemInviteUiState(relayerConfigured = false)),
            Sample("canjeando", controls = 3, typed.copy(phase = RedeemPhase.Redeeming)),
            Sample(
                "canjeado",
                controls = 2,
                RedeemInviteUiState(phase = RedeemPhase.Redeemed(V2Fixtures.TERRITORY, CredentialOnChain.CONFIRMED)),
            ),
        )

        @JvmStatic
        @Parameters(name = "{0} · {1}")
        fun parameters(): List<Array<Any>> = STATES.inBothLanguages()
    }
}
