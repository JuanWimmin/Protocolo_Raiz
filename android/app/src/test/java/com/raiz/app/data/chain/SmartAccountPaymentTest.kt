package com.raiz.app.data.chain

import com.ionspin.kotlin.bignum.integer.BigInteger
import com.raiz.app.data.chain.FakeContractInvoker.Companion.LEDGER
import com.raiz.app.data.chain.FakeContractInvoker.Companion.TX_HASH
import com.raiz.app.data.chain.V2Fixtures.ASSET
import com.raiz.app.data.chain.V2Fixtures.MERCHANT
import com.raiz.app.data.chain.V2Fixtures.PAYER
import com.raiz.app.data.chain.V2Fixtures.POOL
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.model.v2.PaymentResult
import com.soneso.stellar.sdk.scval.Scv
import com.soneso.stellar.sdk.xdr.SCValXdr
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * C2: el pago de una wallet passkey. El kit de smart accounts (aquí su costura,
 * [FakeSmartAccountCaller]) recibe la invocación de D-20 con el smart account `C…` como `payer`;
 * después la app lee la transacción por su hash ([ContractInvoker.transaction]) y de ella salen el
 * aporte devuelto y el recibo, como en el pago de una cuenta `G…`. Si no se puede leer, decide lo que
 * vio el kit, y nunca se repite.
 */
class SmartAccountPaymentTest {
    private val fake = FakeContractInvoker()
    private val pool = PoolClient(fake, V2Fixtures.source)
    private val kit = FakeSmartAccountCaller(PAYER)

    private fun amount(value: Long): SCValXdr = Scv.toInt128(BigInteger.fromLong(value))

    private suspend fun pay() = pool.payMerchant(kit, MERCHANT, 42_000_000L, true)

    @Test
    fun theThreeStatesGoThroughTheKitAsTheVectorAndTheReceiptIsReadByHash() = runTest {
        for (name in listOf("contribution-on", "contribution-off", "rounds-to-zero")) {
            val case = PaymentVectors.case(name)
            val kit = FakeSmartAccountCaller(PAYER)
            fake.records.clear()
            fake.transactionConfirms(PaymentVectors.returnedXdr(case), listOf(PaymentVectors.eventOf(case)))

            val paid = pool.payMerchant(kit, MERCHANT, PaymentVectors.price(case), PaymentVectors.contribute(case))

            val result = PaymentResult(PaymentVectors.returned(case), PaymentVectors.receipt(case, TX_HASH, LEDGER))
            assertEquals(name, RaizResult.Success(TxOutcome.Confirmed(result, TX_HASH, LEDGER)), paid)
            // Al kit le llega la invocación del vector tal cual: el pagador es el C… de la wallet.
            PaymentVectors.assertSentAsVector(kit.calls.single(), case)
            // La puerta solo lee la transacción por su hash: no simula, no firma, no envía.
            assertEquals(name, listOf<FakeContractInvoker.Record>(FakeContractInvoker.TransactionRead(TX_HASH)), fake.records)
        }
    }

    @Test
    fun aConfirmedTransactionWithoutItsEventHasNoReceiptButIsConfirmed() = runTest {
        fake.transactionConfirms(amount(840_000L), events = emptyList())
        assertEquals(RaizResult.Success(TxOutcome.Confirmed(PaymentResult(840_000L, null), TX_HASH, LEDGER)), pay())
    }

    @Test
    fun aTransactionWhoseValueCannotBeReadIsConfirmedUnreadable() = runTest {
        // El contrato devolvió algo que no es un i128: el pago entró y su valor no se puede leer.
        fake.transactionConfirms(Scv.toBoolean(true))
        assertEquals(RaizResult.Success(TxOutcome.ConfirmedUnreadable(TX_HASH, LEDGER)), pay())
        // La puerta la leyó, pero no pudo leer su ledger, su valor o sus eventos.
        fake.onTransaction = { ChainResult.Ok(TxOutcome.ConfirmedUnreadable(it, LEDGER)) }
        assertEquals(RaizResult.Success(TxOutcome.ConfirmedUnreadable(TX_HASH, LEDGER)), pay())
    }

