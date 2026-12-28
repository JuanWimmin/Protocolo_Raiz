package com.raiz.app.data.pocket

import com.raiz.app.data.chain.ChainFailure
import com.raiz.app.data.chain.ChainResult
import com.raiz.app.data.chain.ContractEvent
import com.raiz.app.data.chain.EventSweep
import com.raiz.app.data.chain.FakeContractInvoker
import com.raiz.app.data.chain.PocketClient
import com.raiz.app.data.chain.ScWrite
import com.raiz.app.data.chain.SubmittedCall
import com.raiz.app.data.chain.TxOutcome
import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.pocket.Envelopes.event
import com.raiz.app.data.pocket.Envelopes.first
import com.raiz.app.data.pocket.Envelopes.onLedger
import com.raiz.app.data.pocket.Envelopes.second
import com.raiz.app.data.pocket.Envelopes.status
import com.raiz.app.data.pocket.PocketFixtures.statusAfter
import com.raiz.app.data.pocket.Settlement.Collected
import com.raiz.app.data.pocket.Settlement.Paid
import com.raiz.app.data.pocket.Settlement.Void
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** Un sobre está cobrado cuando lo dicen dos lecturas de la red: el bolsillo y la transacción. Nada más vale. */
class EnvelopeTrackerTest {
    private val chain = FakeContractInvoker()
    private val pocket = PocketClient(chain, V2Fixtures.source, PocketFixtures.source)
    private val tracker = EnvelopeTracker(OnlineReader(pocket, PocketFixtures.source), pocket, PocketFixtures.source)
    private val redeemUntil = first.receipt.redeemUntil

    private suspend fun look(txHash: String? = null): RaizResult<Settlement?> = tracker.look(first, txHash)

    private fun transaction(hash: String, vararg events: ContractEvent, ledger: Long = 7) {
        val before = chain.onTransaction
        chain.onTransaction = { asked ->
            if (asked == hash) {
                ChainResult.Ok(TxOutcome.Confirmed(SubmittedCall(ScWrite.i128(1), events.toList()), hash, ledger))
            } else {
                before?.invoke(asked) ?: ChainResult.Ok(TxOutcome.Pending(asked))
            }
        }
    }

    /** [TM-PKT-74] */
    @Test
    fun `sin el pago en el contrato no hay cobro, aunque la transaccion exista`() = runTest {
        chain.simulateReturns("status", status())
        transaction(TX, event(first, 3))
        assertEquals(RaizResult.Success(null), look(TX))
        chain.simulateReturns("status", status(second))
        assertEquals("se cobró otra llave", RaizResult.Success(null), look(TX))
    }

    @Test
    fun `cobrado lleva la transaccion, el ledger y el aporte que dice la red`() = runTest {
        chain.simulateReturns("status", status(first))
        transaction(TX, event(first, contribution = 3), ledger = 42)
        assertEquals(RaizResult.Success(Collected(TX, ledger = 42, contribution = 3)), look(TX))
        assertEquals("con el hash no se buscan eventos", 0, chain.records.count { it is FakeContractInvoker.EventsRead })
    }

    @Test
    fun `sin hash, o con uno que no es, se busca por los eventos`() = runTest {
        chain.simulateReturns("status", status(first))
        transaction(TX, event(first, 3))
        transaction(OTHER_TX, event(second, 0))
        chain.eventsReturn(listOf(onLedger(event(second, 0), OTHER_TX, 6), onLedger(event(first, 3), TX, 7)))
        for (hint in listOf(null, OTHER_TX, "ef".repeat(32))) {
            assertEquals("$hint", RaizResult.Success(Collected(TX, ledger = 7, contribution = 3)), look(hint))
        }
        val query = chain.records.filterIsInstance<FakeContractInvoker.EventsRead>().first().query
        assertEquals("lo más pronto que se pudo abrir", first.receipt.validUntil - 120_960, query.startLedger)
    }

