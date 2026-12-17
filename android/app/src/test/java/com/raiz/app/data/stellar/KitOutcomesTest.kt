package com.raiz.app.data.stellar

import com.raiz.app.data.chain.ChainFailure
import com.raiz.app.data.chain.SmartAccountSubmission
import com.soneso.stellar.sdk.smartaccount.core.IndexerException
import com.soneso.stellar.sdk.smartaccount.core.SessionException
import com.soneso.stellar.sdk.smartaccount.core.TransactionException
import com.soneso.stellar.sdk.smartaccount.core.ValidationException
import com.soneso.stellar.sdk.smartaccount.core.WalletException
import com.soneso.stellar.sdk.smartaccount.core.WebAuthnException
import com.soneso.stellar.sdk.smartaccount.oz.TransactionResult
import com.soneso.stellar.sdk.xdr.Int64Xdr
import com.soneso.stellar.sdk.xdr.TransactionResultCodeXdr
import com.soneso.stellar.sdk.xdr.TransactionResultExtXdr
import com.soneso.stellar.sdk.xdr.TransactionResultResultXdr
import com.soneso.stellar.sdk.xdr.TransactionResultXdr
import com.soneso.stellar.sdk.xdr.toXdrBase64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * C2: lo que devuelve o lanza el kit de smart accounts (Soneso 1.6.0, `OZTransactionOperations
 * .contractCall`), con sus tipos de verdad, como lo ve el pago. Lo que el kit hace en cada caso se
 * comprobó en su bytecode: con `SUCCESS` devuelve el hash y el ledger; con `FAILED`, el hash, el ledger
 * y el resultado en XDR; sin veredicto tras sus sondeos, el hash sin ledger; si la red rechaza el
 * envío, el hash sin ledger y el resultado de la red en XDR; si el envío no da hash, lanza.
 */
class KitOutcomesTest {
    private val hash = "ab".repeat(32)

    private val badSeq = TransactionResultXdr(
        feeCharged = Int64Xdr(100L),
        result = TransactionResultResultXdr.Void(TransactionResultCodeXdr.txBAD_SEQ),
        ext = TransactionResultExtXdr.Void,
    ).toXdrBase64()

    @Test
    fun whatTheKitReturnsSaysWhatHappenedToTheTransaction() {
        assertEquals(SmartAccountSubmission.Applied(hash, 7L), KitOutcomes.of(TransactionResult(true, hash, 7u, null)))
        assertEquals(SmartAccountSubmission.FailedOnChain(hash), KitOutcomes.of(TransactionResult(false, hash, 7u, badSeq)))
        assertEquals(
            SmartAccountSubmission.Unconfirmed(hash),
            KitOutcomes.of(TransactionResult(false, hash, null, "Transaction not confirmed after 30 polling attempts")),
        )
        // La red rechazó el envío: no entró ni puede entrar.
        val rejected = KitOutcomes.of(TransactionResult(false, hash, null, badSeq))
        assertTrue("$rejected", rejected is SmartAccountSubmission.Failed && rejected.failure is ChainFailure.Rejected)
        assertTrue("$rejected", "txBAD_SEQ" in (rejected as SmartAccountSubmission.Failed).failure.diagnostic)
    }

    @Test
    fun withoutAValidHashNothingCanBeCheckedAndItIsUnknown() {
        for (result in listOf(
            TransactionResult(false, null, null, "Relayer submission failed"),
            TransactionResult(false, "", null, "Network is congested. Try again later."),
            TransactionResult(true, "not-a-hash", 7u, null),
        )) {
            assertTrue("$result", KitOutcomes.of(result) is SmartAccountSubmission.Unknown)
        }
    }

    @Test
    fun whatTheKitThrowsBeforeSendingIsAFailureWithItsKind() {
        fun failureOf(e: Exception): ChainFailure {
            val outcome = KitOutcomes.thrown(e)
            return (outcome as? SmartAccountSubmission.Failed)?.failure ?: throw AssertionError("$e: $outcome")
        }
        // La persona canceló la passkey: no se envió nada.
        assertTrue(failureOf(WebAuthnException.Cancelled()) is ChainFailure.Cancelled)
        assertAuth(failureOf(WebAuthnException.AuthenticationFailed("biometría", null)))
        assertAuth(failureOf(TransactionException.SigningFailed("firma", null)))
        assertAuth(failureOf(WalletException.NotConnected()))
        assertAuth(failureOf(SessionException.Expired()))
        // La simulación del kit falló por el contrato: su número, como en la puerta de C1.
        val contract = failureOf(TransactionException.SimulationFailed("HostError: Error(Contract, #104)", null))
        assertTrue("$contract", contract is ChainFailure.Contract && contract.number == 104L)
        val simulation = failureOf(TransactionException.SimulationFailed("sin detalle", null))
        assertTrue("$simulation", simulation is ChainFailure.Host && simulation.type != "Auth")
        assertTrue(failureOf(ValidationException.InvalidInput("argumento", null)) is ChainFailure.Malformed)
        assertTrue(failureOf(IndexerException.RequestFailed("indexador", null)) is ChainFailure.Network)
    }

    @Test
    fun whatTheKitThrowsWhileSendingIsUnknown() {
        // El envío no dio hash o se agotó la espera: puede haber salido, y no hay con qué comprobarlo.
        for (e in listOf(
            TransactionException.SubmissionFailed("sin hash", null),
            TransactionException.Timeout(),
            IllegalStateException("inesperado"),
        )) {
            assertTrue("$e", KitOutcomes.thrown(e) is SmartAccountSubmission.Unknown)
        }
    }

    private fun assertAuth(failure: ChainFailure) {
        assertTrue("$failure", failure is ChainFailure.Host)
        assertEquals("Auth", (failure as ChainFailure.Host).type)
        assertFalse(failure.diagnostic.isEmpty())
    }
}
