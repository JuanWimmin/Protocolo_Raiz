package com.raiz.app.a11y

import com.raiz.app.R
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.UserRole
import com.raiz.app.ui.components.RaizDestination
import com.raiz.app.ui.governance.CardAction
import com.raiz.app.ui.governance.CardNotice
import com.raiz.app.ui.governance.NoticeTone
import com.raiz.app.ui.governance.ProposalCardModel
import com.raiz.app.ui.governance.ProposalsContent
import com.raiz.app.ui.governance.ProposalsUiState
import com.raiz.app.ui.i18n.UiText
import com.raiz.app.ui.i18n.toUiText
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.ParameterizedRobolectricTestRunner.Parameters

/** Las propuestas del territorio y su voto (C5), con la barra de navegación de la app. */
@RunWith(ParameterizedRobolectricTestRunner::class)
class ProposalsA11yTest(private val sample: Sample<ProposalsUiState>, language: AppLanguage) {

    @get:Rule
    val screen = ScreenRule(language)

    @Test
    fun `lo que se puede pulsar tiene texto o descripcion`() = screen.assertLabeled("propuestas", sample) { state ->
        ProposalsContent(
            state = state,
            role = UserRole.RESIDENT,
            selectedNav = RaizDestination.Proposals,
            onNavigate = {},
            onRefresh = {},
            onCreateProposal = {},
            onRedeemInvite = {},
            onVote = { _, _ -> },
            onExecute = {},
            onTally = {},
            onOpenTx = {},
        )
    }

    companion object {
        private val resident = ProposalsUiState(loading = false, isResident = true, territoryName = "Territorio de prueba")

        private fun card(action: CardAction, sending: UiText? = null, notice: CardNotice? = null) = ProposalCardModel(
            id = action.ordinal.toLong(),
            description = "Propuesta de prueba",
            amountStroops = 50_000_000L,
            votesFor = 2L,
            votesAgainst = 1L,
            census = 10L,
            quorumTarget = 3L,
            quorumReached = true,
            action = action,
            sending = sending,
            notice = notice,
        )

        private val sending = UiText.Resource(R.string.governance_card_vote_sending)
        private val notice = CardNotice(RaizErrorCode.NETWORK_ERROR.toUiText(), NoticeTone.ERROR, txHash = "ab".repeat(32))

        // En todos, las cuatro pestañas de la barra; con credencial, además, actualizar y proponer.
        private val STATES = listOf(
            Sample("comprobando la credencial", controls = 5, ProposalsUiState()),
            Sample("credencial sin comprobar", controls = 5, ProposalsUiState(loading = false, error = RaizErrorCode.NETWORK_ERROR.toUiText())),
            Sample("sin credencial", controls = 5, ProposalsUiState(loading = false, isResident = false)),
            Sample("sin propuestas", controls = 6, resident),
            Sample("una tarjeta por cada acción", controls = 12, resident.copy(cards = CardAction.entries.map { card(it) })),
            Sample("votando", controls = 6, resident.copy(cards = listOf(card(CardAction.VOTE, sending = sending)))),
            Sample("aviso con su transacción", controls = 9, resident.copy(cards = listOf(card(CardAction.VOTE, notice = notice)))),
        )

        @JvmStatic
        @Parameters(name = "{0} · {1}")
        fun parameters(): List<Array<Any>> = STATES.inBothLanguages()
    }
}