    /** Con señal nadie comprueba el recibo. El dinero llegaría igual, pero sin poder enseñar con qué transacción. */
    @Test
    fun `un recibo inventado no esconde la transaccion`() = runTest {
        val invented = first.copy(receipt = first.receipt.copy(observedLedger = Long.MAX_VALUE, validUntil = 0, redeemUntil = 0))
        chain.simulateReturns("status", status(first))
        chain.onEvents = { query ->
            val events = listOf(onLedger(event(first, 3), TX, 7)).filter { (query.startLedger ?: 0) <= first.receipt.validUntil }
            ChainResult.Ok(EventSweep(events, latestLedger = redeemUntil, complete = true))
        }
        chain.onTransaction = { ChainResult.Ok(TxOutcome.Pending(it)) }
        assertEquals("aún no se ve, y no se da por perdida", RaizResult.Success(Paid(lost = false)), tracker.look(invented, null))
        transaction(TX, event(first, 3))
        assertEquals(RaizResult.Success(Collected(TX, ledger = 7, contribution = 3)), tracker.look(invented, null))
    }

    /** El evento lo da un servidor, y la transacción quizá otro que aún no la tiene. */
    @Test
    fun `un evento sin su transaccion confirmada no basta`() = runTest {
        chain.simulateReturns("status", status(first))
        chain.eventsReturn(listOf(onLedger(event(first, 3), TX, 7)))
        chain.onTransaction = { ChainResult.Ok(TxOutcome.Pending(it)) }
        assertEquals(RaizResult.Success(Paid(lost = false)), look())
        chain.onTransaction = { ChainResult.Failed(ChainFailure.Network("sin red")) }
        assertEquals(RaizResult.Success(Paid(lost = false)), look())
    }

    /** Los servidores guardan los eventos unos 7 días. Hasta que no pasen todos los del plazo, puede aparecer. */
    @Test
    fun `solo se da por perdido cuando la red ya no guarda nada de su plazo`() = runTest {
        chain.simulateReturns("status", status(first))
        chain.eventsReturn(emptyList(), latestLedger = redeemUntil + 120_960)
        assertEquals(RaizResult.Success(Paid(lost = false)), look())
        val invented = first.copy(receipt = first.receipt.copy(redeemUntil = 0))
        assertEquals("el plazo es el de la red, y no el del recibo", RaizResult.Success(Paid(lost = false)), tracker.look(invented, null))
        chain.eventsReturn(emptyList(), latestLedger = redeemUntil + 120_961)
        assertEquals(RaizResult.Success(Paid(lost = true)), look())
        chain.onEvents = { ChainResult.Failed(ChainFailure.Network("sin red")) }
        assertEquals("sin haber mirado no se sabe", RaizResult.Success(Paid(lost = false)), look())
    }

    @Test
    fun `lo que ya no se puede cobrar lleva su motivo`() = runTest {
        chain.simulateReturns("status", status())
        chain.ledger = redeemUntil
        assertEquals(RaizResult.Success(Void(OnlineCheck.Reason.EXPIRED)), look())
        chain.simulateReturns("status", statusAfter("refund"))
        assertEquals(RaizResult.Success(Void(OnlineCheck.Reason.REFUNDED)), tracker.look(second, null))
        val other = first.copy(envelope = first.envelope.copy(amount = 1))
        assertEquals("esa firma es de otro monto", RaizResult.Success(Void(OnlineCheck.Reason.SIGNATURE)), tracker.look(other, null))
    }

    @Test
    fun `sin respuesta, o de otro contrato, no se sabe nada`() = runTest {
        chain.onSimulate("status") { ChainResult.Failed(ChainFailure.Network("sin red")) }
        assertEquals(RaizErrorCode.NETWORK_ERROR, (look(TX) as RaizResult.Error).code)
        chain.simulateFails("status", 601, PocketFixtures.POCKET)
        assertEquals("puede que aún no se vea", RaizErrorCode.POCKET_NOT_FOUND, (look(TX) as RaizResult.Error).code)
        val foreign = tracker.look(first.copy(contract = V2Fixtures.POOL), null)
        assertEquals(RaizErrorCode.OFFLINE_PAYMENTS_OFF, (foreign as RaizResult.Error).code)
    }

    private companion object {
        val TX = "ab".repeat(32)
        val OTHER_TX = "cd".repeat(32)
    }
}
