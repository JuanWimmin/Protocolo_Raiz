package com.raiz.app.ui.pay

import com.ionspin.kotlin.bignum.integer.BigInteger
import com.raiz.app.data.chain.ChainFailure
import com.raiz.app.data.chain.ChainResult
import com.raiz.app.data.chain.ContractCall
import com.raiz.app.data.chain.FakeContractInvoker
import com.raiz.app.data.chain.FakeContractInvoker.Companion.LEDGER
import com.raiz.app.data.chain.FakeContractInvoker.Companion.TX_HASH
import com.raiz.app.data.chain.FakeSigner
import com.raiz.app.data.chain.FakeSmartAccountCaller
import com.raiz.app.data.chain.PaymentVectors
import com.raiz.app.data.chain.PaymentVectors.argument
import com.raiz.app.data.chain.PoolClient
import com.raiz.app.data.chain.SubmittedCall
import com.raiz.app.data.chain.TxOutcome
import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.chain.V2Fixtures.PAYER
import com.raiz.app.data.chain.V2Fixtures.SIGNER
import com.raiz.app.data.chain.isAsShown
import com.soneso.stellar.sdk.scval.Scv
import com.soneso.stellar.sdk.xdr.SCValXdr
import com.soneso.stellar.sdk.xdr.toXdrBase64
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * El test de atadura del aporte (plan 9.4), con nombre propio. En los tres estados de los vectores
 * (`contribution-on`: encendido con aporte mayor que 0; `contribution-off`: apagado;
 * `rounds-to-zero`: encendido con un aporte que redondea a 0) comprueba la cadena completa:
 * 1. el estado de la pantalla, que sale del ViewModel: el interruptor, el aporte mostrado y el total;
 * 2. los argumentos de la invocación que capturó la puerta falsa (la cotización y el pago de una
 *    cuenta G…) o la costura del kit (el pago de una wallet passkey): `contribute` y `price`,
 *    comparados con el vector y con la pantalla;
 * 3. lo único que se podrá firmar en ese pago: la autorización que grabó el contrato, con lo que dice la pantalla;
 * 4. el recibo, decodificado del evento del caso del vector que corresponde.
 * Si la pantalla dice una cosa y la invocación, la firma o el recibo otra, falla.
 *
 * La puerta falsa contesta como el contrato de los vectores: busca el caso por el `price` y el
 * `contribute` que le llegan y devuelve su aporte y su evento. Si la app manda otro interruptor u otro
 * precio, el recibo es el de otro caso, o no hay caso y la cotización o el pago fallan.
 *
 * Los tres vectores coinciden con el 2 % redondeado hacia abajo, así que un aporte calculado en la
 * app pasaría los tres estados; [aContributionComputedInTheAppIsCaught] usa uno que ninguna fórmula da.
 */
class ContributionBindingTest {

    @get:Rule
    val main = MainDispatcherRule()

    private val fake = FakeContractInvoker()
    private val pool = PoolClient(fake, V2Fixtures.source)

    // ── Wallet de frase semilla: una cuenta G… firma por la puerta de C1 ─────────────────────

    @Test
    fun accountWalletContributionOn() = bindingWithAccount("contribution-on")

    @Test
    fun accountWalletContributionOff() = bindingWithAccount("contribution-off")

    @Test
    fun accountWalletContributionRoundsToZero() = bindingWithAccount("rounds-to-zero")

    // ── Wallet passkey: el smart account C… del vector paga por el kit ───────────────────────

    @Test
    fun passkeyWalletContributionOn() = bindingWithPasskey("contribution-on")

    @Test
    fun passkeyWalletContributionOff() = bindingWithPasskey("contribution-off")

    @Test
    fun passkeyWalletContributionRoundsToZero() = bindingWithPasskey("rounds-to-zero")

    /**
     * El contrato de esta prueba devuelve 7, en la simulación y en el evento: el 2 % de 42 000 000
     * sería 840 000. La pantalla y el recibo dicen 7, y el total 42 000 007.
     */
    @Test
    fun aContributionComputedInTheAppIsCaught() {
        PayFixtures.seed(fake)
        val event = PaymentVectors.eventOf(PaymentVectors.case("contribution-on"))
        val data = (event.data as SCValXdr.Map).value!!.value
            .associate { (it.key as SCValXdr.Sym).value.value to it.`val` }.toMutableMap()
        data["contribution"] = PayFixtures.amount(7L)
        fake.simulateReturns("pay_merchant", PayFixtures.amount(7L))
        fake.submitConfirms("pay_merchant", PayFixtures.amount(7L), events = listOf(event.copy(data = V2Fixtures.structValue(data))))
        val vm = PayViewModel(PayFixtures.handle(42_000_000L), pool, FakePayerWallet(Payer.Account(FakeSigner(SIGNER))))

        val editing = editingOf(vm)
        assertTrue(editing.contribute)
        assertEquals(7L, editing.contribution)
        assertEquals(42_000_007L, editing.total)
        vm.confirm()
        val sent = fake.records.filterIsInstance<FakeContractInvoker.Submitted>().single().call
        assertEquals("solo se firma el aporte de la pantalla", 7L, sent.shown?.last()?.amount)
        val paid = paidOf(vm)
        assertEquals(7L, paid.receipt.contribution)
        assertEquals(42_000_007L, paid.total)
    }

    // ── La cadena ───────────────────────────────────────────────────────────────────────────

    private fun bindingWithAccount(name: String) {
        contractAsInTheVectors()
        binding(
            name = name,
            payer = Payer.Account(FakeSigner(SIGNER)),
            payerArg = SIGNER,
            sentCall = {
                val submitted = fake.records.filterIsInstance<FakeContractInvoker.Submitted>().single()
                assertEquals(name, SIGNER, submitted.signer)
                submitted.call
            },
        )
    }

