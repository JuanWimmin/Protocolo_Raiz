package com.raiz.app.data.chain

import com.ionspin.kotlin.bignum.integer.BigInteger
import com.raiz.app.data.chain.V2Fixtures.ASSET
import com.raiz.app.data.chain.V2Fixtures.MERCHANT
import com.raiz.app.data.chain.V2Fixtures.PAYER
import com.raiz.app.data.chain.V2Fixtures.POOL
import com.raiz.app.data.chain.V2Fixtures.SIGNER
import com.raiz.app.data.chain.V2Fixtures.arr
import com.raiz.app.data.chain.V2Fixtures.obj
import com.raiz.app.data.chain.V2Fixtures.scVal
import com.raiz.app.data.chain.V2Fixtures.str
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.model.v2.PaymentQuote
import com.raiz.app.data.model.v2.PaymentReceipt
import com.raiz.app.data.model.v2.PaymentResult
import com.raiz.app.data.stellar.TxJournal
import com.soneso.stellar.sdk.Address
import com.soneso.stellar.sdk.scval.Scv
import com.soneso.stellar.sdk.xdr.SCValXdr
import com.soneso.stellar.sdk.xdr.toXdrBase64
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Test 3 del encargo: el pago con la puerta falsa en los tres estados del test de atadura
 * (encendido con aporte mayor que 0, apagado, encendido con aporte que redondea a 0). Los argumentos
 * llevan el interruptor tal cual, y la cotización y el recibo repiten lo que devolvió el contrato,
 * también cuando ninguna fórmula local lo daría.
 *
 * Las cotizaciones usan el pagador `C…` del vector y se comparan con su invocación tal cual. Los
 * pagos los firma [SIGNER], una cuenta `G…`, como exigen las dos puertas: su invocación es la del
 * vector salvo el `payer`.
 */
class PaymentTest {
    private val fake = FakeContractInvoker()
    private val pool = PoolClient(fake, V2Fixtures.source)
    private val vectors = V2Fixtures.json("vectors/payment_v2.json")

    private fun case(name: String): JsonObject =
        vectors.arr("cases").map { it.jsonObject }.single { it.getValue("name").str() == name }

    private fun args(case: JsonObject) = case.obj("invocation").arr("args").map { it.jsonObject }

    private fun arg(case: JsonObject, name: String): String = args(case).single { it.getValue("name").str() == name }.getValue("value").str()

    private fun eventOf(case: JsonObject): ContractEvent {
        val event = case.obj("event")
        return ContractEvent(
            contractId = event.getValue("contract_id").str(),
            topics = event.arr("topics").map { scVal(it.jsonObject.getValue("xdr").str()) },
            data = scVal(event.obj("data").getValue("xdr").str()),
        )
    }

    private fun amount(value: Long): SCValXdr = Scv.toInt128(BigInteger.fromLong(value))

    /**
     * Lo enviado por la puerta es exactamente la invocación del vector, argumento por argumento. Con
     * [payer], el `payer` es esa cuenta y no el `C…` del vector: un envío lo firma una cuenta `G…`.
     */
    private fun assertSentAsVector(call: ContractCall, case: JsonObject, payer: String? = null) {
        assertEquals(POOL, call.contractId)
        assertEquals("pay_merchant", call.function)
        val expected = args(case)
        assertEquals(expected.map { it.getValue("name").str() }, call.args.map { it.name })
        expected.zip(call.args).forEach { (vector, sent) ->
            val name = vector.getValue("name").str()
            val want = if (name == "payer" && payer != null) Address(payer).toSCVal().toXdrBase64() else vector.getValue("xdr").str()
            assertEquals(name, want, sent.value.toXdrBase64())
        }
    }

