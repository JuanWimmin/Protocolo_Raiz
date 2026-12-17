package com.raiz.app.data.chain

import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.model.v2.Credential
import com.raiz.app.data.model.v2.Proposal
import com.raiz.app.data.model.v2.ProposalStatus
import com.raiz.app.data.model.v2.ProposalTalliedEvent
import com.raiz.app.data.stellar.TxJournal
import com.soneso.stellar.sdk.xdr.SCValXdr
import javax.inject.Inject
import javax.inject.Singleton

/** Cliente del contrato Governance v2: credenciales, censo, propuestas y votos. */
@Singleton
class GovernanceClient @Inject constructor(
    invoker: ContractInvoker,
    deployments: DeploymentsV2Source,
) {
    private val calls = ChainCalls(invoker, deployments)

    suspend fun getCredential(resident: String): RaizResult<Credential> =
        calls.read("governance.get_credential", { GET_CREDENTIAL.call(it.contracts.governance.id, ScWrite.address(resident)) }, ::decodeCredential)

    /** Residentes con credencial en el territorio. */
    suspend fun getCensus(territoryId: String): RaizResult<Long> =
        calls.read("governance.get_census", { GET_CENSUS.call(it.contracts.governance.id, ScWrite.bytes32(territoryId)) }) {
            ScRead.u32(it, "get_census")
        }

    suspend fun getProposal(proposalId: Long): RaizResult<Proposal> =
        calls.read("governance.get_proposal", { GET_PROPOSAL.call(it.contracts.governance.id, ScWrite.u64(proposalId)) }, ::decodeProposal)

    suspend fun listActiveProposals(territoryId: String): RaizResult<List<Proposal>> =
        calls.read(
            "governance.list_active_proposals",
            { LIST_ACTIVE_PROPOSALS.call(it.contracts.governance.id, ScWrite.bytes32(territoryId)) },
        ) { value -> ScRead.vec(value, "list_active_proposals").map(::decodeProposal) }

    /**
     * Los eventos `proposal_tallied` del territorio, desde [fromLedger] (o desde el inicio de la
     * retención). Es la única forma de llegar a una propuesta que otra persona cerró: en cuanto deja
     * de estar `Active` sale de [listActiveProposals], y el contrato no tiene otra lista.
     */
    suspend fun talliedProposals(territoryId: String, fromLedger: Long? = null): RaizResult<EventSweep<ProposalTalliedEvent>> =
        calls.events(
            "governance.proposal_tallied",
            {
                EventQuery(
                    contractId = it.contracts.governance.id,
                    topics = listOf(ScWrite.symbol(PROPOSAL_TALLIED.prefix), ScWrite.bytes32(territoryId)),
                    startLedger = fromLedger,
                )
            },
        ) { event, deployments ->
            val tallied = decodeTalliedEvent(event, deployments.contracts.governance.id)
            if (tallied.territoryId != territoryId.lowercase()) {
                throw ScParseException("proposal_tallied de otro territorio: ${tallied.territoryId}")
            }
            tallied
        }

    /** Crea una propuesta; quien firma es el `proposer`. Confirmada, devuelve el id de la propuesta. */
    suspend fun createProposal(
        signer: TxSigner,
        territoryId: String,
        description: String,
        amount: Long,
        recipient: String,
        durationDays: Long,
        journal: TxJournal? = null,
    ): RaizResult<TxOutcome<Long>> {
        if (amount <= 0L) return RaizResult.Error(RaizErrorCode.INVALID_AMOUNT, "governance.create_proposal")
        return calls.submit(
            "governance.create_proposal",
            signer,
            journal,
            { createProposalCall(it, signer.accountId, territoryId, description, amount, recipient, durationDays) },
        ) { confirmed, _ -> ScRead.u64(confirmed.value.returnValue, "create_proposal") }
    }

    /**
     * Si [resident] ya votó [proposalId]. El contrato no tiene una lectura para esto: se simula su
     * `vote` (sin firmar ni enviar nada); `AlreadyVoted` (208) es que sí, y una simulación limpia, que
     * no. Cualquier otro error del contrato (cerrada, no residente, no elegible) se devuelve tal cual.
     */
    suspend fun hasVoted(resident: String, proposalId: Long): RaizResult<Boolean> =
        when (val simulated = calls.read("governance.vote", { voteCall(it, resident, proposalId, true) }) { ScRead.void(it, "vote") }) {
            is RaizResult.Success -> RaizResult.Success(false)
            is RaizResult.Error -> if (simulated.code == RaizErrorCode.ALREADY_VOTED) RaizResult.Success(true) else simulated
        }

    /** Crea una propuesta desde una wallet passkey (C5): el `proposer` es el smart account de [account]. */
    suspend fun createProposal(
        account: SmartAccountCaller,
        territoryId: String,
        description: String,
        amount: Long,
        recipient: String,
        durationDays: Long,
    ): RaizResult<TxOutcome<Long>> {
        if (amount <= 0L) return RaizResult.Error(RaizErrorCode.INVALID_AMOUNT, "governance.create_proposal")
        return calls.submitThrough(
            "governance.create_proposal",
            account,
            { createProposalCall(it, account.accountId, territoryId, description, amount, recipient, durationDays) },
        ) { confirmed, _ -> ScRead.u64(confirmed.value.returnValue, "create_proposal") }
    }

    /** Vota desde una wallet passkey (C5): el `resident` es el smart account de [account]. */
    suspend fun vote(account: SmartAccountCaller, proposalId: Long, support: Boolean): RaizResult<TxOutcome<Unit>> =
        calls.submitThrough("governance.vote", account, { voteCall(it, account.accountId, proposalId, support) }) { confirmed, _ ->
            ScRead.void(confirmed.value.returnValue, "vote")
        }

    /** Cierra el recuento desde una wallet passkey (C5): el kit firma y paga la comisión. */
    suspend fun tally(account: SmartAccountCaller, proposalId: Long): RaizResult<TxOutcome<ProposalStatus>> =
        calls.submitThrough("governance.tally", account, { TALLY.call(it.contracts.governance.id, ScWrite.u64(proposalId)) }) { confirmed, _ ->
            decodeStatus(confirmed.value.returnValue)
        }

    /** Vota una propuesta; quien firma es el `resident`. */
    suspend fun vote(signer: TxSigner, proposalId: Long, support: Boolean, journal: TxJournal? = null): RaizResult<TxOutcome<Unit>> =
        calls.submit(
            "governance.vote",
            signer,
            journal,
            { voteCall(it, signer.accountId, proposalId, support) },
        ) { confirmed, _ -> ScRead.void(confirmed.value.returnValue, "vote") }

    private fun createProposalCall(
        deployments: DeploymentsV2,
        proposer: String,
        territoryId: String,
        description: String,
        amount: Long,
        recipient: String,
        durationDays: Long,
    ): ContractCall = CREATE_PROPOSAL.call(
        deployments.contracts.governance.id,
        ScWrite.address(proposer),
        ScWrite.bytes32(territoryId),
        ScWrite.string(description),
        ScWrite.i128(amount),
        ScWrite.address(recipient),
        ScWrite.u32(durationDays),
    )

    private fun voteCall(deployments: DeploymentsV2, resident: String, proposalId: Long, support: Boolean): ContractCall =
        VOTE.call(deployments.contracts.governance.id, ScWrite.address(resident), ScWrite.u64(proposalId), ScWrite.bool(support))

    /** Cierra el recuento de una propuesta vencida; cualquiera puede pedirlo (quien firma paga la comisión). */
    suspend fun tally(signer: TxSigner, proposalId: Long, journal: TxJournal? = null): RaizResult<TxOutcome<ProposalStatus>> =
        calls.submit(
            "governance.tally",
            signer,
            journal,
            { TALLY.call(it.contracts.governance.id, ScWrite.u64(proposalId)) },
        ) { confirmed, _ -> decodeStatus(confirmed.value.returnValue) }

    companion object {
        private val BYTES32 = ScType.BytesN(32)

        val CREATE_PROPOSAL = FunctionSpec(
            "create_proposal",
            listOf(
                Param("proposer", ScType.Address),
                Param("territory_id", BYTES32),
                Param("description", ScType.Str),
                Param("amount", ScType.I128),
                Param("recipient", ScType.Address),
                Param("duration_days", ScType.U32),
            ),
            ScType.U64,
            fallible = true,
        )
        val GET_CENSUS = FunctionSpec("get_census", listOf(Param("territory_id", BYTES32)), ScType.U32, fallible = false)
        val GET_CREDENTIAL = FunctionSpec("get_credential", listOf(Param("resident", ScType.Address)), ScType.Udt("Credential"), fallible = true)
        val GET_PROPOSAL = FunctionSpec("get_proposal", listOf(Param("proposal_id", ScType.U64)), ScType.Udt("Proposal"), fallible = true)
        val LIST_ACTIVE_PROPOSALS = FunctionSpec(
            "list_active_proposals",
            listOf(Param("territory_id", BYTES32)),
            ScType.Vec(ScType.Udt("Proposal")),
            fallible = false,
        )
        val TALLY = FunctionSpec("tally", listOf(Param("proposal_id", ScType.U64)), ScType.Udt("ProposalStatus"), fallible = true)
        val VOTE = FunctionSpec(
            "vote",
            listOf(Param("resident", ScType.Address), Param("proposal_id", ScType.U64), Param("support", ScType.Bool)),
            ScType.Void,
            fallible = true,
        )

        /** Las funciones de Governance que esta app invoca. */
        val FUNCTIONS = listOf(CREATE_PROPOSAL, GET_CENSUS, GET_CREDENTIAL, GET_PROPOSAL, LIST_ACTIVE_PROPOSALS, TALLY, VOTE)

        val CREDENTIAL = StructSpec(
            "Credential",
            listOf(Param("issued_at", ScType.U64), Param("resident", ScType.Address), Param("territory_id", BYTES32)),
        )
        val PROPOSAL = StructSpec(
            "Proposal",
            listOf(
                Param("amount", ScType.I128),
                Param("census", ScType.U32),
                Param("closes_at", ScType.U64),
                Param("created_at", ScType.U64),
                Param("description", ScType.Str),
                Param("id", ScType.U64),
                Param("proposer", ScType.Address),
                Param("recipient", ScType.Address),
                Param("status", ScType.Udt("ProposalStatus")),
                Param("territory_id", BYTES32),
                Param("votes_against", ScType.U32),
                Param("votes_for", ScType.U32),
            ),
        )
        val STRUCTS = listOf(CREDENTIAL, PROPOSAL)

        val PROPOSAL_STATUS = UnionSpec("ProposalStatus", listOf("Active", "Passed", "Rejected", "Executed"))
        val UNIONS = listOf(PROPOSAL_STATUS)

        val PROPOSAL_TALLIED = EventSpec(
            name = "ProposalTallied",
            prefix = "proposal_tallied",
            topics = listOf(Param("territory", BYTES32)),
            data = listOf(Param("proposal_id", ScType.U64), Param("status", ScType.Udt("ProposalStatus"))),
        )
        val EVENTS = listOf(PROPOSAL_TALLIED)

        internal fun decodeCredential(value: SCValXdr): Credential {
            val f = CREDENTIAL.read(value)
            return Credential(
                resident = ScRead.address(f["resident"], f.label("resident")),
                territoryId = ScRead.bytes32(f["territory_id"], f.label("territory_id")),
                issuedAt = ScRead.u64(f["issued_at"], f.label("issued_at")),
            )
        }

        internal fun decodeStatus(value: SCValXdr): ProposalStatus = when (PROPOSAL_STATUS.read(value)) {
            "Active" -> ProposalStatus.ACTIVE
            "Passed" -> ProposalStatus.PASSED
            "Rejected" -> ProposalStatus.REJECTED
            else -> ProposalStatus.EXECUTED
        }

        internal fun decodeProposal(value: SCValXdr): Proposal {
            val f = PROPOSAL.read(value)
            return Proposal(
                id = ScRead.u64(f["id"], f.label("id")),
                territoryId = ScRead.bytes32(f["territory_id"], f.label("territory_id")),
                proposer = ScRead.address(f["proposer"], f.label("proposer")),
                description = ScRead.string(f["description"], f.label("description")),
                amount = ScRead.amount(f["amount"], f.label("amount")),
                recipient = ScRead.address(f["recipient"], f.label("recipient")),
                census = ScRead.u32(f["census"], f.label("census")),
                votesFor = ScRead.u32(f["votes_for"], f.label("votes_for")),
                votesAgainst = ScRead.u32(f["votes_against"], f.label("votes_against")),
                createdAt = ScRead.u64(f["created_at"], f.label("created_at")),
                closesAt = ScRead.u64(f["closes_at"], f.label("closes_at")),
                status = decodeStatus(f["status"]),
            )
        }

        /** Un `proposal_tallied` emitido por [governanceId], con su forma exacta. */
        internal fun decodeTalliedEvent(event: ContractEvent, governanceId: String): ProposalTalliedEvent {
            val f = PROPOSAL_TALLIED.read(event, governanceId)
            return ProposalTalliedEvent(
                territoryId = ScRead.bytes32(f["territory"], f.label("territory")),
                proposalId = ScRead.u64(f["proposal_id"], f.label("proposal_id")),
                status = decodeStatus(f["status"]),
            )
        }
    }
}
