package com.raiz.app.ui.dashboard

import com.raiz.app.R
import com.raiz.app.data.chain.V2Fixtures.SIGNER
import com.raiz.app.data.chain.V2Fixtures.TERRITORY
import com.raiz.app.data.model.v2.Execution
import com.raiz.app.data.model.v2.Proposal
import com.raiz.app.data.model.v2.ProposalStatus
import com.raiz.app.data.model.v2.Territory
import com.raiz.app.ui.i18n.UiText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * C6, apartado 2: lo que ofrece la tarjeta de cada propuesta y en qué lista del panel va, sin red. La
 * pantalla no decide nada: pinta estas tarjetas.
 */
class DashboardStateTest {

    private val failed = ProposalActionState.Failed(UiText.Resource(R.string.dashboard_proposal_execute_error_no_funds))

    private fun sent(settled: Boolean) =
        ProposalActionState.Sent(UiText.Resource(R.string.dashboard_proposal_executed_tx), "ab".repeat(32), settled)

    private fun proposal(
        id: Long,
        status: ProposalStatus = ProposalStatus.ACTIVE,
        closesAt: Long = NOW - 1,
        votesFor: Long = 3L,
        votesAgainst: Long = 0L,
        territoryId: String = TERRITORY,
    ) = Proposal(
        id = id,
        territoryId = territoryId,
        proposer = SIGNER,
        description = "Propuesta $id",
        amount = 5_000_000L,
        recipient = SIGNER,
        census = 10L,
        votesFor = votesFor,
        votesAgainst = votesAgainst,
        createdAt = 1L,
        closesAt = closesAt,
        status = status,
    )

    private fun card(proposal: Proposal, action: ProposalActionState? = null) = proposalCard(proposal, action, NOW)

    private fun ids(cards: List<ProposalCard>) = cards.map { it.proposal.id }

    @Test
    fun `cada propuesta esta en su punto y ofrece solo lo que el contrato aceptaria`() {
        val open = card(proposal(1L, closesAt = NOW + 60))
        assertEquals(ProposalPhase.OPEN, open.phase)
        assertEquals(60L, open.secondsToClose)
        assertFalse(open.canExecute)
        assertFalse(open.canCloseVoting)

        // Cierra en el mismo segundo: el contrato ya la da por cerrada (now >= closes_at).
        assertEquals(ProposalPhase.CLOSED_PASSING, card(proposal(2L, closesAt = NOW)).phase)

        val passing = card(proposal(3L))
        assertEquals(ProposalPhase.CLOSED_PASSING, passing.phase)
        assertEquals(0L, passing.secondsToClose)
        assertTrue("el Treasury cuenta dentro de execute_proposal", passing.canExecute)
        assertFalse(passing.canCloseVoting)

        val passed = card(proposal(4L, ProposalStatus.PASSED))
        assertEquals(ProposalPhase.PASSED, passed.phase)
        assertTrue(passed.canExecute)
        assertFalse("ya está contada", passed.canCloseVoting)

        for ((status, phase) in mapOf(ProposalStatus.REJECTED to ProposalPhase.REJECTED, ProposalStatus.EXECUTED to ProposalPhase.EXECUTED)) {
            val settled = card(proposal(5L, status))
            assertEquals(phase, settled.phase)
            assertFalse(settled.canExecute)
            assertFalse(settled.canCloseVoting)
        }
    }

    @Test
    fun `una cerrada sin votos suficientes ofrece cerrar la votacion y no ejecutarla`() {
        val short = listOf(
            "sin quórum (2 de 10)" to proposal(1L, votesFor = 2L),
            "empate" to proposal(2L, votesFor = 2L, votesAgainst = 2L),
            "más en contra" to proposal(3L, votesFor = 1L, votesAgainst = 4L),
        )
        for ((label, proposal) in short) {
            val card = card(proposal)
            assertEquals(label, ProposalPhase.CLOSED_SHORT, card.phase)
            assertFalse(label, card.canExecute)
            assertTrue(label, card.canCloseVoting)
        }
    }

    @Test
    fun `si ejecutar fallo se puede repetir o dejar contada`() {
        val card = card(proposal(1L), failed)
        assertTrue(card.canExecute)
        assertTrue(card.canCloseVoting)
        // Una ya contada no tiene nada que cerrar.
        assertFalse(card(proposal(2L, ProposalStatus.PASSED), failed).canCloseVoting)
    }