    @Test
    fun theThreeStatesQuoteAndPayWhatTheContractReturned() = runTest {
        for (name in listOf("contribution-on", "contribution-off", "rounds-to-zero")) {
            val case = case(name)
            val price = arg(case, "price").toLong()
            val contribute = arg(case, "contribute").toBooleanStrict()
            val returned = case.obj("returns").getValue("value").str().toLong()
            val returnedXdr = scVal(case.obj("returns").getValue("xdr").str())

            fake.simulateReturns("pay_merchant", returnedXdr)
            val quote = pool.quotePayMerchant(arg(case, "payer"), arg(case, "merchant"), price, contribute)
            assertEquals(name, RaizResult.Success(PaymentQuote(arg(case, "merchant"), price, returned, price + returned, contribute)), quote)
            assertSentAsVector(fake.calls.last(), case)

            // El pago lo firma una cuenta G…: el C… del vector paga por el kit (SmartAccountPaymentTest).
            fake.submitConfirms("pay_merchant", returnedXdr, events = listOf(eventOf(case)))
            val paid = pool.payMerchant(FakeSigner(SIGNER), arg(case, "merchant"), price, contribute)
            val fields = case.obj("event").obj("data").arr("fields").map { it.jsonObject }
                .associate { it.getValue("name").str() to it.getValue("value").str() }
            val topics = case.obj("event").arr("topics").map { it.jsonObject }
                .associate { it.getValue("name").str() to it.getValue("value").str() }
            val receipt = PaymentReceipt(
                territoryId = topics.getValue("territory"),
                merchant = topics.getValue("merchant"),
                asset = fields.getValue("asset"),
                price = fields.getValue("price").toLong(),
                contribution = fields.getValue("contribution").toLong(),
                contribute = fields.getValue("contribute").toBooleanStrict(),
                txHash = FakeContractInvoker.TX_HASH,
                ledger = FakeContractInvoker.LEDGER,
            )
            val expected = TxOutcome.Confirmed(PaymentResult(returned, receipt), FakeContractInvoker.TX_HASH, FakeContractInvoker.LEDGER)
            assertEquals(name, RaizResult.Success(expected), paid)
            assertSentAsVector(fake.calls.last(), case, payer = SIGNER)
            val submitted = fake.records.last() as FakeContractInvoker.Submitted
            assertEquals(SIGNER, submitted.signer)
        }
    }

    @Test
    fun whateverTheContractReturnsIsRepeatedWithoutAFormula() = runTest {
        // 2 % de 42 000 000 sería 840 000: el contrato devuelve 7 y la app repite 7.
        val case = case("contribution-on")
        val price = 42_000_000L
        fake.simulateReturns("pay_merchant", amount(7L))
        assertEquals(
            RaizResult.Success(PaymentQuote(MERCHANT, price, 7L, 42_000_007L, true)),
            pool.quotePayMerchant(PAYER, MERCHANT, price, true),
        )
        // Con el interruptor apagado el contrato también manda: si devolviera 5, la app diría 5.
        fake.simulateReturns("pay_merchant", amount(5L))
        assertEquals(
            RaizResult.Success(PaymentQuote(MERCHANT, price, 5L, 42_000_005L, false)),
            pool.quotePayMerchant(PAYER, MERCHANT, price, false),
        )
        val event = eventOf(case)
        val data = (event.data as SCValXdr.Map).value!!.value
            .associate { (it.key as SCValXdr.Sym).value.value to it.`val` }.toMutableMap()
        data["contribution"] = amount(7L)
        fake.submitConfirms("pay_merchant", amount(7L), events = listOf(event.copy(data = V2Fixtures.structValue(data))))
        val paid = pool.payMerchant(FakeSigner(SIGNER), MERCHANT, price, true) as RaizResult.Success
        val confirmed = paid.data as TxOutcome.Confirmed
        assertEquals(7L, confirmed.value.returnedContribution)
        assertEquals(7L, confirmed.value.receipt!!.contribution)
    }

    @Test
    fun aPendingPaymentIsNotAnError() = runTest {
        val journal = RecordingJournal()
        fake.submitPending("pay_merchant", txHash = "cd".repeat(32))
        val result = pool.payMerchant(FakeSigner(SIGNER), MERCHANT, 42_000_000L, true, journal)
        assertEquals(RaizResult.Success(TxOutcome.Pending("cd".repeat(32))), result)
        assertEquals(listOf("signed ${"cd".repeat(32)}"), journal.entries)
    }

