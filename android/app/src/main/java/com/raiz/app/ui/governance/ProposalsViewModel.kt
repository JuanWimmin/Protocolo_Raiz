package com.raiz.app.ui.governance

import android.app.Activity
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.raiz.app.R
import com.raiz.app.data.chain.GovernanceClient
import com.raiz.app.data.chain.PoolClient
import com.raiz.app.data.chain.TreasuryClient
import com.raiz.app.data.chain.TxOutcome
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.model.v2.Credential
import com.raiz.app.data.model.v2.Proposal
import com.raiz.app.data.model.v2.ProposalStatus
import com.raiz.app.data.wallet.SignerWallet
import com.raiz.app.data.wallet.authorize
import com.raiz.app.ui.i18n.UiText
import com.raiz.app.ui.i18n.toUiText
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Lo que la tarjeta de una propuesta ofrece hacer. */
enum class CardAction {
    /** Votar a favor o en contra. */
    VOTE,

    /** La wallet ya votó: se dice y no se ofrece votar. */
    VOTED,

    /** Cerró sin aprobarse y nadie la contó: cerrar el recuento (`Governance.tally`). */
    TALLY,

    /** Cerró aprobada: ejecutarla (`Treasury.execute_proposal`, que cuenta antes de pagar). */
    EXECUTE,

    /** Nada que hacer desde la tarjeta. */
    NONE,
}

enum class NoticeTone { NEUTRAL, SUCCESS, ERROR }

/** Un aviso de la tarjeta: su texto, su tono y, si lo hay, el hash de la transacción que envió la app. */
data class CardNotice(val text: UiText, val tone: NoticeTone, val txHash: String? = null)

/**
 * Lo que muestra la tarjeta de una propuesta, ya decidido: la pantalla no calcula nada.
 * [quorumTarget] son los votos que pide el quórum sobre el censo de la propuesta ([census], el del
 * territorio al crearla): el 30 %, redondeado hacia arriba.
 */
data class ProposalCardModel(
    val id: Long,
    val description: String,
    val amountStroops: Long,
    val votesFor: Long,
    val votesAgainst: Long,
    val census: Long,
    val quorumTarget: Long,
    val quorumReached: Boolean,
    val action: CardAction,
    /** Mientras se envía algo: el texto de lo que se envía. Los botones no se ofrecen. */
    val sending: UiText? = null,
    val notice: CardNotice? = null,
) {
    val totalVotes: Long get() = votesFor + votesAgainst
}

/**
 * Estado de ProposalsScreen. [isResident]: `null` mientras se comprueba o si no se pudo comprobar
 * ([error] dice por qué); `false` si la wallet no tiene credencial (se invita a canjear el código de
 * invitación); `true` si la tiene, o si la canjeó en este teléfono y la red aún no la muestra.
 */
data class ProposalsUiState(
    val loading: Boolean = true,
    val error: UiText? = null,
    val isResident: Boolean? = null,
    val territoryId: String? = null,
    /** El nombre del territorio, un dato del contrato; `null` mientras no se conoce. */
    val territoryName: String? = null,
    val cards: List<ProposalCardModel> = emptyList(),
)

/**
 * ViewModel de ProposalsScreen (C5): las propuestas del territorio en Governance v2.
 *
 * El territorio sale de la credencial de la wallet (`get_credential`); el canjeado en este teléfono
 * vale solo mientras la red no la muestra, y entonces se ve pero no se vota. El quórum se calcula
 * sobre el censo de cada propuesta. Una credencial emitida después de crear la propuesta no vota: se
 * dice por qué y no se envía nada, para que el contrato nunca conteste `NotEligible`. Una propuesta
 * cerrada que sigue `Active` ofrece ejecutarse con el Treasury (si pasa) o cerrar su recuento (si no).
 * La hora es la del teléfono: si va por delante de la red, el contrato contesta y se dice.
 */
