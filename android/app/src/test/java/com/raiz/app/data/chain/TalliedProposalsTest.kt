package com.raiz.app.data.chain

import com.raiz.app.data.chain.V2Fixtures.GOVERNANCE
import com.raiz.app.data.chain.V2Fixtures.TERRITORY
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.model.v2.ProposalStatus
import com.raiz.app.data.model.v2.ProposalTalliedEvent
import com.soneso.stellar.sdk.scval.Scv
import com.soneso.stellar.sdk.xdr.SCValXdr
import com.soneso.stellar.sdk.xdr.toXdrBase64
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * C6: las votaciones que alguien ya cerró en un territorio, leídas de los eventos `proposal_tallied` de
 * Governance v2. Es la única forma de llegar a una propuesta aprobada que cerró otra persona:
 * `list_active_proposals` solo devuelve las `Active`.
 */
class TalliedProposalsTest {
    private val fake = FakeContractInvoker()
    private val governance = GovernanceClient(fake, V2Fixtures.source)

    private fun tallied(proposalId: Long, status: String, territory: String = TERRITORY): LedgerEvent<ContractEvent> {
        val fields = mapOf<String, SCValXdr>(
            "proposal_id" to ScWrite.u64(proposalId),
            "status" to Scv.toVec(listOf(Scv.toSymbol(status))),
        )
        return LedgerEvent(
            value = ContractEvent(GOVERNANCE, listOf(Scv.toSymbol("proposal_tallied"), ScWrite.bytes32(territory)), V2Fixtures.structValue(fields)),
            id = "evento-$proposalId",
            txHash = "0$proposalId".repeat(32),
            ledger = 100L + proposalId,
            ledgerClosedAt = "2026-12-16T00:00:00Z",
        )
    }

    private fun queries() = fake.records.filterIsInstance<FakeContractInvoker.EventsRead>().map { it.query }

    @Test
    fun `pregunta a Governance por los recuentos de ese territorio desde el inicio de la retencion`() = runTest {
        fake.eventsReturn(listOf(tallied(3L, "Passed"), tallied(4L, "Rejected")), latestLedger = 900L)

        val sweep = (governance.talliedProposals(TERRITORY) as RaizResult.Success).data

        val query = queries().single()
        assertEquals(GOVERNANCE, query.contractId)
        // El territorio es el segundo tema; el primero, el nombre del evento.
        assertEquals(
            listOf(Scv.toSymbol("proposal_tallied").toXdrBase64(), ScWrite.bytes32(TERRITORY).toXdrBase64()),
            query.topics.map { it!!.toXdrBase64() },
        )
        assertNull(query.startLedger)
        assertNull(query.endLedger)

        assertEquals(
            listOf(
                ProposalTalliedEvent(TERRITORY, 3L, ProposalStatus.PASSED),
                ProposalTalliedEvent(TERRITORY, 4L, ProposalStatus.REJECTED),
            ),
            sweep.events.map { it.value },
        )
        assertEquals(listOf("03".repeat(32), "04".repeat(32)), sweep.events.map { it.txHash })
        assertEquals(listOf(103L, 104L), sweep.events.map { it.ledger })
        assertEquals(900L, sweep.latestLedger)
        assertTrue(sweep.complete)
    }

    @Test
    fun `desde un ledger dado barre solo desde ahi`() = runTest {
        fake.eventsReturn(emptyList())
        governance.talliedProposals(TERRITORY, fromLedger = 77L)
        assertEquals(77L, queries().single().startLedger)
    }

    @Test
    fun `un barrido que no cubrio todo lo dice`() = runTest {
        fake.eventsReturn(listOf(tallied(3L, "Passed")), complete = false)
        val sweep = (governance.talliedProposals(TERRITORY) as RaizResult.Success).data
        assertEquals(false, sweep.complete)
        assertEquals(listOf(3L), sweep.events.map { it.value.proposalId })
    }

    @Test
    fun `un recuento de otro territorio hace fallar el barrido`() = runTest {
        fake.eventsReturn(listOf(tallied(3L, "Passed"), tallied(9L, "Passed", territory = "a1".repeat(32))))
        val result = governance.talliedProposals(TERRITORY)
        assertEquals(RaizErrorCode.PARSE_ERROR, (result as RaizResult.Error).code)
    }

    @Test
    fun `sin red devuelve el error y no una lista vacia`() = runTest {
        fake.onEvents = { ChainResult.Failed(ChainFailure.Network("sin red")) }
        val result = governance.talliedProposals(TERRITORY)
        assertEquals(RaizErrorCode.NETWORK_ERROR, (result as RaizResult.Error).code)
    }
}