    @Test
    fun aConfirmedPaymentWithoutItsEventHasNoReceiptButIsConfirmed() = runTest {
        fake.submitConfirms("pay_merchant", amount(840_000L), events = emptyList())
        val result = pool.payMerchant(FakeSigner(SIGNER), MERCHANT, 42_000_000L, true)
        val expected = TxOutcome.Confirmed(PaymentResult(840_000L, null), FakeContractInvoker.TX_HASH, FakeContractInvoker.LEDGER)
        assertEquals(RaizResult.Success(expected), result)
    }

    @Test
    fun failuresGiveTheirCodes() = runTest {
        fake.simulateFails("pay_merchant", 10L, contractId = ASSET)
        assertEquals(RaizErrorCode.INSUFFICIENT_BALANCE, (pool.quotePayMerchant(PAYER, MERCHANT, 1L, true) as RaizResult.Error).code)
        fake.simulateFails("pay_merchant", 13L, contractId = ASSET)
        assertEquals(RaizErrorCode.NO_TRUSTLINE, (pool.quotePayMerchant(PAYER, MERCHANT, 1L, true) as RaizResult.Error).code)
        fake.submitFails("pay_merchant", 104L, contractId = POOL)
        val error = pool.payMerchant(FakeSigner(SIGNER), MERCHANT, 1L, true) as RaizResult.Error
        assertEquals(RaizErrorCode.MERCHANT_NOT_FOUND, error.code)
        // El mensaje es la etiqueta de la operación: ningún texto del host llega al resultado.
        assertEquals("pool.pay_merchant", error.message)
    }

    @Test
    fun aPriceThatIsNotPositiveOrATotalThatOverflowsIsAnInvalidAmount() = runTest {
        assertEquals(RaizErrorCode.INVALID_AMOUNT, (pool.quotePayMerchant(PAYER, MERCHANT, 0L, true) as RaizResult.Error).code)
        assertEquals(RaizErrorCode.INVALID_AMOUNT, (pool.payMerchant(FakeSigner(SIGNER), MERCHANT, -1L, true) as RaizResult.Error).code)
        assertTrue("sin llamadas con un precio no válido", fake.records.isEmpty())
        fake.simulateReturns("pay_merchant", amount(1L))
        assertEquals(RaizErrorCode.INVALID_AMOUNT, (pool.quotePayMerchant(PAYER, MERCHANT, Long.MAX_VALUE, true) as RaizResult.Error).code)
    }

    /**
     * La puerta falsa aplica la precondición de la real: el pagador `C…` del vector (una wallet
     * passkey) no firma transacciones. Aunque haya una confirmación cargada, el pago no sale y la
     * persona ve `UNAUTHORIZED`. Un `C…` paga por el kit de smart accounts (SmartAccountPaymentTest).
     */
    @Test
    fun aContractSignerIsRefusedAtTheGateLikeTheRealOne() = runTest {
        fake.submitConfirms("pay_merchant", amount(840_000L))
        val signer = FakeSigner(PAYER)
        val result = pool.payMerchant(signer, MERCHANT, 42_000_000L, true)
        assertEquals(RaizResult.Error(RaizErrorCode.UNAUTHORIZED, "pool.pay_merchant"), result)
        assertTrue("nada se envió", fake.calls.isEmpty())
        val refused = fake.records.single() as FakeContractInvoker.Refused
        assertEquals(PAYER, refused.signer)
        assertEquals("pay_merchant", refused.call.function)
        assertEquals(0, signer.signatures)
    }

    private class RecordingJournal : TxJournal {
        val entries = mutableListOf<String>()

        override suspend fun signed(txHash: String, validUntilSec: Long, sequence: Long) {
            entries += "signed $txHash"
        }

        override suspend fun settled(txHash: String) {
            entries += "settled $txHash"
        }
    }
}