    private fun bindingWithPasskey(name: String) {
        contractAsInTheVectors()
        val kit = FakeSmartAccountCaller(PAYER)
        // La transacción que el kit dice haber enviado es la de la llamada que recibió.
        fake.onTransaction = { hash -> transactionOf(kit.calls.last(), hash) }
        binding(
            name = name,
            payer = Payer.SmartAccount(PAYER) { kit },
            payerArg = null,
            sentCall = {
                assertTrue(name, fake.records.none { it is FakeContractInvoker.Submitted || it is FakeContractInvoker.Refused })
                assertEquals(name, listOf(FakeContractInvoker.TransactionRead(TX_HASH)), fake.records.filterIsInstance<FakeContractInvoker.TransactionRead>())
                kit.calls.single()
            },
        )
    }

    /**
     * La cadena de un caso: la pantalla, la cotización y el pago que salen de ella, y el recibo.
     * [payerArg] es el `payer` que va en la invocación cuando no es el `C…` del vector.
     */
    private fun binding(name: String, payer: Payer, payerArg: String?, sentCall: () -> ContractCall) {
        val case = PaymentVectors.case(name)
        val price = PaymentVectors.price(case)
        val contribute = PaymentVectors.contribute(case)
        val returned = PaymentVectors.returned(case)
        val vm = PayViewModel(PayFixtures.handle(price), pool, FakePayerWallet(payer))

        // El interruptor está encendido por defecto; el caso apagado se alcanza con el interruptor.
        assertTrue(name, editingOf(vm).contribute)
        if (!contribute) vm.toggleContribution()

        // 1. La pantalla: el interruptor, el aporte que devolvió el contrato y el total.
        val screen = editingOf(vm)
        assertEquals(name, contribute, screen.contribute)
        assertEquals(name, returned, screen.contribution)
        assertEquals(name, price + returned, screen.total)
        assertTrue(name, screen.canConfirm)

        // 2. La simulación que dio esa pantalla: la invocación del vector y lo mismo que la pantalla.
        val quoted = fake.records.filterIsInstance<FakeContractInvoker.Simulated>().last { it.call.function == "pay_merchant" }.call
        PaymentVectors.assertSentAsVector(quoted, case, payer = payerArg)
        assertSameAsScreen(name, quoted, screen)

        vm.confirm()

        // 2. El pago: la invocación del vector y lo mismo que la pantalla.
        val sent = sentCall()
        PaymentVectors.assertSentAsVector(sent, case, payer = payerArg)
        assertSameAsScreen(name, sent, screen)

        // 3. La firma: solo vale la autorización del caso, que mueve lo que dice la pantalla.
        assertTrue(name, sent.isAsShown(PaymentVectors.authorization(case, payer = payerArg)))
        assertEquals(name, screen.total, sent.shown?.sumOf { it.amount })

        // 4. El recibo: el del evento del caso, y dice lo mismo que la pantalla.
        val paid = paidOf(vm)
        assertEquals(name, PaymentVectors.receipt(case, TX_HASH, LEDGER), paid.receipt)
        assertEquals(name, screen.price, paid.receipt.price)
        assertEquals(name, screen.contribute, paid.receipt.contribute)
        assertEquals(name, screen.contribution, paid.receipt.contribution)
        assertEquals(name, screen.total, paid.total)
        assertEquals(name, PaymentVectors.territoryName, paid.territoryName)
    }

    private fun assertSameAsScreen(name: String, call: ContractCall, screen: PayUiState.Editing) {
        assertEquals("$name: contribute", Scv.toBoolean(screen.contribute).toXdrBase64(), call.argument("contribute").toXdrBase64())
        assertEquals("$name: price", Scv.toInt128(BigInteger.fromLong(screen.price)).toXdrBase64(), call.argument("price").toXdrBase64())
    }

    /** La puerta falsa contesta como el contrato de los vectores, por los argumentos de cada llamada. */
    private fun contractAsInTheVectors() {
        PayFixtures.seed(fake)
        fake.onSimulate("pay_merchant") { call ->
            PaymentVectors.caseFor(call)?.let { ChainResult.Ok(PaymentVectors.returnedXdr(it)) } ?: noVector(call)
        }
        fake.onSubmit("pay_merchant") { call, _ -> transactionOf(call, TX_HASH) }
    }

    /** La transacción de esa llamada, confirmada con el valor de retorno y el evento de su caso. */
    private fun transactionOf(call: ContractCall, txHash: String): ChainResult<TxOutcome<SubmittedCall>> {
        val case: JsonObject = PaymentVectors.caseFor(call) ?: return noVector(call)
        val value = SubmittedCall(PaymentVectors.returnedXdr(case), listOf(PaymentVectors.eventOf(case)))
        return ChainResult.Ok(TxOutcome.Confirmed(value, txHash, LEDGER))
    }

    private fun noVector(call: ContractCall): ChainResult.Failed =
        ChainResult.Failed(ChainFailure.Malformed("ningún vector con price y contribute de ${call.args}"))

    private fun editingOf(vm: PayViewModel): PayUiState.Editing =
        vm.state.value as? PayUiState.Editing ?: throw AssertionError("se esperaba la pantalla de pago: ${vm.state.value}")

    private fun paidOf(vm: PayViewModel): PayUiState.Paid =
        vm.state.value as? PayUiState.Paid ?: throw AssertionError("se esperaba el recibo: ${vm.state.value}")
}
