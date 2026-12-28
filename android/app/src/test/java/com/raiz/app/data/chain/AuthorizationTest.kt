package com.raiz.app.data.chain

import com.raiz.app.data.chain.PaymentVectors.replacing
import com.raiz.app.data.chain.V2Fixtures.PAYER
import com.raiz.app.data.chain.V2Fixtures.str
import com.soneso.stellar.sdk.xdr.toXdrBase64
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** ¿Lo que la red pide firmar es lo que vio quien paga? Con las autorizaciones que grabó el contrato de verdad. */
class AuthorizationTest {
    private val kit = FakeSmartAccountCaller(PAYER)
    private val pool = PoolClient(FakeContractInvoker(), V2Fixtures.source)

    /** La llamada que hace la app al pagar lo que enseñó en ese caso. */
    private suspend fun paymentOf(name: String): ContractCall {
        kit.answer = { SmartAccountSubmission.Unknown("no hace falta enviarla") }
        pool.payMerchant(kit, PaymentVectors.quote(PaymentVectors.case(name)))
        return kit.calls.last()
    }

    @Test
    fun `lo que autoriza cada pago de los vectores es lo que se enseño, y lo de los demas no`() = runTest {
        for (case in PaymentVectors.cases) {
            val name = case.getValue("name").str()
            val payment = paymentOf(name)
            for (other in PaymentVectors.cases) {
                val same = other === case
                assertEquals("$name con ${other.getValue("name").str()}", same, payment.isAsShown(PaymentVectors.authorization(other)))
            }
        }
    }

    @Test
    fun `un stroop de diferencia, una transferencia de mas o de menos, u otro destino no son lo que se enseño`() = runTest {
        val case = PaymentVectors.case("contribution-on")
        val payment = paymentOf("contribution-on")
        val asked = PaymentVectors.authorization(case)
        val (price, contribution) = asked.subInvocations

        assertFalse(payment.isAsShown(asked.replacing(ScWrite.i128(840_000L).toXdrBase64(), ScWrite.i128(840_001L))))
        assertFalse(payment.isAsShown(asked.copy(subInvocations = listOf(price, contribution, contribution))))
        assertFalse(payment.isAsShown(asked.copy(subInvocations = listOf(price))))
        assertFalse(payment.isAsShown(asked.copy(subInvocations = listOf(contribution, price))))
        assertFalse(payment.isAsShown(asked.replacing(ScWrite.address(V2Fixtures.POOL).toXdrBase64(), ScWrite.address(RECIPIENT))))
    }

    @Test
    fun `si no se enseño nada, no hay con que comparar`() = runTest {
        val case = PaymentVectors.case("contribution-on")
        val silent = paymentOf("contribution-on").copy(shown = null)
        assertTrue(silent.isAsShown(PaymentVectors.authorization(case)))
        assertTrue(silent.isAsShown(PaymentVectors.authorization(PaymentVectors.case("contribution-off"))))
    }
}
