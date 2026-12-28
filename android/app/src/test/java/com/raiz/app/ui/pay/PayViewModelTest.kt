package com.raiz.app.ui.pay

import com.raiz.app.R
import com.raiz.app.data.chain.AtLedger
import com.raiz.app.data.chain.ChainFailure
import com.raiz.app.data.chain.ChainResult
import com.raiz.app.data.chain.ContractCall
import com.raiz.app.data.chain.ContractInvoker
import com.raiz.app.data.chain.DeploymentsV2Loader
import com.raiz.app.data.chain.DeploymentsV2Source
import com.raiz.app.data.chain.FakeContractInvoker
import com.raiz.app.data.chain.FakeContractInvoker.Companion.LEDGER
import com.raiz.app.data.chain.FakeContractInvoker.Companion.TX_HASH
import com.raiz.app.data.chain.FakeSigner
import com.raiz.app.data.chain.FakeSmartAccountCaller
import com.raiz.app.data.chain.PaymentVectors
import com.raiz.app.data.chain.PoolClient
import com.raiz.app.data.chain.SmartAccountSubmission
import com.raiz.app.data.chain.SubmittedCall
import com.raiz.app.data.chain.TxOutcome
import com.raiz.app.data.chain.TxSigner
import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.chain.V2Fixtures.ASSET
import com.raiz.app.data.chain.V2Fixtures.MERCHANT
import com.raiz.app.data.chain.V2Fixtures.OTHER_MERCHANT
import com.raiz.app.data.chain.V2Fixtures.PAYER
import com.raiz.app.data.chain.V2Fixtures.POOL
import com.raiz.app.data.chain.V2Fixtures.SIGNER
import com.raiz.app.data.chain.at
import com.raiz.app.data.model.MerchantCategory
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.model.v2.PaymentQuote
import com.raiz.app.data.stellar.TxJournal
import com.raiz.app.ui.i18n.UiText
import com.soneso.stellar.sdk.Address
import com.soneso.stellar.sdk.scval.Scv
import com.soneso.stellar.sdk.xdr.SCValXdr
import com.soneso.stellar.sdk.xdr.toXdrBase64
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * La pantalla de pago v2 (C2) fuera del test de atadura: sin despliegue, sin wallet, la simulación
 * que falla o que aún no llega, los pagos sin recibo o pendientes (que nunca invitan a pagar otra
 * vez), los rechazados, la wallet passkey sin su kit y la doble confirmación.
 */
class PayViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    private val fake = FakeContractInvoker()
    private val pool = PoolClient(fake, V2Fixtures.source)
    private val account = Payer.Account(FakeSigner(SIGNER))

    private fun viewModel(payer: Payer? = account, price: Long? = 42_000_000L, pool: PoolClient = this.pool, unlock: Boolean = false) =
        PayViewModel(PayFixtures.handle(price), pool, FakePayerWallet(payer, unlock))

    private fun editingOf(vm: PayViewModel): PayUiState.Editing =
        vm.state.value as? PayUiState.Editing ?: throw AssertionError("se esperaba la pantalla de pago: ${vm.state.value}")

    /** Lo que llegó a firmarse o a enviarse por la puerta: nada, si el pago no salió. */
    private fun paymentsSent() = fake.records.filter { it is FakeContractInvoker.Submitted || it is FakeContractInvoker.Refused }

    private fun quotesSent() = fake.records.filterIsInstance<FakeContractInvoker.Simulated>().filter { it.call.function == "pay_merchant" }

    @Test
    fun withoutAV2DeploymentTheScreenShowsNotFoundAndNothingCanBePaid() {
        val missing = DeploymentsV2Source { RaizResult.Error(RaizErrorCode.NOT_FOUND, DeploymentsV2Loader.NO_DEPLOYMENT) }
        val vm = viewModel(pool = PoolClient(fake, missing))

        assertEquals(PayUiState.Error(RaizErrorCode.NOT_FOUND), vm.state.value)
        vm.toggleContribution()
        vm.retryQuote()
        vm.confirm()
        assertEquals(PayUiState.Error(RaizErrorCode.NOT_FOUND), vm.state.value)
        assertTrue("nada se simula ni se envía", fake.records.isEmpty())
    }

    @Test
    fun theSwitchStartsOnAndTheQuoteIsMadeWithThePayerAddress() {
        PayFixtures.seed(fake)
        fake.simulateReturns("pay_merchant", PayFixtures.amount(840_000L))

        val vm = viewModel(unlock = true)
        val editing = editingOf(vm)
        assertEquals(PayFixtures.MERCHANT_NAME, editing.merchantName)
        assertEquals(MERCHANT, editing.merchantAddress)
        assertEquals(MerchantCategory.CAFE, editing.category)
        assertEquals(42_000_000L, editing.price)
        assertTrue("encendido por defecto", editing.contribute)
        assertEquals(QuoteState.Ready(PaymentQuote(MERCHANT, 42_000_000L, 840_000L, 42_840_000L, true)), editing.quote)
        assertTrue(editing.requireBiometric)
        assertTrue("el monto vino de una orden de cobro", editing.esOrdenDeCobro)
        assertEquals(Scv.toBoolean(true).toXdrBase64(), argXdr(quotesSent().single().call, "contribute"))
        assertEquals(addressXdr(SIGNER), argXdr(quotesSent().single().call, "payer"))

        // Una wallet passkey cotiza con su C…, aunque no firme la transacción.
        fake.records.clear()
        viewModel(payer = Payer.SmartAccount(PAYER) { null })
        assertEquals(addressXdr(PAYER), argXdr(quotesSent().single().call, "payer"))

    }

    @Test
    fun withoutAnAmountInTheRouteThePayerTypesIt() {
        PayFixtures.seed(fake)
        fake.simulateReturns("pay_merchant", PayFixtures.amount(200_000L))
        val vm = viewModel(price = null)

        val open = editingOf(vm)
        assertFalse(open.esOrdenDeCobro)
        assertEquals("", open.amountInput)
        assertEquals(QuoteState.NoAmount, open.quote)
        vm.toggleContribution()
        vm.toggleContribution()
        vm.confirm()
        assertFalse(editingOf(vm).canConfirm)
        assertTrue("sin monto no se simula ni se paga", quotesSent().isEmpty() && paymentsSent().isEmpty())

        // Escribir "10,5" simula una vez, al dejar de escribir, y no en cada tecla.
        listOf("1", "10", "10,", "10,5").forEach(vm::updateAmount)
        assertEquals("10.5", editingOf(vm).amountInput)
        assertEquals(QuoteState.Quoting, editingOf(vm).quote)
        assertTrue(quotesSent().isEmpty())
        main.waitForQuote()
        assertEquals(1, quotesSent().size)
        assertEquals(105_000_000L, editingOf(vm).price)
        assertEquals(105_200_000L, editingOf(vm).total)
        assertTrue(editingOf(vm).canConfirm)

        // Un cambio que no cambia el monto no vuelve a simular; otro deja sin valor la simulación anterior.
        vm.updateAmount("10.50")
        assertTrue(editingOf(vm).canConfirm)
        vm.updateAmount("1")
        assertNull(editingOf(vm).total)
        assertFalse(editingOf(vm).canConfirm)
        main.waitForQuote()
        assertEquals(10_000_000L, editingOf(vm).price)
        assertEquals(10_200_000L, editingOf(vm).total)

        // Borrarlo deja la pantalla como al abrirla.
        vm.updateAmount("")
        main.waitForQuote()
        assertEquals(QuoteState.NoAmount, editingOf(vm).quote)
        assertEquals(2, quotesSent().size)
    }

    @Test
    fun theAmountOfAPaymentRequestCannotBeChangedNorAnyWhileSending() {
        PayFixtures.seed(fake)
        fake.simulateReturns("pay_merchant", PayFixtures.amount(840_000L))
        val request = viewModel(price = 42_000_000L)
        request.updateAmount("1")
        assertEquals(42_000_000L, editingOf(request).price)
        assertTrue(editingOf(request).canConfirm)

        val gate = HeldGate(fake, holdQuotes = false)
        val vm = viewModel(price = null, pool = PoolClient(gate, V2Fixtures.source))
        vm.updateAmount("4.2")
        main.waitForQuote()
        vm.confirm()
        vm.updateAmount("9")
        assertEquals(42_000_000L, editingOf(vm).price)
        assertEquals(1, gate.payments.size)
    }

    @Test
    fun whenNobodyKnowsIfThePaymentLeftTheScreenSaysSoAndOffersNoNewPayment() {
        PayFixtures.seed(fake)
        fake.simulateReturns("pay_merchant", PayFixtures.amount(840_000L))
        val kit = FakeSmartAccountCaller(PAYER) { SmartAccountSubmission.Unknown("se perdió la respuesta") }
        val vm = viewModel(payer = Payer.SmartAccount(PAYER) { kit })
        vm.confirm()
        assertEquals(PayUiState.OutcomeUnknown, vm.state.value)
        vm.confirm()
        assertEquals(1, kit.calls.size)
    }

    @Test
    fun aQuoteThatFailsShowsItsCodeAndBlocksTheConfirmationUntilItIsRetried() {
        PayFixtures.seed(fake)
        fake.simulateFails("pay_merchant", 10L, contractId = ASSET)
        val vm = viewModel()

        val failed = editingOf(vm)
        assertEquals(QuoteState.Failed(RaizErrorCode.INSUFFICIENT_BALANCE), failed.quote)
        assertNull(failed.contribution)
        assertNull(failed.total)
        assertFalse(failed.canConfirm)
        vm.confirm()
        assertTrue("sin simulación válida no se autoriza", paymentsSent().isEmpty())

        fake.simulateReturns("pay_merchant", PayFixtures.amount(840_000L))
        vm.retryQuote()
        val ready = editingOf(vm)
        assertEquals(840_000L, ready.contribution)
        assertEquals(42_840_000L, ready.total)
        assertTrue(ready.canConfirm)
    }

    /** Entre la cifra de la pantalla y la firma, el contrato cambió lo que cobra. */
    @Test
    fun ifTheTotalChangedNothingIsPaidAndTheNewOneHasToBeSeenFirst() {
        val changed = ChainFailure.NotAsShown("otro aporte")
        fake.onSubmit("pay_merchant") { _, _ -> ChainResult.Failed(changed) }
        val kit = FakeSmartAccountCaller(PAYER) { SmartAccountSubmission.Failed(changed) }
        for (payer in listOf(account, Payer.SmartAccount(PAYER) { kit })) {
            PayFixtures.seed(fake)
            fake.simulateReturns("pay_merchant", PayFixtures.amount(840_000L))
            val vm = viewModel(payer)
            vm.confirm()

            val stopped = editingOf(vm)
            assertEquals(QuoteState.Failed(RaizErrorCode.PAYMENT_CHANGED), stopped.quote)
            assertNull("la cifra vieja ya no se enseña", stopped.total)
            assertFalse(stopped.submitting)
            assertFalse(stopped.canConfirm)

            fake.simulateReturns("pay_merchant", PayFixtures.amount(2_100_000L))
            vm.retryQuote()
            assertEquals(44_100_000L, editingOf(vm).total)
            assertTrue(editingOf(vm).canConfirm)
        }
    }

    @Test
    fun whileQuotingNothingCanBeAuthorizedAndAnOldQuoteIsNeverShown() {
        PayFixtures.seed(fake)
        val gate = HeldGate(fake)
        val vm = PayViewModel(PayFixtures.handle(42_000_000L), PoolClient(gate, V2Fixtures.source), FakePayerWallet(account))

        val quoting = editingOf(vm)
        assertEquals(QuoteState.Quoting, quoting.quote)
        assertNull(quoting.contribution)
        assertFalse(quoting.canConfirm)
        vm.confirm()
        assertTrue(gate.payments.isEmpty())

        // Cambia el interruptor mientras la primera simulación sigue en vuelo: se simula otra vez.
        vm.toggleContribution()
        assertEquals(2, gate.quotes.size)
        assertEquals(Scv.toBoolean(false).toXdrBase64(), argXdr(gate.quotes[1].first, "contribute"))
        // La respuesta vieja (encendido) llega tarde y no se muestra.
        gate.quotes[0].second.complete(ChainResult.Ok(PayFixtures.amount(840_000L)))
        assertEquals(QuoteState.Quoting, editingOf(vm).quote)
        gate.quotes[1].second.complete(ChainResult.Ok(PayFixtures.amount(0L)))
        val off = editingOf(vm)
        assertFalse(off.contribute)
        assertEquals(0L, off.contribution)
        assertEquals(42_000_000L, off.total)
        assertTrue(off.canConfirm)
    }

    @Test
    fun confirmingTwiceSendsOnceAndTheSwitchStaysWhileSending() {
        PayFixtures.seed(fake)
        fake.simulateReturns("pay_merchant", PayFixtures.amount(840_000L))
        val gate = HeldGate(fake, holdQuotes = false)
        val vm = PayViewModel(PayFixtures.handle(42_000_000L), PoolClient(gate, V2Fixtures.source), FakePayerWallet(account))

        vm.confirm()
        vm.confirm()
        vm.toggleContribution()
        assertEquals(1, gate.payments.size)
        val sending = editingOf(vm)
        assertTrue(sending.submitting)
        assertTrue("el interruptor no cambia mientras se envía", sending.contribute)
        assertFalse(sending.canConfirm)

        gate.payments.single().second.complete(ChainResult.Ok(TxOutcome.Pending(TX_HASH)))
        assertEquals(PayUiState.Pending(TX_HASH), vm.state.value)
    }

    @Test
    fun aConfirmedPaymentWithoutItsReceiptIsDoneAndOffersNoNewPayment() {
        PayFixtures.seed(fake)
        fake.simulateReturns("pay_merchant", PayFixtures.amount(840_000L))
        // Entró sin evento payment_v2: el pago está hecho y no hay recibo.
        fake.submitConfirms("pay_merchant", PayFixtures.amount(840_000L), events = emptyList())
        val vm = viewModel()
        vm.confirm()
        assertEquals(PayUiState.PaidWithoutReceipt(TX_HASH), vm.state.value)
        vm.confirm()
        vm.toggleContribution()
        assertEquals("no se paga otra vez", 1, paymentsSent().size)
        assertEquals(PayUiState.PaidWithoutReceipt(TX_HASH), vm.state.value)

        // Entró y su valor no se puede leer.
        fake.records.clear()
        fake.submitConfirms("pay_merchant", Scv.toBoolean(true))
        val unreadable = viewModel()
        unreadable.confirm()
        assertEquals(PayUiState.PaidWithoutReceipt(TX_HASH), unreadable.state.value)
    }

    @Test
    fun aPendingPaymentSaysSoAndOffersNoNewPayment() {
        PayFixtures.seed(fake)
        fake.simulateReturns("pay_merchant", PayFixtures.amount(840_000L))
        fake.submitPending("pay_merchant")
        val vm = viewModel()
        vm.confirm()
        assertEquals(PayUiState.Pending(TX_HASH), vm.state.value)
        vm.confirm()
        assertEquals(1, paymentsSent().size)

        // Una wallet passkey: el kit la envió sin ver su veredicto y la transacción aún no se lee.
        val kit = FakeSmartAccountCaller(PAYER) { SmartAccountSubmission.Unconfirmed(TX_HASH) }
        fake.onTransaction = { ChainResult.Failed(ChainFailure.Network("sin respuesta")) }
        val passkey = viewModel(payer = Payer.SmartAccount(PAYER) { kit })
        passkey.confirm()
        assertEquals(PayUiState.Pending(TX_HASH), passkey.state.value)
        passkey.confirm()
        assertEquals(1, kit.calls.size)
    }

    @Test
    fun aPasskeyPaymentTheKitSawAppliedIsDoneEvenIfItCannotBeReadHere() {
        PayFixtures.seed(fake)
        fake.simulateReturns("pay_merchant", PayFixtures.amount(840_000L))
        val kit = FakeSmartAccountCaller(PAYER) { SmartAccountSubmission.Applied(TX_HASH, LEDGER) }
        fake.onTransaction = { ChainResult.Failed(ChainFailure.Network("sin respuesta")) }
        val vm = viewModel(payer = Payer.SmartAccount(PAYER) { kit })
        vm.confirm()
        assertEquals(PayUiState.PaidWithoutReceipt(TX_HASH), vm.state.value)
    }

    @Test
    fun aRejectedPaymentShowsTheTextOfItsCode() {
        PayFixtures.seed(fake)
        fake.simulateReturns("pay_merchant", PayFixtures.amount(840_000L))
        fake.submitFails("pay_merchant", 104L, contractId = POOL)
        val vm = viewModel()
        vm.confirm()
        assertEquals(PayUiState.Error(RaizErrorCode.MERCHANT_NOT_FOUND), vm.state.value)

        // El kit no la envió: la passkey no se pudo usar.
        val kit = FakeSmartAccountCaller(PAYER) { SmartAccountSubmission.Failed(ChainFailure.Host("Auth", "passkey")) }
        val passkey = viewModel(payer = Payer.SmartAccount(PAYER) { kit })
        passkey.confirm()
        assertEquals(PayUiState.Error(RaizErrorCode.UNAUTHORIZED), passkey.state.value)
    }

    @Test
    fun withoutAWalletThereIsNothingToQuoteOrPay() {
        PayFixtures.seed(fake)
        val vm = viewModel(payer = null)
        assertEquals(PayUiState.Error(RaizErrorCode.UNAUTHORIZED, UiText.Resource(R.string.pay_error_no_wallet)), vm.state.value)
        vm.confirm()
        assertTrue(quotesSent().isEmpty())
        assertTrue(paymentsSent().isEmpty())
    }

    @Test
    fun aPasskeyWalletWithoutTheKitOfItsAccountUsesNoKey() {
        PayFixtures.seed(fake)
        fake.simulateReturns("pay_merchant", PayFixtures.amount(840_000L))
        // Sin la Activity (o sin passkey guardada) no hay kit: no se firma con ninguna otra clave.
        val noKit = viewModel(payer = Payer.SmartAccount(PAYER) { null })
        noKit.confirm()
        assertEquals(PayUiState.Error(RaizErrorCode.UNAUTHORIZED), noKit.state.value)

        // El kit de otra cuenta tampoco: el pagador cotizado es el que paga.
        val other = FakeSmartAccountCaller(V2Fixtures.BLEND_POOL)
        val wrongKit = viewModel(payer = Payer.SmartAccount(PAYER) { other })
        wrongKit.confirm()
        assertEquals(PayUiState.Error(RaizErrorCode.UNAUTHORIZED), wrongKit.state.value)
        assertTrue(other.calls.isEmpty())
        assertTrue(paymentsSent().isEmpty())
        assertTrue(fake.records.none { it is FakeContractInvoker.TransactionRead })
    }

    @Test
    fun aMerchantThatCannotBeReadShowsItsCode() {
        fake.simulateFails("get_merchant", 104L, contractId = POOL)
        assertEquals(PayUiState.Error(RaizErrorCode.MERCHANT_NOT_FOUND), viewModel().state.value)
        assertTrue(quotesSent().isEmpty())
    }

    @Test
    fun aTerritoryThatCannotBeReadLeavesTheReceiptWithoutItsName() {
        PayFixtures.seed(fake)
        fake.simulateFails("get_territory", 101L, contractId = POOL)
        val case = PaymentVectors.case("contribution-on")
        fake.simulateReturns("pay_merchant", PaymentVectors.returnedXdr(case))
        fake.submitConfirms("pay_merchant", PaymentVectors.returnedXdr(case), events = listOf(PaymentVectors.eventOf(case)))
        val vm = viewModel()
        vm.confirm()
        val paid = vm.state.value as? PayUiState.Paid ?: throw AssertionError("se esperaba el recibo: ${vm.state.value}")
        assertEquals(PaymentVectors.receipt(case, TX_HASH, LEDGER), paid.receipt)
        assertEquals(PayFixtures.MERCHANT_NAME, paid.merchantName)
        assertNull(paid.territoryName)
    }

    @Test
    fun aReceiptOfAnotherMerchantIsNoReceipt() {
        // El evento de la transacción es de otro comercio: no es el recibo de este pago.
        PayFixtures.seed(fake)
        val case = PaymentVectors.case("contribution-on")
        val event = PaymentVectors.eventOf(case)
        val topics = event.topics.toMutableList()
        topics[2] = Address(OTHER_MERCHANT).toSCVal()
        fake.simulateReturns("pay_merchant", PaymentVectors.returnedXdr(case))
        fake.submitConfirms("pay_merchant", PaymentVectors.returnedXdr(case), events = listOf(event.copy(topics = topics)))
        val vm = viewModel()
        vm.confirm()
        assertEquals(PayUiState.PaidWithoutReceipt(TX_HASH), vm.state.value)
    }

    // Los `SCVal` se comparan por su XDR: los `ByteArray` de dentro no se comparan por contenido.
    private fun addressXdr(strKey: String): String = Address(strKey).toSCVal().toXdrBase64()

    private fun argXdr(call: ContractCall, name: String): String = call.args.single { it.name == name }.value.toXdrBase64()

    /**
     * La puerta falsa, pero `pay_merchant` espera a que el test lo suelte: la simulación (si
     * [holdQuotes]) y el envío. Lo demás contesta la de dentro.
     */
    private class HeldGate(private val inner: FakeContractInvoker, private val holdQuotes: Boolean = true) : ContractInvoker by inner {
        val quotes = mutableListOf<Pair<ContractCall, CompletableDeferred<ChainResult<SCValXdr>>>>()
        val payments = mutableListOf<Pair<ContractCall, CompletableDeferred<ChainResult<TxOutcome<SubmittedCall>>>>>()

        override suspend fun simulate(call: ContractCall): ChainResult<AtLedger<SCValXdr>> {
            if (call.function != "pay_merchant" || !holdQuotes) return inner.simulate(call)
            val answer = CompletableDeferred<ChainResult<SCValXdr>>()
            quotes += call to answer
            return answer.await().at()
        }

        override suspend fun submit(call: ContractCall, signer: TxSigner, journal: TxJournal?): ChainResult<TxOutcome<SubmittedCall>> {
            val answer = CompletableDeferred<ChainResult<TxOutcome<SubmittedCall>>>()
            payments += call to answer
            return answer.await()
        }
    }
}
