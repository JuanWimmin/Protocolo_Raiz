package com.raiz.app.ui.dashboard

import android.app.Activity
import android.util.Log
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.raiz.app.R
import com.raiz.app.data.chain.DeploymentsV2Source
import com.raiz.app.data.chain.GovernanceClient
import com.raiz.app.data.chain.PoolClient
import com.raiz.app.data.chain.TreasuryClient
import com.raiz.app.data.chain.TxOutcome
import com.raiz.app.data.chain.defaultTerritory
import com.raiz.app.data.local.ExecutionHashStore
import com.raiz.app.data.local.ExecutionHashes
import com.raiz.app.data.local.MerchantCache
import com.raiz.app.data.local.listMerchants
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.model.v2.Proposal
import com.raiz.app.data.model.v2.ProposalStatus
import com.raiz.app.data.wallet.SignerWallet
import com.raiz.app.data.wallet.WalletSigner
import com.raiz.app.data.wallet.authorize
import com.raiz.app.ui.i18n.UiText
import com.raiz.app.ui.i18n.toUiText
import com.raiz.app.ui.territory.TerritoryList
import com.raiz.app.ui.territory.readTerritories
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/**
 * El panel de transparencia contra los contratos de v2 (C6).
 *
 * Los territorios salen de la cadena y cada cifra, de su lectura; lo que no se pudo leer queda en
 * `null`, nunca en cero. Los datos se publican en cuanto están. Aparte se barren los eventos que guarda
 * el RPC (unos 7 días) para dos cosas: el enlace de cada ejecución a su transacción (`execution_v2`) y
 * las propuestas que alguien cerró y nadie ejecutó (`proposal_tallied`), que el contrato no lista. Un
 * barrido que no termina se dice: no se afirma que no haya nada.
 *
 * Cerrar una votación y ejecutar una propuesta los puede pedir cualquiera: firma la cuenta `G…` o
 * autoriza la passkey por su kit ([authorize]), como en la gobernanza (C5).
 */