    @Test
    fun `una transaccion sin resultado conocido no se puede repetir`() {
        for (proposal in listOf(proposal(1L), proposal(2L, ProposalStatus.PASSED), proposal(3L, votesFor = 0L))) {
            val card = card(proposal, sent(settled = false))
            assertFalse(card.canExecute)
            assertFalse(card.canCloseVoting)
        }
        assertTrue("contada aquí y aprobada: se puede ejecutar", card(proposal(4L, ProposalStatus.PASSED), sent(settled = true)).canExecute)
    }

    @Test
    fun `lo que hizo esta sesion manda sobre una lista atrasada`() {
        val state = DashboardUiState(
            selectedTerritoryId = TERRITORY,
            nowSec = NOW,
            // Un nodo atrasado las sigue listando como activas.
            proposals = listOf(proposal(1L), proposal(2L), proposal(3L, votesFor = 0L), proposal(4L)),
            settled = listOf(
                SettledProposal(proposal(2L, ProposalStatus.EXECUTED), approvedSection = false),
                SettledProposal(proposal(3L, ProposalStatus.REJECTED, votesFor = 0L), approvedSection = false),
                SettledProposal(proposal(4L, ProposalStatus.PASSED), approvedSection = true),
                SettledProposal(proposal(9L, ProposalStatus.EXECUTED), approvedSection = false),
            ),
        )
        assertEquals(listOf(1L, 2L, 3L, 9L), ids(state.openCards))
        assertEquals(
            listOf(ProposalPhase.CLOSED_PASSING, ProposalPhase.EXECUTED, ProposalPhase.REJECTED, ProposalPhase.EXECUTED),
            state.openCards.map { it.phase },
        )
        assertEquals(listOf(4L), ids(state.approvedCards))
        assertTrue(state.approvedCards.single().canExecute)
    }

    @Test
    fun `ninguna propuesta sale dos veces`() {
        val state = DashboardUiState(
            selectedTerritoryId = TERRITORY,
            nowSec = NOW,
            proposals = listOf(proposal(1L), proposal(2L)),
            approved = listOf(proposal(5L, ProposalStatus.PASSED), proposal(2L, ProposalStatus.PASSED), proposal(3L, ProposalStatus.PASSED)),
            settled = listOf(SettledProposal(proposal(5L, ProposalStatus.EXECUTED), approvedSection = true)),
        )
        assertEquals(listOf(1L, 2L), ids(state.openCards))
        assertEquals("la 2 ya está arriba; la 5, una vez y como ejecutada", listOf(3L, 5L), ids(state.approvedCards))
        assertEquals(ProposalPhase.EXECUTED, state.approvedCards.last().phase)
    }

    @Test
    fun `lo que se hizo en un territorio no sale en otro`() {
        val state = DashboardUiState(
            selectedTerritoryId = OTHER_TERRITORY,
            nowSec = NOW,
            settled = listOf(
                SettledProposal(proposal(1L, ProposalStatus.EXECUTED), approvedSection = false),
                SettledProposal(proposal(2L, ProposalStatus.PASSED), approvedSection = true),
            ),
        )
        assertTrue(state.openCards.isEmpty())
        assertTrue(state.approvedCards.isEmpty())
    }

    @Test
    fun `el uso del fondo sale de las ejecuciones y de lo recaudado`() {
        fun executions(vararg amounts: Long) = amounts.mapIndexed { index, amount ->
            DashboardExecution(Execution(index.toLong(), TERRITORY, amount, SIGNER, NOW, "00".repeat(32)), ExecutionLink.Historical)
        }
        fun state(collected: Long, vararg amounts: Long) =
            DashboardUiState(territory = Territory(id = TERRITORY, name = "La Candelaria", poolBalance = 0L, totalCollected = collected, paymentCount = 1L), executions = executions(*amounts))

        with(state(20_000_000L, 2_000_000L, 3_000_000L)) {
            assertEquals(5_000_000L, totalExecuted)
            assertEquals(25, usedPct)
        }
        assertEquals("sin recaudo no se divide entre cero", 0, state(0L).usedPct)
        assertEquals("nunca más del 100 %", 100, state(1_000_000L, 9_000_000L).usedPct)
    }
}