@HiltViewModel
class ProposalsViewModel @Inject constructor(
    private val governance: GovernanceClient,
    private val treasury: TreasuryClient,
    private val pool: PoolClient,
    private val wallet: SignerWallet,
) : ViewModel() {

    private val _state = MutableStateFlow(ProposalsUiState())
    val state: StateFlow<ProposalsUiState> = _state.asStateFlow()

    /** La credencial vista en la red; `null` si el territorio sale del canje en este teléfono. */
    private var credential: Credential? = null

    private var proposals: List<Proposal> = emptyList()

    /** Las propuestas que la wallet ya votó, según la simulación de su voto. */
    private var voted: Set<Long> = emptySet()

    /** Lo que se envió desde cada tarjeta: su aviso sigue tras releer la lista. */
    private val ops = mutableMapOf<Long, CardOp>()

    /** Las propuestas desde las que se envió algo: siguen en la lista aunque dejen de estar activas. */
    private val kept = mutableMapOf<Long, Proposal>()

    private var loadJob: Job? = null

    /** La hora del teléfono, en segundos Unix. Los tests la adelantan. */
    internal var nowSeconds: () -> Long = { System.currentTimeMillis() / 1_000 }

    init {
        refresh()
    }

    fun refresh() {
        loadJob?.cancel()
        loadJob = viewModelScope.launch { load() }
    }

    /**
     * Al volver a la pantalla: relee, salvo que ya lo esté haciendo. La pestaña se conserva al cambiar a otra, y mientras tanto
     * se pudo crear una propuesta o canjear la invitación.
     */
    fun onResume() {
        if (loadJob?.isActive != true) refresh()
    }

    fun vote(proposalId: Long, support: Boolean, activity: Activity? = null) {
        val proposal = startable(proposalId, CardAction.VOTE) ?: return
        start(proposal, R.string.governance_card_vote_sending)
        viewModelScope.launch {
            val result = wallet.authorize(
                activity,
                byAccount = { governance.vote(it, proposalId, support) },
                bySmartAccount = { governance.vote(it, proposalId, support) },
            )
            ops[proposalId] = when (result) {
                is RaizResult.Success -> when (val outcome = result.data) {
                    is TxOutcome.Pending -> pendingOp(outcome.txHash, untilClosed = true)
                    else -> CardOp.Done(
                        CardAction.VOTED,
                        notice(R.string.governance_card_vote_done, NoticeTone.SUCCESS, outcome.txHash),
                        untilClosed = true,
                    )
                }
                is RaizResult.Error -> if (result.code == RaizErrorCode.ALREADY_VOTED) {
                    CardOp.Done(CardAction.VOTED, CardNotice(result.code.toUiText(), NoticeTone.NEUTRAL), untilClosed = true)
                } else {
                    CardOp.Done(null, CardNotice(result.code.toUiText(), NoticeTone.ERROR))
                }
            }
            finish()
        }
    }

    /** Ejecuta una propuesta cerrada que pasa: `Treasury.execute_proposal` cuenta antes de pagar. */
    fun execute(proposalId: Long, activity: Activity? = null) {
        val proposal = startable(proposalId, CardAction.EXECUTE) ?: return
        start(proposal, R.string.governance_card_executing)
        viewModelScope.launch {
            val result = wallet.authorize(
                activity,
                byAccount = { treasury.executeProposal(it, proposalId) },
                bySmartAccount = { treasury.executeProposal(it, proposalId) },
            )
            ops[proposalId] = when (result) {
                is RaizResult.Success -> when (val outcome = result.data) {
                    is TxOutcome.Pending -> pendingOp(outcome.txHash)
                    // El enlace es el de la transacción que envió la app, nunca el `ref_hash` de la ejecución.
                    else -> CardOp.Done(CardAction.NONE, notice(R.string.governance_card_executed, NoticeTone.SUCCESS, outcome.txHash))
                }
                is RaizResult.Error -> when (result.code) {
                    // `Pool.withdraw_to` (106) o el contrato del activo (10): el fondo no tiene ese saldo.
                    RaizErrorCode.INVALID_AMOUNT, RaizErrorCode.INSUFFICIENT_BALANCE ->
                        CardOp.Done(null, notice(R.string.governance_card_execute_error_no_funds, NoticeTone.ERROR))
                    else -> CardOp.Done(null, CardNotice(result.code.toUiText(), NoticeTone.ERROR))
                }
            }
            finish()
        }
    }

    /** Cierra el recuento de una propuesta cerrada que no pasa (`Governance.tally`). */
    fun tally(proposalId: Long, activity: Activity? = null) {
        val proposal = startable(proposalId, CardAction.TALLY) ?: return
        start(proposal, R.string.governance_card_tallying)
        viewModelScope.launch {
            val result = wallet.authorize(
                activity,
                byAccount = { governance.tally(it, proposalId) },
                bySmartAccount = { governance.tally(it, proposalId) },
            )
            ops[proposalId] = when (result) {
                is RaizResult.Success -> when (val outcome = result.data) {
                    is TxOutcome.Confirmed -> when (outcome.value) {
                        ProposalStatus.REJECTED -> CardOp.Done(CardAction.NONE, notice(R.string.governance_card_tally_rejected, NoticeTone.NEUTRAL, outcome.txHash))
                        ProposalStatus.PASSED -> CardOp.Done(CardAction.EXECUTE, notice(R.string.governance_card_tally_passed, NoticeTone.NEUTRAL, outcome.txHash))
                        ProposalStatus.ACTIVE -> CardOp.Done(null, notice(R.string.governance_card_tally_not_closed, NoticeTone.NEUTRAL, outcome.txHash))
                        ProposalStatus.EXECUTED -> CardOp.Done(CardAction.NONE, notice(R.string.governance_card_already_executed, NoticeTone.NEUTRAL, outcome.txHash))
                    }
                    is TxOutcome.ConfirmedUnreadable -> CardOp.Done(CardAction.NONE, notice(R.string.governance_card_tally_done, NoticeTone.NEUTRAL, outcome.txHash))
                    is TxOutcome.Pending -> pendingOp(outcome.txHash)
                }
                is RaizResult.Error -> CardOp.Done(null, CardNotice(result.code.toUiText(), NoticeTone.ERROR))
            }
            finish()
        }
    }

    private suspend fun load() {
        _state.update { it.copy(loading = true, error = null) }
        val current = wallet.signer()
        if (current == null) {
            _state.value = ProposalsUiState(loading = false, error = UiText.Resource(R.string.governance_error_no_wallet))
            return
        }
        val territoryId = when (val residency = resolveResidency(governance, wallet, current.address)) {
            is Residency.OnChain -> {
                credential = residency.credential
                residency.credential.territoryId
            }
            is Residency.Redeemed -> {
                credential = null
                residency.territoryId
            }
            Residency.None -> {
                credential = null
                _state.value = ProposalsUiState(loading = false, isResident = false)
                return
            }
            is Residency.Unknown -> {
                _state.update { it.copy(loading = false, error = residency.code.toUiText()) }
                return
            }
        }
        val name = when (val territory = pool.getTerritory(territoryId)) {
            is RaizResult.Success -> territory.data.name
            is RaizResult.Error -> {
                Log.w(TAG, "no se pudo leer el nombre del territorio: ${territory.code}")
                null
            }
        }
        _state.update { it.copy(isResident = true, territoryId = territoryId, territoryName = name) }
        when (val listed = governance.listActiveProposals(territoryId)) {
            is RaizResult.Success -> proposals = listed.data
            is RaizResult.Error -> {
                _state.update { it.copy(loading = false, error = listed.code.toUiText()) }
                return
            }
        }
        voted = votedAmong(current.address, proposals)
        _state.update { it.copy(loading = false, error = null) }
        render()
    }

    /**
     * Las propuestas que [address] ya votó, entre las que ofrecerían votar. Se sabe simulando su voto
     * ([GovernanceClient.hasVoted]); si la simulación falla, se ofrece votar y el contrato contestará.
     */
    private suspend fun votedAmong(address: String, list: List<Proposal>): Set<Long> {
        val now = nowSeconds()
        return list.filter { baseCard(it, now, emptySet()).first == CardAction.VOTE }
            .filter { proposal ->
                when (val asked = governance.hasVoted(address, proposal.id)) {
                    is RaizResult.Success -> asked.data
                    is RaizResult.Error -> {
                        Log.w(TAG, "no se pudo saber si ya votó la propuesta ${proposal.id}: ${asked.code}")
                        false
                    }
                }
            }
            .map { it.id }
            .toSet()
    }

    /** La propuesta de una tarjeta que ofrece [action] y no está enviando nada; `null` si no. */
    private fun startable(proposalId: Long, action: CardAction): Proposal? {
        val card = _state.value.cards.firstOrNull { it.id == proposalId } ?: return null
        if (card.action != action || card.sending != null) return null
        return proposals.firstOrNull { it.id == proposalId } ?: kept[proposalId]
    }

    private fun start(proposal: Proposal, sending: Int) {
        kept[proposal.id] = proposal
        ops[proposal.id] = CardOp.Sending(UiText.Resource(sending))
        render()
    }

    /** Tras enviar: se enseña el aviso y se relee la lista (votos, estado). */
    private fun finish() {
        render()
        refresh()
    }

    private fun render() {
        val now = nowSeconds()
        val listed = proposals.map { it.id }.toSet()
        val shown = proposals + kept.values.filter { it.id !in listed }.sortedBy { it.id }
        _state.update { state -> state.copy(cards = shown.map { card(it, now, active = it.id in listed) }) }
    }

    /** [active]: la red la sigue dando por activa. Si no, los votos de [proposal] son los de cuando se envió algo. */
    private fun card(proposal: Proposal, now: Long, active: Boolean): ProposalCardModel {
        val (base, baseNotice) = baseCard(proposal, now, voted)
        val closed = active && now >= proposal.closesAt
        val op = ops[proposal.id]?.takeUnless { closed && it is CardOp.Done && it.untilClosed }
        return ProposalCardModel(
            id = proposal.id,
            description = proposal.description,
            amountStroops = proposal.amount,
            votesFor = proposal.votesFor,
            votesAgainst = proposal.votesAgainst,
            census = proposal.census,
            quorumTarget = quorumTarget(proposal.census),
            quorumReached = quorumReached(proposal),
            action = (op as? CardOp.Done)?.action ?: base,
            sending = (op as? CardOp.Sending)?.text,
            notice = when (op) {
                is CardOp.Done -> op.notice
                is CardOp.Sending -> null
                null -> baseNotice
            },
        )
    }

    /** Lo que ofrece una propuesta por sí misma, antes de lo que se haya enviado desde su tarjeta. */
    private fun baseCard(proposal: Proposal, now: Long, voted: Set<Long>): Pair<CardAction, CardNotice?> {
        val held = credential
        val closed = now >= proposal.closesAt
        return when {
            closed && passes(proposal) -> CardAction.EXECUTE to notice(R.string.governance_card_closed_passed, NoticeTone.NEUTRAL)
            closed -> CardAction.TALLY to notice(R.string.governance_card_closed_rejected, NoticeTone.NEUTRAL)
            held == null -> CardAction.NONE to notice(R.string.governance_card_credential_pending, NoticeTone.NEUTRAL)
            // El contrato contestaría NotEligible (204): no se ofrece votar y se dice por qué.
            held.issuedAt > proposal.createdAt -> CardAction.NONE to CardNotice(RaizErrorCode.NOT_ELIGIBLE.toUiText(), NoticeTone.NEUTRAL)
            proposal.id in voted -> CardAction.VOTED to null
            else -> CardAction.VOTE to null
        }
    }

    private fun pendingOp(txHash: String, untilClosed: Boolean = false) =
        CardOp.Done(CardAction.NONE, notice(R.string.governance_card_tx_pending, NoticeTone.NEUTRAL, txHash), untilClosed)

    private fun notice(text: Int, tone: NoticeTone, txHash: String? = null) = CardNotice(UiText.Resource(text), tone, txHash)

    private sealed interface CardOp {
        data class Sending(val text: UiText) : CardOp

        /**
         * [action] sustituye a la de la propuesta; `null`, la deja como está. [untilClosed]: es lo que
         * dejó un voto, y vale hasta que cierra la votación. Entonces toca ejecutar o cerrar el recuento.
         */
        data class Done(val action: CardAction?, val notice: CardNotice, val untilClosed: Boolean = false) : CardOp
    }

    private companion object {
        const val TAG = "RAIZ"
    }
}

/** Los votos que pide el quórum: el 30 % del censo de la propuesta, hacia arriba. */
internal fun quorumTarget(census: Long): Long = (census * QUORUM_PERCENT + 99) / 100

/** Como `Governance.tally`: hay quórum si el censo no es 0 y los votos llegan al 30 %. */
internal fun quorumReached(proposal: Proposal): Boolean =
    proposal.census > 0 && (proposal.votesFor + proposal.votesAgainst) * 100 >= QUORUM_PERCENT * proposal.census

/** Como `Governance.tally`: pasa con quórum y más votos a favor que en contra. */
internal fun passes(proposal: Proposal): Boolean = quorumReached(proposal) && proposal.votesFor > proposal.votesAgainst

private const val QUORUM_PERCENT = 30L