@HiltViewModel
class DashboardViewModel internal constructor(
    private val pool: PoolClient,
    private val governance: GovernanceClient,
    private val treasury: TreasuryClient,
    private val wallet: SignerWallet,
    private val deployments: DeploymentsV2Source,
    private val hashes: ExecutionHashes,
    private val savedMerchants: MerchantCache,
    private val nowSec: () -> Long,
) : ViewModel() {

    @Inject
    constructor(
        pool: PoolClient,
        governance: GovernanceClient,
        treasury: TreasuryClient,
        wallet: SignerWallet,
        deployments: DeploymentsV2Source,
        hashes: ExecutionHashStore,
        savedMerchants: MerchantCache,
    ) : this(pool, governance, treasury, wallet, deployments, hashes, savedMerchants, nowSec = { System.currentTimeMillis() / 1_000L })

    private val _state = MutableStateFlow(DashboardUiState())
    val state: StateFlow<DashboardUiState> = _state.asStateFlow()

    /** La lectura en curso. Cambiar de territorio o refrescar la cancela: no pinta nada después. */
    private var loadJob: Job? = null

    init {
        refresh()
    }

    /** Relee los territorios y el elegido, y quita los avisos de lo que falló o quedó sin veredicto. */
    fun refresh() {
        _state.update { it.copy(loading = true, error = null, proposalAction = it.proposalAction.known()) }
        load { loadTerritories() }
    }

    fun selectTerritory(territoryId: String) {
        if (territoryId == _state.value.selectedTerritoryId) return
        _state.update { it.forTerritory(territoryId) }
        load { loadTerritory(territoryId) }
    }

    /** Cierra el recuento de una votación que ya terminó (`Governance.tally`). */
    fun closeVoting(proposalId: Long, activity: Activity? = null) {
        val proposal = offered(proposalId) { it.canCloseVoting } ?: return
        send(proposal, R.string.dashboard_proposal_close_error_no_wallet) { signer ->
            val result = signer.authorize(
                activity,
                byAccount = { governance.tally(it, proposalId) },
                bySmartAccount = { governance.tally(it, proposalId) },
            )
            when (result) {
                is RaizResult.Success -> tallied(proposal, result.data)
                is RaizResult.Error -> Answer(ProposalActionState.Failed(result.code.toUiText()))
            }
        }
    }

    /**
     * Ejecuta una propuesta aprobada, contada o no: `Treasury.execute_proposal` cuenta antes de pagar.
     * El hash de la transacción se conoce al enviarla: se enseña en la tarjeta y se guarda para que la
     * fila de la ejecución siga enlazada cuando su evento salga del RPC.
     */
    fun executeProposal(proposalId: Long, activity: Activity? = null) {
        val proposal = offered(proposalId) { it.canExecute } ?: return
        val approvedSection = _state.value.approvedCards.any { it.proposal.id == proposalId }
        send(proposal, R.string.dashboard_proposal_execute_error_no_wallet) { signer ->
            val result = signer.authorize(
                activity,
                byAccount = { treasury.executeProposal(it, proposalId) },
                bySmartAccount = { treasury.executeProposal(it, proposalId) },
            )
            when (result) {
                is RaizResult.Success -> when (val outcome = result.data) {
                    is TxOutcome.Pending -> sent(R.string.dashboard_proposal_pending_tx, outcome)
                    is TxOutcome.Confirmed, is TxOutcome.ConfirmedUnreadable -> {
                        hashes.save(treasuryId(), proposalId, outcome.txHash)
                        sent(R.string.dashboard_proposal_executed_tx, outcome, proposal.settledAs(ProposalStatus.EXECUTED, approvedSection))
                    }
                }
                is RaizResult.Error -> Answer(
                    ProposalActionState.Failed(
                        when (result.code) {
                            // `Pool.withdraw_to` (106) o el contrato del activo (10): el fondo no tiene ese saldo.
                            RaizErrorCode.INVALID_AMOUNT, RaizErrorCode.INSUFFICIENT_BALANCE ->
                                UiText.Resource(R.string.dashboard_proposal_execute_error_no_funds)
                            else -> result.code.toUiText()
                        },
                    ),
                )
            }
        }
    }

    // ── lo que se envía desde una tarjeta ──────────────────────────────────

    /** Lo que queda en la tarjeta tras enviar y, si se sabe cómo quedó la propuesta, [settled]. */
    private class Answer(val action: ProposalActionState, val settled: SettledProposal? = null)

    private fun tallied(proposal: Proposal, outcome: TxOutcome<ProposalStatus>): Answer = when (outcome) {
        is TxOutcome.Pending -> sent(R.string.dashboard_proposal_pending_tx, outcome)
        is TxOutcome.ConfirmedUnreadable -> sent(R.string.dashboard_proposal_tally_done_tx, outcome)
        is TxOutcome.Confirmed -> when (val status = outcome.value) {
            // La hora del teléfono va por delante de la red: allí la votación sigue abierta.
            ProposalStatus.ACTIVE -> sent(R.string.dashboard_proposal_tally_open_tx, outcome)
            ProposalStatus.PASSED -> sent(R.string.dashboard_proposal_tally_passed_tx, outcome, proposal.settledAs(status, approvedSection = true))
            ProposalStatus.REJECTED -> sent(R.string.dashboard_proposal_tally_rejected_tx, outcome, proposal.settledAs(status))
            ProposalStatus.EXECUTED -> sent(R.string.dashboard_proposal_tally_executed_tx, outcome, proposal.settledAs(status))
        }
    }

    /** La transacción salió: [text] lleva el principio y el final de su hash. Sin [settled] no se sabe cómo quedó. */
    private fun sent(@StringRes text: Int, outcome: TxOutcome<*>, settled: SettledProposal? = null): Answer {
        val hash = outcome.txHash
        return Answer(ProposalActionState.Sent(UiText.Resource(text, listOf(hash.take(8), hash.takeLast(6))), hash, settled = settled != null), settled)
    }

    private fun Proposal.settledAs(status: ProposalStatus, approvedSection: Boolean = false) =
        SettledProposal(copy(status = status), approvedSection)

    /** La propuesta de una tarjeta que ofrece [allows] y no está enviando nada; `null` si no. */
    private fun offered(proposalId: Long, allows: (ProposalCard) -> Boolean): Proposal? {
        val state = _state.value
        val card = (state.openCards + state.approvedCards).firstOrNull { it.proposal.id == proposalId } ?: return null
        return card.proposal.takeIf { card.action != ProposalActionState.Submitting && allows(card) }
    }

    private fun send(proposal: Proposal, @StringRes noWallet: Int, submit: suspend (WalletSigner) -> Answer) {
        publish(proposal.id, Answer(ProposalActionState.Submitting))
        viewModelScope.launch {
            val signer = wallet.signer()
            if (signer == null) {
                publish(proposal.id, Answer(ProposalActionState.Failed(UiText.Resource(noWallet))))
                return@launch
            }
            publish(proposal.id, submit(signer))
            // Lo demás (fondo, ejecuciones, listas) lo dice la red. También si falló: pudo cerrarla o
            // ejecutarla otra persona.
            if (_state.value.selectedTerritoryId == proposal.territoryId) load { loadTerritory(proposal.territoryId) }
        }
    }

    private fun publish(proposalId: Long, answer: Answer) = _state.update { state ->
        state.copy(
            proposalAction = state.proposalAction + (proposalId to answer.action),
            settled = if (answer.settled == null) state.settled else state.settled.filter { it.proposal.id != proposalId } + answer.settled,
        )
    }

    /** Los avisos que siguen tras refrescar: lo que se está enviando y lo que se sabe cómo quedó. */
    private fun Map<Long, ProposalActionState>.known(): Map<Long, ProposalActionState> =
        filterValues { it is ProposalActionState.Submitting || (it is ProposalActionState.Sent && it.settled) }

    // ── lecturas ───────────────────────────────────────────────────────────

    private fun load(read: suspend () -> Unit) {
        loadJob?.cancel()
        loadJob = viewModelScope.launch { read() }
    }

    private suspend fun loadTerritories() {
        val territories = when (val read = readTerritories(deployments, pool)) {
            TerritoryList.NoDeployment -> {
                _state.value = DashboardUiState(loading = false, noDeployment = true)
                return
            }
            is TerritoryList.Ready -> read.territories
            // Con la lista de antes, el territorio elegido se puede releer igual.
            is TerritoryList.Failed -> _state.value.territories ?: run {
                _state.update { it.copy(loading = false, error = read.code.toUiText()) }
                return
            }
        }
        val current = _state.value.selectedTerritoryId
        val selected = current?.takeIf { id -> territories.any { it.id == id } } ?: territories.defaultTerritory()?.id
        _state.update { state ->
            (if (selected == current) state else state.forTerritory(selected))
                .copy(territories = territories, contracts = deployments.load().getOrNull()?.contracts)
        }
        if (selected == null) _state.update { it.copy(loading = false) } else loadTerritory(selected)
    }

    private suspend fun loadTerritory(id: String): Unit = coroutineScope {
        _state.update { it.copy(loading = true, error = null, approvedSearch = ApprovedSearch.SEARCHING) }
        val territory = async { pool.getTerritory(id) }
        val balance = async { pool.getPoolBalance(id).getOrNull() }
        val merchants = async { pool.listMerchants(id, savedMerchants).getOrNull() }
        val active = async { governance.listActiveProposals(id).getOrNull() }
        val log = async { treasury.getExecutionLog(id).getOrNull() }
        val vaultShares = async { pool.getVaultShares(id).getOrNull() }
        val vaultValue = async { if ((vaultShares.await() ?: 0L) > 0L) pool.getVaultValue(id).getOrNull() else null }

        val read = territory.await()
        val poolBalance = balance.await() ?: read.getOrNull()?.poolBalance // el mismo saldo, en la ficha del territorio
        val merchantCount = merchants.await()?.merchants?.size
        val proposals = active.await()
        val shares = vaultShares.await()
        val value = vaultValue.await()
        val executions = log.await()
        val executed = executions.orEmpty().map { it.proposalId }.toSet()
        val now = nowSec()
        val links = knownLinks()
        val rows = executions.orEmpty().map { execution ->
            val recent = execution.executedAt >= now - EVENT_RETENTION_SEC
            DashboardExecution(execution, links[execution.proposalId] ?: if (recent) ExecutionLink.Searching else ExecutionLink.Historical)
        }
        _state.update { state ->
            state.copy(
                loading = false,
                error = (read as? RaizResult.Error)?.code?.toUiText(),
                territory = read.getOrNull() ?: state.territory,
                poolBalance = poolBalance,
                merchantCount = merchantCount,
                proposals = proposals.orEmpty(),
                proposalsLoadFailed = proposals == null,
                // Las encontradas antes siguen a la vista mientras se vuelve a buscar.
                approved = state.approved.filter { it.id !in executed },
                settled = state.settled.map { if (it.proposal.id in executed) it.proposal.settledAs(ProposalStatus.EXECUTED, it.approvedSection) else it },
                executions = rows,
                executionsLoadFailed = executions == null,
                vaultShares = shares,
                vaultValue = value,
                nowSec = now,
            )
        }
        if (rows.any { it.link == ExecutionLink.Searching }) launch { linkExecutions(id) }
        launch { findApproved(id, executed) }
    }

    /** Las transacciones ya conocidas, por propuesta. Lo que guardó este teléfono va antes que el archivo de la app. */
    private fun knownLinks(): Map<Long, ExecutionLink> {
        val treasuryId = treasuryId()
        return hashes.archive(treasuryId).mapValues { ExecutionLink.Known(it.value, fromArchive = true) } +
            hashes.all(treasuryId).mapValues { ExecutionLink.Known(it.value) }
    }

    /** Enlaza las ejecuciones recientes a la transacción de su evento `execution_v2`. */
    private suspend fun linkExecutions(territoryId: String) {
        val sweep = withTimeoutOrNull(EVENTS_TIMEOUT_MS) { treasury.executionEvents(territoryId).getOrNull() }
        val found = sweep?.events.orEmpty().associate { it.value.proposalId to it.txHash }
        // Cuando el evento salga del RPC, el enlace saldrá de aquí.
        found.forEach { (proposalId, txHash) -> hashes.save(treasuryId(), proposalId, txHash) }
        val missing = if (sweep?.complete == true) ExecutionLink.Historical else ExecutionLink.Unavailable
        _state.update { state ->
            state.copy(
                executions = state.executions.map { row ->
                    if (row.link != ExecutionLink.Searching) row
                    else row.copy(link = found[row.execution.proposalId]?.let { ExecutionLink.Known(it) } ?: missing)
                },
            )
        }
    }

    /**
     * Busca las propuestas aprobadas que nadie ejecutó: las que un recuento dejó `Passed` (eventos
     * `proposal_tallied`) y siguen así en `get_proposal`. Las ya encontradas se vuelven a mirar aunque su
     * evento ya no esté. No se pregunta por las que el registro da por ejecutadas ([executed]) ni por
     * las que contó o ejecutó esta sesión.
     */
    private suspend fun findApproved(territoryId: String, executed: Set<Long>) {
        val known = executed + _state.value.settled.map { it.proposal.id }
        // Se parte de las ya encontradas: solo salen si la red dice que ya no están aprobadas.
        val approved = _state.value.approved.associateBy { it.id }.toMutableMap()
        val complete = withTimeoutOrNull(EVENTS_TIMEOUT_MS) {
            val sweep = governance.talliedProposals(territoryId).getOrNull() ?: return@withTimeoutOrNull false
            val passed = sweep.events.filter { it.value.status == ProposalStatus.PASSED }.map { it.value.proposalId }
            var readAll = true
            for (id in (passed + approved.keys).distinct() - known) {
                when (val read = governance.getProposal(id)) {
                    is RaizResult.Success -> if (read.data.status == ProposalStatus.PASSED) approved[id] = read.data else approved -= id
                    is RaizResult.Error -> readAll = false
                }
            }
            sweep.complete && readAll
        }
        if (complete == null) Log.w(TAG, "panel: la búsqueda de propuestas aprobadas no terminó en ${EVENTS_TIMEOUT_MS / 1_000} s")
        _state.update {
            it.copy(
                approved = approved.values.toList(),
                approvedSearch = if (complete == true) ApprovedSearch.COMPLETE else ApprovedSearch.INCOMPLETE,
            )
        }
    }

    /** El Treasury del despliegue: los hashes se guardan por contrato, porque cada despliegue vuelve a numerar. */
    private fun treasuryId(): String = _state.value.contracts?.treasury?.id.orEmpty()

    /** Otro territorio: de lo leído del anterior no queda nada a la vista. */
    private fun DashboardUiState.forTerritory(id: String?) = DashboardUiState(
        territories = territories,
        selectedTerritoryId = id,
        settled = settled,
        proposalAction = proposalAction.known(),
        contracts = contracts,
    )

    private companion object {
        const val TAG = "RAIZ"

        /** Lo que guarda el RPC (unos 7 días), con un día de margen. */
        const val EVENT_RETENTION_SEC = 8L * 24 * 3_600

        /** Tope de cada búsqueda de eventos: el resto del panel ya está a la vista. */
        const val EVENTS_TIMEOUT_MS = 90_000L
    }
}
