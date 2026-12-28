package com.raiz.app.ui.dashboard

import com.raiz.app.data.chain.AtLedger
import com.raiz.app.data.chain.ChainResult
import com.raiz.app.data.chain.ContractCall
import com.raiz.app.data.chain.ContractEvent
import com.raiz.app.data.chain.ContractInvoker
import com.raiz.app.data.chain.EventQuery
import com.raiz.app.data.chain.EventSweep
import com.raiz.app.data.chain.FakeContractInvoker
import com.raiz.app.data.chain.LedgerEvent
import com.raiz.app.data.chain.ScWrite
import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.chain.V2Fixtures.GOVERNANCE
import com.raiz.app.data.chain.V2Fixtures.TERRITORY
import com.raiz.app.data.chain.V2Fixtures.TREASURY
import com.raiz.app.data.chain.argXdr
import com.raiz.app.data.local.ExecutionHashes
import com.soneso.stellar.sdk.scval.Scv
import com.soneso.stellar.sdk.xdr.SCValXdr
import com.soneso.stellar.sdk.xdr.toXdrBase64
import kotlinx.coroutines.CompletableDeferred

/** La hora de los tests del panel, en segundos Unix. */
const val NOW = 10_000_000L
const val DAY = 24 * 3_600L

/** Un segundo territorio registrado en el Pool, además del de los vectores. */
val OTHER_TERRITORY = "a1".repeat(32)

/** El almacén de hashes, en memoria. */
class FakeExecutionHashes(
    private val stored: MutableMap<Long, String> = mutableMapOf(),
    private val archived: Map<Long, String> = emptyMap(),
) : ExecutionHashes {
    /** Lo que se guardó: contrato Treasury, propuesta y hash. */
    val saved = mutableListOf<Triple<String, Long, String>>()

    override fun save(treasuryId: String, proposalId: Long, txHash: String) {
        saved += Triple(treasuryId, proposalId, txHash)
        stored[proposalId] = txHash
    }

    override fun all(treasuryId: String): Map<Long, String> = if (treasuryId == TREASURY) stored.toMap() else emptyMap()

    override fun archive(treasuryId: String): Map<Long, String> = if (treasuryId == TREASURY) archived else emptyMap()
}

/** La puerta falsa con una compuerta: lo que digan [holdsCall] y [holdsEvents] espera a que se abra [gate]. */
class GatedInvoker(private val inner: FakeContractInvoker) : ContractInvoker by inner {
    val gate = CompletableDeferred<Unit>()
    var holdsCall: (ContractCall) -> Boolean = { false }
    var holdsEvents: (EventQuery) -> Boolean = { false }

    override suspend fun simulate(call: ContractCall): ChainResult<AtLedger<SCValXdr>> {
        if (holdsCall(call)) gate.await()
        return inner.simulate(call)
    }

    override suspend fun events(query: EventQuery): ChainResult<EventSweep<ContractEvent>> {
        if (holdsEvents(query)) gate.await()
        return inner.events(query)
    }
}

/** El argumento del territorio de la llamada es [territoryId]. */
fun ContractCall.isFor(territoryId: String): Boolean {
    val name = if (function == "get_territory") "id" else "territory_id"
    return argXdr(name) == ScWrite.bytes32(territoryId).toXdrBase64()
}

/** Las formas de v2 que lee el panel, con valores distintos entre sí para que no se confundan. */
object DashboardFixtures {
    fun territory(
        id: String = TERRITORY,
        name: String = "La Candelaria",
        payments: Long = 12L,
        poolBalance: Long = 111L,
        totalCollected: Long = 20_000_000L,
    ): SCValXdr = V2Fixtures.structValue(
        mapOf(
            "id" to ScWrite.bytes32(id),
            "name" to Scv.toString(name),
            "payment_count" to ScWrite.u64(payments),
            "pool_balance" to ScWrite.i128(poolBalance),
            "total_collected" to ScWrite.i128(totalCollected),
        ),
    )

    fun merchant(address: String, territory: String = TERRITORY): SCValXdr = V2Fixtures.structValue(
        mapOf(
            "address" to ScWrite.address(address),
            "category" to Scv.toSymbol("cafe"),
            "consent" to Scv.toBytes(ByteArray(32) { 1 }),
            "lat_e3" to Scv.toInt32(4_598),
            "lng_e3" to Scv.toInt32(-74_076),
            "name" to Scv.toString("Tienda"),
            "registered_at" to ScWrite.u64(42L),
            "territory_id" to ScWrite.bytes32(territory),
        ),
    )

    /** Una fila del registro del Treasury. Su `ref_hash` es una referencia del contrato, no una transacción. */
    fun execution(proposalId: Long, executedAt: Long, amount: Long = 2_000_000L, territory: String = TERRITORY): SCValXdr =
        V2Fixtures.structValue(
            mapOf(
                "amount" to ScWrite.i128(amount),
                "executed_at" to ScWrite.u64(executedAt),
                "proposal_id" to ScWrite.u64(proposalId),
                "recipient" to ScWrite.address(V2Fixtures.SIGNER),
                "ref_hash" to ScWrite.bytes32(refHash(proposalId)),
                "territory_id" to ScWrite.bytes32(territory),
            ),
        )

    fun refHash(proposalId: Long): String = "e${proposalId % 10}".repeat(32)

    fun txHash(proposalId: Long): String = "f${proposalId % 10}".repeat(32)

    fun executionEvent(proposalId: Long, amount: Long = 2_000_000L): LedgerEvent<ContractEvent> = event(
        ContractEvent(
            contractId = TREASURY,
            topics = listOf(Scv.toSymbol("execution_v2"), ScWrite.bytes32(TERRITORY)),
            data = V2Fixtures.structValue(
                mapOf(
                    "proposal_id" to ScWrite.u64(proposalId),
                    "amount" to ScWrite.i128(amount),
                    "recipient" to ScWrite.address(V2Fixtures.SIGNER),
                ),
            ),
        ),
        txHash(proposalId),
    )

    fun talliedEvent(proposalId: Long, status: String): LedgerEvent<ContractEvent> = event(
        ContractEvent(
            contractId = GOVERNANCE,
            topics = listOf(Scv.toSymbol("proposal_tallied"), ScWrite.bytes32(TERRITORY)),
            data = V2Fixtures.structValue(
                mapOf(
                    "proposal_id" to ScWrite.u64(proposalId),
                    "status" to Scv.toVec(listOf(Scv.toSymbol(status))),
                ),
            ),
        ),
        "d${proposalId % 10}".repeat(32),
    )

    private fun event(value: ContractEvent, txHash: String) =
        LedgerEvent(value, id = "evento-$txHash", txHash = txHash, ledger = 100L, ledgerClosedAt = "2026-12-16T00:00:00Z")
}
