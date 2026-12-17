package com.raiz.app.ui.pay

import androidx.lifecycle.viewModelScope
import com.raiz.app.data.chain.ChainResult
import com.raiz.app.data.chain.ContractCall
import com.raiz.app.data.chain.ContractInvoker
import com.raiz.app.data.chain.FakeContractInvoker
import com.raiz.app.data.chain.FakeContractInvoker.Companion.LEDGER
import com.raiz.app.data.chain.FakeContractInvoker.Companion.TX_HASH
import com.raiz.app.data.chain.FakeSigner
import com.raiz.app.data.chain.PaymentVectors
import com.raiz.app.data.chain.PoolClient
import com.raiz.app.data.chain.SubmittedCall
import com.raiz.app.data.chain.TxOutcome
import com.raiz.app.data.chain.TxSigner
import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.chain.V2Fixtures.SIGNER
import com.raiz.app.data.receipts.DeviceReceiptJournal
import com.raiz.app.data.receipts.MemoryReceiptStorage
import com.raiz.app.data.stellar.TxJournal
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** C7: un pago con recibo deja su recibo en el diario del pagador; sin recibo o pendiente, nada. */
class PayReceiptJournalTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val fake = FakeContractInvoker()
    private val storage = MemoryReceiptStorage()
    private val journal = DeviceReceiptJournal(storage) { 7_000L }

    private fun viewModel(invoker: ContractInvoker = fake) = PayViewModel(
        PayFixtures.handle(42_000_000L),
        PoolClient(invoker, V2Fixtures.source),
        FakePayerWallet(Payer.Account(FakeSigner(SIGNER))),
        journal,
    )

    @Test
    fun aPaidPaymentLeavesItsReceiptUnderThePayerAddress() {
        PayFixtures.seed(fake)
        val case = PaymentVectors.case("contribution-on")
        fake.simulateReturns("pay_merchant", PaymentVectors.returnedXdr(case))
        fake.submitConfirms("pay_merchant", PaymentVectors.returnedXdr(case), events = listOf(PaymentVectors.eventOf(case)))
        val vm = viewModel()
        vm.confirm()

        val paid = vm.state.value as? PayUiState.Paid ?: throw AssertionError("se esperaba el recibo: ${vm.state.value}")
        val saved = journal.payments(SIGNER)
        assertEquals(listOf(PaymentVectors.receipt(case, TX_HASH, LEDGER)), saved.map { it.receipt })
        assertEquals(paid.receipt, saved.single().receipt)
        assertEquals(7_000L, saved.single().paidAtMillis)
        assertEquals(setOf(SIGNER), storage.values.keys)
    }

    @Test
    fun closingTheScreenWhileSendingDoesNotLoseTheReceipt() {
        PayFixtures.seed(fake)
        val case = PaymentVectors.case("contribution-on")
        val answer = CompletableDeferred<Unit>()
        fake.simulateReturns("pay_merchant", PaymentVectors.returnedXdr(case))
        fake.submitConfirms("pay_merchant", PaymentVectors.returnedXdr(case), events = listOf(PaymentVectors.eventOf(case)))
        val slow = object : ContractInvoker by fake {
            override suspend fun submit(call: ContractCall, signer: TxSigner, journal: TxJournal?): ChainResult<TxOutcome<SubmittedCall>> {
                answer.await()
                return fake.submit(call, signer, journal)
            }
        }
        val vm = viewModel(slow)
        vm.confirm()
        // Lo que hace Android al cerrar la pantalla. La transacción ya salió.
        vm.viewModelScope.cancel()
        assertTrue(journal.payments(SIGNER).isEmpty())
        answer.complete(Unit)
        assertEquals(listOf(PaymentVectors.receipt(case, TX_HASH, LEDGER)), journal.payments(SIGNER).map { it.receipt })
    }

    @Test
    fun aPaymentWithoutReceiptOrPendingLeavesNothing() {
        PayFixtures.seed(fake)
        fake.simulateReturns("pay_merchant", PayFixtures.amount(840_000L))
        fake.submitConfirms("pay_merchant", PayFixtures.amount(840_000L), events = emptyList())
        val withoutReceipt = viewModel()
        withoutReceipt.confirm()
        assertEquals(PayUiState.PaidWithoutReceipt(TX_HASH), withoutReceipt.state.value)

        fake.submitPending("pay_merchant")
        val pending = viewModel()
        pending.confirm()
        assertEquals(PayUiState.Pending(TX_HASH), pending.state.value)

        assertTrue(journal.payments(SIGNER).isEmpty())
        assertTrue(storage.values.isEmpty())
    }
}
