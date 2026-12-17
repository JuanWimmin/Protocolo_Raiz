package com.raiz.app.data.chain

import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.model.v2.Execution
import com.raiz.app.data.model.v2.ExecutionV2Event
import com.raiz.app.data.stellar.TxJournal
import com.soneso.stellar.sdk.xdr.SCValXdr
import javax.inject.Inject
import javax.inject.Singleton

/** Cliente del contrato Treasury v2: ejecución de propuestas aprobadas y su registro. */
@Singleton
class TreasuryClient @Inject constructor(
    invoker: ContractInvoker,
    deployments: DeploymentsV2Source,
) {
    private val calls = ChainCalls(invoker, deployments)

    /** Ejecuta una propuesta aprobada; cualquiera puede pedirlo (quien firma paga la comisión). */
    suspend fun executeProposal(signer: TxSigner, proposalId: Long, journal: TxJournal? = null): RaizResult<TxOutcome<Unit>> =
        calls.submit(
            "treasury.execute_proposal",
            signer,
            journal,
            { EXECUTE_PROPOSAL.call(it.contracts.treasury.id, ScWrite.u64(proposalId)) },
        ) { confirmed, _ -> ScRead.void(confirmed.value.returnValue, "execute_proposal") }

    /** Ejecuta una propuesta aprobada desde una wallet passkey (C5): el kit firma y paga la comisión. */
    suspend fun executeProposal(account: SmartAccountCaller, proposalId: Long): RaizResult<TxOutcome<Unit>> =
        calls.submitThrough(
            "treasury.execute_proposal",
            account,
            { EXECUTE_PROPOSAL.call(it.contracts.treasury.id, ScWrite.u64(proposalId)) },
        ) { confirmed, _ -> ScRead.void(confirmed.value.returnValue, "execute_proposal") }

    suspend fun getExecutionLog(territoryId: String): RaizResult<List<Execution>> =
        calls.read(
            "treasury.get_execution_log",
            { GET_EXECUTION_LOG.call(it.contracts.treasury.id, ScWrite.bytes32(territoryId)) },
        ) { value -> ScRead.vec(value, "get_execution_log").map(::decodeExecution) }

    /** Una ejecución por su número; `null` si no existe. */
    suspend fun getExecution(executionId: Long): RaizResult<Execution?> =
        calls.read("treasury.get_execution", { GET_EXECUTION.call(it.contracts.treasury.id, ScWrite.u64(executionId)) }) { value ->
            ScRead.option(value)?.let(::decodeExecution)
        }

    suspend fun getExecutionCount(territoryId: String): RaizResult<Long> =
        calls.read("treasury.get_execution_count", { GET_EXECUTION_COUNT.call(it.contracts.treasury.id, ScWrite.bytes32(territoryId)) }) {
            ScRead.u64(it, "get_execution_count")
        }

    /** Los eventos `execution_v2` del territorio, desde [fromLedger] (o desde el inicio de la retención). */
    suspend fun executionEvents(territoryId: String, fromLedger: Long? = null): RaizResult<EventSweep<ExecutionV2Event>> =
        calls.events(
            "treasury.execution_v2",
            {
                EventQuery(
                    contractId = it.contracts.treasury.id,
                    topics = listOf(ScWrite.symbol(EXECUTION_V2.prefix), ScWrite.bytes32(territoryId)),
                    startLedger = fromLedger,
                )
            },
        ) { event, deployments ->
            val execution = decodeExecutionEvent(event, deployments.contracts.treasury.id)
            if (execution.territoryId != territoryId.lowercase()) {
                throw ScParseException("execution_v2 de otro territorio: ${execution.territoryId}")
            }
            execution
        }

    companion object {
        private val BYTES32 = ScType.BytesN(32)

        val EXECUTE_PROPOSAL = FunctionSpec("execute_proposal", listOf(Param("proposal_id", ScType.U64)), ScType.Void, fallible = true)
        val GET_EXECUTION = FunctionSpec(
            "get_execution",
            listOf(Param("execution_id", ScType.U64)),
            ScType.Option(ScType.Udt("Execution")),
            fallible = false,
        )
        val GET_EXECUTION_COUNT = FunctionSpec("get_execution_count", listOf(Param("territory_id", BYTES32)), ScType.U64, fallible = false)
        val GET_EXECUTION_LOG = FunctionSpec(
            "get_execution_log",
            listOf(Param("territory_id", BYTES32)),
            ScType.Vec(ScType.Udt("Execution")),
            fallible = false,
        )

        /** Las funciones del Treasury que esta app invoca. */
        val FUNCTIONS = listOf(EXECUTE_PROPOSAL, GET_EXECUTION, GET_EXECUTION_COUNT, GET_EXECUTION_LOG)

        val EXECUTION = StructSpec(
            "Execution",
            listOf(
                Param("amount", ScType.I128),
                Param("executed_at", ScType.U64),
                Param("proposal_id", ScType.U64),
                Param("recipient", ScType.Address),
                Param("ref_hash", BYTES32),
                Param("territory_id", BYTES32),
            ),
        )
        val STRUCTS = listOf(EXECUTION)

        val EXECUTION_V2 = EventSpec(
            name = "ExecutionV2",
            prefix = "execution_v2",
            topics = listOf(Param("territory", BYTES32)),
            data = listOf(Param("proposal_id", ScType.U64), Param("amount", ScType.I128), Param("recipient", ScType.Address)),
        )
        val EVENTS = listOf(EXECUTION_V2)

        internal fun decodeExecution(value: SCValXdr): Execution {
            val f = EXECUTION.read(value)
            return Execution(
                proposalId = ScRead.u64(f["proposal_id"], f.label("proposal_id")),
                territoryId = ScRead.bytes32(f["territory_id"], f.label("territory_id")),
                amount = ScRead.amount(f["amount"], f.label("amount")),
                recipient = ScRead.address(f["recipient"], f.label("recipient")),
                executedAt = ScRead.u64(f["executed_at"], f.label("executed_at")),
                refHash = ScRead.bytes32(f["ref_hash"], f.label("ref_hash")),
            )
        }

        /** Un `execution_v2` emitido por [treasuryId], con su forma exacta. */
        internal fun decodeExecutionEvent(event: ContractEvent, treasuryId: String): ExecutionV2Event {
            val f = EXECUTION_V2.read(event, treasuryId)
            return ExecutionV2Event(
                territoryId = ScRead.bytes32(f["territory"], f.label("territory")),
                proposalId = ScRead.u64(f["proposal_id"], f.label("proposal_id")),
                amount = ScRead.amount(f["amount"], f.label("amount")),
                recipient = ScRead.address(f["recipient"], f.label("recipient")),
            )
        }
    }
}