    /**
     * Si la transacción no se puede leer (el RPC no la conoce o no contesta), manda lo que vio el kit:
     * aplicada es un pago hecho sin recibo; sin veredicto, pendiente; fallida, un error sin código.
     */
    @Test
    fun whenTheTransactionCannotBeReadWhatTheKitSawDecides() = runTest {
        val unread = listOf<(String) -> ChainResult<TxOutcome<SubmittedCall>>>(
            { ChainResult.Ok(TxOutcome.Pending(it)) },
            { ChainResult.Failed(ChainFailure.Network("sin respuesta")) },
            { ChainResult.Failed(ChainFailure.Malformed("respuesta con otra forma")) },
        )
        for (answer in unread) {
            fake.onTransaction = answer
            kit.answer = { SmartAccountSubmission.Applied(TX_HASH, LEDGER) }
            assertEquals(RaizResult.Success(TxOutcome.ConfirmedUnreadable(TX_HASH, LEDGER)), pay())
            kit.answer = { SmartAccountSubmission.Unconfirmed(TX_HASH) }
            assertEquals(RaizResult.Success(TxOutcome.Pending(TX_HASH)), pay())
            kit.answer = { SmartAccountSubmission.FailedOnChain(TX_HASH) }
            assertEquals(RaizResult.Error(RaizErrorCode.UNKNOWN, "pool.pay_merchant"), pay())
        }
        assertEquals("una llamada al kit por pago, sin repetir", 9, kit.calls.size)
        assertEquals(9, fake.records.size)
    }

    @Test
    fun aFailedTransactionGivesTheCodeOfItsContract() = runTest {
        kit.answer = { SmartAccountSubmission.FailedOnChain(TX_HASH) }
        fake.onTransaction = { ChainResult.Failed(FakeContractInvoker.contractError(10L, ASSET)) }
        assertEquals(RaizResult.Error(RaizErrorCode.INSUFFICIENT_BALANCE, "pool.pay_merchant"), pay())
        fake.onTransaction = { ChainResult.Failed(FakeContractInvoker.contractError(104L, POOL)) }
        assertEquals(RaizResult.Error(RaizErrorCode.MERCHANT_NOT_FOUND, "pool.pay_merchant"), pay())
    }

    @Test
    fun whatTheKitRefusesOrCannotTellIsACodeAndNothingIsRead() = runTest {
        kit.answer = { SmartAccountSubmission.Failed(ChainFailure.Host("Auth", "la passkey no firmó")) }
        assertEquals(RaizResult.Error(RaizErrorCode.UNAUTHORIZED, "pool.pay_merchant"), pay())
        kit.answer = { SmartAccountSubmission.Failed(ChainFailure.Rejected("la red no la aceptó")) }
        assertEquals(RaizResult.Error(RaizErrorCode.UNKNOWN, "pool.pay_merchant"), pay())
        kit.answer = { SmartAccountSubmission.Failed(ChainFailure.Cancelled("la persona canceló la passkey")) }
        assertEquals(RaizResult.Error(RaizErrorCode.PASSKEY_CANCELLED, "pool.pay_merchant"), pay())
        // Sin hash no hay con qué comprobarla: NETWORK_ERROR, cuyo texto pide comprobar antes de repetir.
        kit.answer = { SmartAccountSubmission.Unknown("el kit falló sin hash") }
        assertEquals(RaizResult.Error(RaizErrorCode.NETWORK_ERROR, "pool.pay_merchant"), pay())
        assertTrue("sin hash no se lee nada", fake.records.isEmpty())
    }

    @Test
    fun withoutADeploymentOrWithAPriceThatIsNotPositiveTheKitIsNotCalled() = runTest {
        val missing = DeploymentsV2Source { RaizResult.Error(RaizErrorCode.NOT_FOUND, DeploymentsV2Loader.NO_DEPLOYMENT) }
        assertEquals(
            RaizResult.Error(RaizErrorCode.NOT_FOUND, DeploymentsV2Loader.NO_DEPLOYMENT),
            PoolClient(fake, missing).payMerchant(kit, MERCHANT, 42_000_000L, true),
        )
        assertEquals(RaizErrorCode.INVALID_AMOUNT, (pool.payMerchant(kit, MERCHANT, 0L, true) as RaizResult.Error).code)
        assertEquals(RaizErrorCode.INVALID_AMOUNT, (pool.payMerchant(kit, MERCHANT, -1L, true) as RaizResult.Error).code)
        assertTrue(kit.calls.isEmpty())
        assertTrue(fake.records.isEmpty())
    }
}
