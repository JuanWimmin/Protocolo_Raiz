package com.raiz.app.ui.governance

import com.raiz.app.data.chain.FakeContractInvoker
import com.raiz.app.data.chain.FakeContractInvoker.Companion.TX_HASH
import com.raiz.app.data.chain.FakeSigner
import com.raiz.app.data.chain.FakeSmartAccountCaller
import com.raiz.app.data.chain.GovernanceClient
import com.raiz.app.data.chain.RECIPIENT
import com.raiz.app.data.chain.ScWrite
import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.chain.V2Fixtures.GOVERNANCE
import com.raiz.app.data.chain.V2Fixtures.PAYER
import com.raiz.app.data.chain.V2Fixtures.SIGNER
import com.raiz.app.data.chain.V2Fixtures.TERRITORY
import com.raiz.app.data.chain.asXdr
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.wallet.FakeSignerWallet
import com.raiz.app.data.wallet.WalletSigner
import com.raiz.app.ui.i18n.toUiText
import com.raiz.app.ui.pay.MainDispatcherRule
import com.soneso.stellar.sdk.scval.Scv
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * C5, apartado 2: una propuesta nueva en Governance v2. El monto pasa a stroops sin `Double` (con la
 * conversión de cobros), la duración se queda entre 3 y 14 días, el `proposer` es la wallet (cuenta
 * `G…` o passkey por su kit) y el territorio, el de su credencial.
 */
class CreateProposalViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    private val fake = FakeContractInvoker()
    private val governance = GovernanceClient(fake, V2Fixtures.source)

    private fun viewModel(signer: WalletSigner? = WalletSigner.Account(FakeSigner(SIGNER)), redeemed: Map<String, String> = emptyMap()) =
        CreateProposalViewModel(governance, FakeSignerWallet(signer, redeemed))

    private fun CreateProposalViewModel.fill(amount: String = "0,57", days: Int = 7) {
        updateDescription("Pintar el mural")
        updateAmountUsdc(amount)
        updateRecipient(RECIPIENT.lowercase())
        updateDuration(days)
    }

    private fun signed() = fake.records.filterIsInstance<FakeContractInvoker.Submitted>()

    private fun expectedCall(proposer: String, amount: Long, days: Long) = GovernanceClient.CREATE_PROPOSAL.call(
        GOVERNANCE,
        ScWrite.address(proposer),
        ScWrite.bytes32(TERRITORY),
        ScWrite.string("Pintar el mural"),
        ScWrite.i128(amount),
        ScWrite.address(RECIPIENT),
        ScWrite.u32(days),
    ).asXdr()

    @Test
    fun `0 coma 57 USDC sale como 5 700 000 stroops`() {
        fake.simulateReturns("get_credential", GovernanceFixtures.credentialValue(SIGNER, 500L))
        val createTx = "cd".repeat(32)
        fake.submitConfirms("create_proposal", Scv.toUint64(12uL), txHash = createTx)
        val vm = viewModel()

        vm.fill()
        assertEquals("0.57", vm.state.value.amountUsdc)
        assertEquals("con Double daba 5 699 999", 5_700_000L, vm.state.value.amountStroops)
        assertEquals(RECIPIENT, vm.state.value.recipient)
        assertTrue(vm.state.value.canSubmit)
        vm.submit()

        assertEquals(expectedCall(SIGNER, 5_700_000L, 7L), signed().single().call.asXdr())
        val state = vm.state.value
        assertTrue(state.success)
        assertEquals(12L, state.successProposalId)
        assertEquals(createTx, state.txHash)
        assertFalse("publicada, no se ofrece otra vez", state.canSubmit)
    }

    @Test
    fun `la duracion queda entre 3 y 14 dias`() {
        fake.simulateReturns("get_credential", GovernanceFixtures.credentialValue(SIGNER, 500L))
        fake.submitConfirms("create_proposal", Scv.toUint64(1uL))
        val vm = viewModel()

        vm.updateDuration(1)
        assertEquals(3, vm.state.value.durationDays)
        vm.fill(days = 30)
        assertEquals(14, vm.state.value.durationDays)
        vm.submit()

        assertEquals(expectedCall(SIGNER, 5_700_000L, 14L), signed().single().call.asXdr())
    }

    @Test
    fun `un monto que no es mayor que 0 no se ofrece publicar`() {
        fake.simulateReturns("get_credential", GovernanceFixtures.credentialValue(SIGNER, 500L))
        val vm = viewModel()

        for (amount in listOf("0", "0,00", ",", "0,00000001")) {
            vm.fill(amount = amount)
            assertFalse("$amount: ${vm.state.value.amountStroops}", vm.state.value.amountValid)
            assertFalse(vm.state.value.canSubmit)
        }
        vm.submit()
        assertTrue(signed().isEmpty())
    }

    @Test
    fun `una wallet passkey crea la propuesta por su kit`() {
        val kit = FakeSmartAccountCaller(PAYER)
        fake.simulateReturns("get_credential", GovernanceFixtures.credentialValue(PAYER, 500L))
        fake.transactionConfirms(Scv.toUint64(13uL))
        val vm = viewModel(signer = WalletSigner.SmartAccount(PAYER) { kit })

        vm.fill()
        vm.submit()

        assertEquals(expectedCall(PAYER, 5_700_000L, 7L), kit.calls.single().asXdr())
        assertTrue(fake.records.none { it is FakeContractInvoker.Submitted || it is FakeContractInvoker.Refused })
        assertEquals(13L, vm.state.value.successProposalId)
        assertEquals(TX_HASH, vm.state.value.txHash)
    }

    @Test
    fun `sin credencial no se envia nada y se dice por que`() {
        fake.simulateFails("get_credential", 203L, GOVERNANCE)
        val vm = viewModel()

        vm.fill()
        vm.submit()

        assertEquals(RaizErrorCode.NOT_A_RESIDENT.toUiText(), vm.state.value.error)
        assertTrue(signed().isEmpty())
        assertFalse(vm.state.value.submitting)
    }

    @Test
    fun `una transaccion pendiente no invita a publicar otra vez`() {
        fake.simulateReturns("get_credential", GovernanceFixtures.credentialValue(SIGNER, 500L))
        fake.submitPending("create_proposal", txHash = "ab".repeat(32))
        val vm = viewModel()

        vm.fill()
        vm.submit()
        vm.submit()

        val state = vm.state.value
        assertTrue(state.pending)
        assertFalse(state.success)
        assertNull(state.successProposalId)
        assertEquals("ab".repeat(32), state.txHash)
        assertFalse(state.canSubmit)
        assertEquals(1, signed().size)
    }

    @Test
    fun `un error del contrato llega con el texto de su codigo`() {
        fake.simulateReturns("get_credential", GovernanceFixtures.credentialValue(SIGNER, 500L))
        fake.submitFails("create_proposal", 206L, GOVERNANCE)
        val vm = viewModel()

        vm.fill()
        vm.submit()

        assertEquals(RaizErrorCode.INVALID_DURATION.toUiText(), vm.state.value.error)
        assertFalse(vm.state.value.submitting)
        assertTrue("se puede corregir y volver a publicar", vm.state.value.canSubmit)
    }
}
