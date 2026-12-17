package com.raiz.app.ui.governance

import com.raiz.app.R
import com.raiz.app.data.chain.FakeContractInvoker
import com.raiz.app.data.chain.FakeContractInvoker.Companion.TX_HASH
import com.raiz.app.data.chain.FakeSigner
import com.raiz.app.data.chain.FakeSmartAccountCaller
import com.raiz.app.data.chain.GovernanceClient
import com.raiz.app.data.chain.PoolClient
import com.raiz.app.data.chain.ScWrite
import com.raiz.app.data.chain.TreasuryClient
import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.chain.V2Fixtures.ASSET
import com.raiz.app.data.chain.V2Fixtures.GOVERNANCE
import com.raiz.app.data.chain.V2Fixtures.MERCHANT
import com.raiz.app.data.chain.V2Fixtures.PAYER
import com.raiz.app.data.chain.V2Fixtures.POOL
import com.raiz.app.data.chain.V2Fixtures.SIGNER
import com.raiz.app.data.chain.V2Fixtures.TERRITORY
import com.raiz.app.data.chain.V2Fixtures.TREASURY
import com.raiz.app.data.chain.argXdr
import com.raiz.app.data.chain.asXdr
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.wallet.FakeSignerWallet
import com.raiz.app.data.wallet.SignerWallet
import com.raiz.app.data.wallet.WalletSigner
import com.raiz.app.ui.governance.GovernanceFixtures.CLOSED_AT
import com.raiz.app.ui.governance.GovernanceFixtures.OPEN_UNTIL
import com.raiz.app.ui.governance.GovernanceFixtures.TERRITORY_NAME
import com.raiz.app.ui.governance.GovernanceFixtures.proposalValue
import com.raiz.app.ui.governance.GovernanceFixtures.status
import com.raiz.app.ui.i18n.UiText
import com.raiz.app.ui.i18n.toUiText
import com.raiz.app.ui.pay.MainDispatcherRule
import com.soneso.stellar.sdk.scval.Scv
import com.soneso.stellar.sdk.xdr.toXdrBase64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * C5, apartado 2: las propuestas del territorio en Governance v2, con la puerta falsa de C1. El
 * territorio sale de la credencial; el quórum, del censo de cada propuesta; una credencial posterior
 * a la propuesta no vota (y el contrato nunca llega a contestar `NotEligible`); el voto lo firma la
 * cuenta `G…` o lo autoriza la passkey por su kit; una propuesta cerrada se cuenta o se ejecuta con el
 * Treasury, y la ejecución enlaza la transacción que envió la app.
 */
class ProposalsViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    private val fake = FakeContractInvoker()
    private val governance = GovernanceClient(fake, V2Fixtures.source)
    private val treasury = TreasuryClient(fake, V2Fixtures.source)
    private val pool = PoolClient(fake, V2Fixtures.source)
    private val seedWallet = WalletSigner.Account(FakeSigner(SIGNER))

    private fun viewModel(signer: WalletSigner? = seedWallet, redeemed: Map<String, String> = emptyMap()) =
        ProposalsViewModel(governance, treasury, pool, FakeSignerWallet(signer, redeemed))

    private fun ProposalsViewModel.card(id: Long): ProposalCardModel =
        state.value.cards.singleOrNull { it.id == id } ?: throw AssertionError("no hay tarjeta $id: ${state.value}")

    private fun signed() = fake.records.filterIsInstance<FakeContractInvoker.Submitted>()

    private fun nothingSent() = fake.records.none {
        it is FakeContractInvoker.Submitted || it is FakeContractInvoker.Refused || it is FakeContractInvoker.TransactionRead
    }

    private fun simulated(function: String) =
        fake.records.filterIsInstance<FakeContractInvoker.Simulated>().map { it.call }.filter { it.function == function }

    @Test
    fun `el quorum se calcula sobre el censo de cada propuesta`() {
        GovernanceFixtures.seed(
            fake,
            SIGNER,
            listOf(
                proposalValue(1L, census = 10L, votesFor = 2L), // 2 de 3: sin quórum
                proposalValue(2L, census = 10L, votesFor = 2L, votesAgainst = 1L), // 3 × 100 ≥ 30 × 10
                proposalValue(3L, census = 5L, votesFor = 1L, votesAgainst = 1L), // pide 2 (1,5 hacia arriba)
                proposalValue(4L, census = 0L, votesFor = 1L), // censo 0: nunca hay quórum
            ),
        )

        val vm = viewModel()

        with(vm.card(1L)) {
            assertEquals(10L, census)
            assertEquals(3L, quorumTarget)
            assertFalse(quorumReached)
        }
        with(vm.card(2L)) {
            assertEquals(3L, quorumTarget)
            assertTrue(quorumReached)
        }
        with(vm.card(3L)) {
            assertEquals(2L, quorumTarget)
            assertTrue(quorumReached)
        }
        with(vm.card(4L)) {
            assertEquals(0L, quorumTarget)
            assertFalse(quorumReached)
        }
        assertTrue("el censo vigente del territorio no cuenta: cada propuesta trae el suyo", simulated("get_census").isEmpty())
        assertEquals(TERRITORY, vm.state.value.territoryId)
        assertEquals(TERRITORY_NAME, vm.state.value.territoryName)
    }

    @Test
    fun `una credencial posterior a la propuesta no ofrece votar y dice por que`() {
        GovernanceFixtures.seed(
            fake,
            SIGNER,
            listOf(
                proposalValue(1L, createdAt = 1_000L),
                // Emitida en el mismo segundo que la propuesta: no es posterior y vota.
                proposalValue(2L, createdAt = 1_500L),
            ),
            issuedAt = 1_500L,
        )

        val vm = viewModel()
        val late = vm.card(1L)
        assertEquals(CardAction.NONE, late.action)
        assertEquals(RaizErrorCode.NOT_ELIGIBLE.toUiText(), late.notice?.text)
        assertEquals(CardAction.VOTE, vm.card(2L).action)

        vm.vote(1L, true)
        assertTrue("nada se envía", nothingSent())
        val asked = simulated("vote").map { it.argXdr("proposal_id") }
        assertFalse("ni se simula su voto: el contrato nunca contesta NotEligible", ScWrite.u64(1L).toXdrBase64() in asked)
    }

    @Test
    fun `una cuenta G vota con los argumentos exactos y su voto queda como emitido`() {
        GovernanceFixtures.seed(fake, SIGNER, listOf(proposalValue(7L)))
        val voteTx = "cd".repeat(32)
        fake.submitConfirms("vote", Scv.toVoid(), txHash = voteTx)
        val vm = viewModel()
        assertEquals(CardAction.VOTE, vm.card(7L).action)

        vm.vote(7L, false)

        val sent = signed().single()
        assertEquals(SIGNER, sent.signer)
        assertEquals(
            GovernanceClient.VOTE.call(GOVERNANCE, ScWrite.address(SIGNER), ScWrite.u64(7L), ScWrite.bool(false)).asXdr(),
            sent.call.asXdr(),
        )
        val card = vm.card(7L)
        assertEquals(CardAction.VOTED, card.action)
        assertEquals(CardNotice(UiText.Resource(R.string.governance_card_vote_done), NoticeTone.SUCCESS, voteTx), card.notice)
        assertNull(card.sending)
    }

    @Test
    fun `una wallet passkey vota por su kit con los argumentos exactos`() {
        val kit = FakeSmartAccountCaller(PAYER)
        GovernanceFixtures.seed(fake, PAYER, listOf(proposalValue(7L)))
        fake.transactionConfirms(Scv.toVoid())
        val vm = viewModel(signer = WalletSigner.SmartAccount(PAYER) { kit })

        // La credencial y el voto previo se leen con el C… de la wallet.
        assertEquals(ScWrite.address(PAYER).toXdrBase64(), simulated("get_credential").single().argXdr("resident"))
        assertEquals(ScWrite.address(PAYER).toXdrBase64(), simulated("vote").first().argXdr("resident"))

        vm.vote(7L, true)

        assertEquals(
            GovernanceClient.VOTE.call(GOVERNANCE, ScWrite.address(PAYER), ScWrite.u64(7L), ScWrite.bool(true)).asXdr(),
            kit.calls.single().asXdr(),
        )
        assertTrue("la puerta no firma ni envía", fake.records.none { it is FakeContractInvoker.Submitted || it is FakeContractInvoker.Refused })
        assertEquals(CardAction.VOTED, vm.card(7L).action)
        assertEquals(TX_HASH, vm.card(7L).notice?.txHash)
    }

    @Test
    fun `un voto repetido muestra AlreadyVoted con su texto`() {
        GovernanceFixtures.seed(fake, SIGNER, listOf(proposalValue(7L)))
        fake.submitFails("vote", 208L, GOVERNANCE)
        val vm = viewModel()

        vm.vote(7L, true)

        val card = vm.card(7L)
        assertEquals(CardAction.VOTED, card.action)
        assertEquals(UiText.Resource(R.string.error_already_voted), card.notice?.text)
    }

    @Test
    fun `un voto ya emitido se muestra como emitido sin enviar nada`() {
        GovernanceFixtures.seed(fake, SIGNER, listOf(proposalValue(7L)))
        fake.simulateFails("vote", 208L, GOVERNANCE)
        val vm = viewModel()

        assertEquals(CardAction.VOTED, vm.card(7L).action)
        vm.vote(7L, true)
        assertTrue(nothingSent())
    }

    @Test
    fun `una propuesta cerrada y aprobada se ejecuta con el Treasury y enlaza la transaccion enviada`() {
        GovernanceFixtures.seed(fake, SIGNER, listOf(proposalValue(4L, census = 4L, votesFor = 2L, closesAt = CLOSED_AT)))
        val executionTx = "ef".repeat(32)
        fake.submitConfirms("execute_proposal", Scv.toVoid(), txHash = executionTx)
        val vm = viewModel()
        val closed = vm.card(4L)
        assertEquals(CardAction.EXECUTE, closed.action)
        assertEquals(UiText.Resource(R.string.governance_card_closed_passed), closed.notice?.text)
        assertTrue("una propuesta cerrada no se simula votar", simulated("vote").isEmpty())

        // Ejecutada deja de estar activa: la lista que se relee ya no la trae.
        fake.simulateReturns("list_active_proposals", Scv.toVec(emptyList()))
        vm.execute(4L)

        assertEquals(TreasuryClient.EXECUTE_PROPOSAL.call(TREASURY, ScWrite.u64(4L)).asXdr(), signed().single().call.asXdr())
        val done = vm.card(4L)
        assertEquals(CardAction.NONE, done.action)
        assertEquals(CardNotice(UiText.Resource(R.string.governance_card_executed), NoticeTone.SUCCESS, executionTx), done.notice)
        assertTrue("execute_proposal cuenta antes de pagar: no se cuenta aparte", fake.calls.none { it.function == "tally" })
    }

    /** Votar dura al menos tres días y la app puede seguir abierta: lo que dejó el voto no tapa lo que toca al cerrar. */
    @Test
    fun `tras votar, la propuesta que cierra aprobada se ejecuta sin reiniciar la app`() {
        GovernanceFixtures.seed(fake, SIGNER, listOf(proposalValue(7L, census = 1L)))
        val executionTx = "ef".repeat(32)
        fake.submitConfirms("vote", Scv.toVoid())
        fake.submitConfirms("execute_proposal", Scv.toVoid(), txHash = executionTx)
        val vm = viewModel()
        vm.vote(7L, true)
        assertEquals(CardAction.VOTED, vm.card(7L).action)

        GovernanceFixtures.seed(fake, SIGNER, listOf(proposalValue(7L, census = 1L, votesFor = 1L)))
        vm.nowSeconds = { OPEN_UNTIL }
        vm.refresh()

        val closed = vm.card(7L)
        assertEquals(CardAction.EXECUTE, closed.action)
        assertEquals(CardNotice(UiText.Resource(R.string.governance_card_closed_passed), NoticeTone.NEUTRAL), closed.notice)

        vm.execute(7L)
        assertEquals(CardAction.NONE, vm.card(7L).action)
        assertEquals(CardNotice(UiText.Resource(R.string.governance_card_executed), NoticeTone.SUCCESS, executionTx), vm.card(7L).notice)
    }

    @Test
    fun `un voto sin confirmar tampoco tapa el recuento de la propuesta que cierra`() {
        GovernanceFixtures.seed(fake, SIGNER, listOf(proposalValue(7L)))
        fake.submitPending("vote")
        val vm = viewModel()
        vm.vote(7L, true)
        assertEquals(CardAction.NONE, vm.card(7L).action)
        assertEquals(UiText.Resource(R.string.governance_card_tx_pending), vm.card(7L).notice?.text)

        vm.nowSeconds = { OPEN_UNTIL }
        vm.refresh()

        assertEquals(CardAction.TALLY, vm.card(7L).action)
        assertEquals(UiText.Resource(R.string.governance_card_closed_rejected), vm.card(7L).notice?.text)
    }

    /** La lista ya no la trae: la tarjeta guarda los votos de antes de votar, y con ellos parecería que no se aprobó. */
    @Test
    fun `si otra persona ya la ejecuto, la tarjeta del voto no ofrece cerrar su recuento`() {
        GovernanceFixtures.seed(fake, SIGNER, listOf(proposalValue(7L, census = 1L)))
        fake.submitConfirms("vote", Scv.toVoid())
        val vm = viewModel()
        vm.vote(7L, true)

        GovernanceFixtures.seed(fake, SIGNER, emptyList())
        vm.nowSeconds = { OPEN_UNTIL }
        vm.refresh()

        assertEquals(CardAction.VOTED, vm.card(7L).action)
        assertEquals(UiText.Resource(R.string.governance_card_vote_done), vm.card(7L).notice?.text)
    }

    @Test
    fun `una propuesta cerrada sin aprobarse ofrece cerrar su recuento`() {
        GovernanceFixtures.seed(fake, SIGNER, listOf(proposalValue(5L, census = 10L, votesFor = 1L, closesAt = CLOSED_AT)))
        val tallyTx = "12".repeat(32)
        fake.submitConfirms("tally", status("Rejected"), txHash = tallyTx)
        val vm = viewModel()
        assertEquals(CardAction.TALLY, vm.card(5L).action)
        assertEquals(UiText.Resource(R.string.governance_card_closed_rejected), vm.card(5L).notice?.text)

        fake.simulateReturns("list_active_proposals", Scv.toVec(emptyList()))
        vm.tally(5L)

        assertEquals(GovernanceClient.TALLY.call(GOVERNANCE, ScWrite.u64(5L)).asXdr(), signed().single().call.asXdr())
        assertEquals(CardAction.NONE, vm.card(5L).action)
        assertEquals(CardNotice(UiText.Resource(R.string.governance_card_tally_rejected), NoticeTone.NEUTRAL, tallyTx), vm.card(5L).notice)
    }

    @Test
    fun `sin credencial ni canje se invita a canjear el codigo`() {
        fake.simulateFails("get_credential", 203L, GOVERNANCE)

        val vm = viewModel()

        assertEquals(false, vm.state.value.isResident)
        assertFalse(vm.state.value.loading)
        assertTrue(simulated("list_active_proposals").isEmpty())
    }

    @Test
    fun `el territorio del canje vale solo mientras la credencial no se ve`() {
        fake.simulateFails("get_credential", 203L, GOVERNANCE)
        fake.simulateReturns("get_territory", GovernanceFixtures.territoryValue())
        fake.simulateReturns("list_active_proposals", Scv.toVec(listOf(proposalValue(7L))))

        val vm = viewModel(redeemed = mapOf(SIGNER to TERRITORY))

        assertEquals(true, vm.state.value.isResident)
        assertEquals(TERRITORY, vm.state.value.territoryId)
        val card = vm.card(7L)
        assertEquals(CardAction.NONE, card.action)
        assertEquals(UiText.Resource(R.string.governance_card_credential_pending), card.notice?.text)
        assertTrue("sin credencial no se simula el voto", simulated("vote").isEmpty())
    }

    @Test
    fun `si la red y el canje no coinciden manda la red`() {
        GovernanceFixtures.seed(fake, SIGNER, listOf(proposalValue(7L)))

        val vm = viewModel(redeemed = mapOf(SIGNER to "11".repeat(32)))

        assertEquals(TERRITORY, vm.state.value.territoryId)
        assertEquals(ScWrite.bytes32(TERRITORY).toXdrBase64(), simulated("list_active_proposals").single().argXdr("territory_id"))
        assertEquals(CardAction.VOTE, vm.card(7L).action)
    }

    @Test
    fun `una wallet passkey sin su kit no envia nada`() {
        GovernanceFixtures.seed(fake, PAYER, listOf(proposalValue(7L)))
        val vm = viewModel(signer = WalletSigner.SmartAccount(PAYER) { null })

        vm.vote(7L, true)

        val card = vm.card(7L)
        assertEquals(CardNotice(RaizErrorCode.UNAUTHORIZED.toUiText(), NoticeTone.ERROR), card.notice)
        assertEquals("puede volver a intentarlo", CardAction.VOTE, card.action)
        assertTrue(nothingSent())
    }

    @Test
    fun `los errores del contrato llegan con el texto de su codigo`() {
        GovernanceFixtures.seed(
            fake,
            SIGNER,
            listOf(proposalValue(4L, census = 4L, votesFor = 2L, closesAt = CLOSED_AT), proposalValue(7L)),
        )
        val vm = viewModel()

        // Pool.withdraw_to sin saldo en el fondo: 106, que no es un "monto inválido" de la persona.
        fake.submitFails("execute_proposal", 106L, POOL)
        vm.execute(4L)
        assertEquals(CardNotice(UiText.Resource(R.string.governance_card_execute_error_no_funds), NoticeTone.ERROR), vm.card(4L).notice)
        assertEquals("cuando haya fondo se puede volver a pedir", CardAction.EXECUTE, vm.card(4L).action)

        // El contrato del activo sin saldo: lo mismo.
        fake.submitFails("execute_proposal", 10L, ASSET)
        vm.execute(4L)
        assertEquals(UiText.Resource(R.string.governance_card_execute_error_no_funds), vm.card(4L).notice?.text)

        fake.submitFails("vote", 209L, GOVERNANCE)
        vm.vote(7L, true)
        assertEquals(CardNotice(RaizErrorCode.PROPOSAL_CLOSED.toUiText(), NoticeTone.ERROR), vm.card(7L).notice)
    }

    @Test
    fun `lo que se envia lo firma la wallet activa, no la que cargo la lista`() {
        GovernanceFixtures.seed(fake, SIGNER, listOf(proposalValue(1L), proposalValue(2L)))
        fake.submitConfirms("vote", Scv.toVoid())
        var active: WalletSigner? = seedWallet
        val vm = ProposalsViewModel(
            governance,
            treasury,
            pool,
            object : SignerWallet {
                override suspend fun signer() = active
                override fun redeemedTerritory(address: String): String? = null
            },
        )

        active = WalletSigner.Account(FakeSigner(MERCHANT))
        vm.vote(1L, true)
        assertEquals(MERCHANT, signed().single().signer)

        active = null
        vm.vote(2L, true)
        assertEquals("sin wallet no se envía nada", 1, signed().size)
    }

    @Test
    fun `al volver a la pantalla se relee la lista`() {
        GovernanceFixtures.seed(fake, SIGNER, emptyList())
        val vm = viewModel()
        assertTrue(vm.state.value.cards.isEmpty())

        GovernanceFixtures.seed(fake, SIGNER, listOf(proposalValue(1L)))
        vm.onResume()
        assertEquals(CardAction.VOTE, vm.card(1L).action)
    }

    @Test
    fun `sin wallet se dice y no se lee nada`() {
        val vm = viewModel(signer = null)

        assertEquals(UiText.Resource(R.string.governance_error_no_wallet), vm.state.value.error)
        assertNull(vm.state.value.isResident)
        assertTrue(fake.records.isEmpty())
    }
}
