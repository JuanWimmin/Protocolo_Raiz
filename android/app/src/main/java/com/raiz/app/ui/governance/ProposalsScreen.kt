package com.raiz.app.ui.governance

import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Gavel
import androidx.compose.material.icons.outlined.HowToVote
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.ThumbDown
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.raiz.app.R
import com.raiz.app.data.model.UserRole
import com.raiz.app.ui.components.RaizBottomNav
import com.raiz.app.ui.components.RaizDestination
import com.raiz.app.ui.i18n.UiText
import com.raiz.app.ui.i18n.resolve
import com.raiz.app.ui.i18n.toQuantity
import com.raiz.app.ui.i18n.usdcText
import com.raiz.app.ui.theme.RaizBlack
import com.raiz.app.ui.theme.RaizGreen
import com.raiz.app.ui.theme.RaizPurple
import com.raiz.app.ui.theme.RaizWhite
import com.raiz.app.ui.theme.RaizYellow
import com.raiz.app.ui.util.StellarExpert

/**
 * Las propuestas del territorio de la wallet (C5, Governance v2).
 *
 * Muestra, por propuesta, el monto, los votos y el quórum sobre su censo, y lo que se puede hacer:
 * votar, nada (ya votó, su credencial es posterior a la propuesta o aún no se ve en la red),
 * cerrar el recuento de una que cerró sin aprobarse o ejecutar una aprobada con el Treasury. A quien
 * no tiene credencial le ofrece canjear su código de invitación. El botón "+" abre una propuesta
 * nueva. Todo lo decide [ProposalsViewModel]: la lista y la tarjeta solo pintan su modelo.
 */
@Composable
fun ProposalsScreen(
    onNavigateHome: () -> Unit = {},
    onNavigateMap: () -> Unit = {},
    onNavigateProfile: () -> Unit = {},
    onCreateProposal: () -> Unit = {},
    /** Abre el canje del código de invitación (quien aún no es residente). */
    onRedeemInvite: () -> Unit = {},
    currentRole: UserRole = UserRole.RESIDENT,
    viewModel: ProposalsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsState()
    var selectedNav by remember { mutableStateOf(RaizDestination.Proposals) }
    // Una wallet passkey firma con su passkey: el Credential Manager necesita la Activity.
    val context = LocalContext.current
    val activity = context as? Activity

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.onResume() }

    ProposalsContent(
        state = state,
        role = currentRole,
        selectedNav = selectedNav,
        onNavigate = { dest ->
            selectedNav = dest
            when (dest) {
                RaizDestination.Home -> onNavigateHome()
                RaizDestination.Map -> onNavigateMap()
                RaizDestination.Profile -> onNavigateProfile()
                else -> Unit
            }
        },
        onRefresh = viewModel::refresh,
        onCreateProposal = onCreateProposal,
        onRedeemInvite = onRedeemInvite,
        onVote = { id, support -> viewModel.vote(id, support, activity) },
        onExecute = { id -> viewModel.execute(id, activity) },
        onTally = { id -> viewModel.tally(id, activity) },
        onOpenTx = { hash -> StellarExpert.open(context, StellarExpert.txUrl(hash)) },
    )
}

/** La pantalla sin ViewModel: lo que muestra sale de [state] y de la pestaña elegida. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProposalsContent(
    state: ProposalsUiState,
    role: UserRole,
    selectedNav: RaizDestination,
    onNavigate: (RaizDestination) -> Unit,
    onRefresh: () -> Unit,
    onCreateProposal: () -> Unit,
    onRedeemInvite: () -> Unit,
    onVote: (Long, Boolean) -> Unit,
    onExecute: (Long) -> Unit,
    onTally: (Long) -> Unit,
    onOpenTx: (String) -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = stringResource(R.string.governance_proposals_title),
                            style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                            color = RaizBlack,
                        )
                        Text(
                            text = state.territoryName ?: stringResource(R.string.governance_proposals_default_territory),
                            style = MaterialTheme.typography.bodyMedium,
                            color = RaizBlack.copy(alpha = 0.6f),
                        )
                    }
                },
                actions = {
                    if (state.isResident != false) {
                        IconButton(onClick = onRefresh, enabled = !state.loading) {
                            Icon(
                                imageVector = Icons.Outlined.Refresh,
                                contentDescription = stringResource(R.string.governance_proposals_refresh),
                                tint = RaizBlack,
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
        bottomBar = {
            RaizBottomNav(
                selected = selectedNav,
                role = role,
                onSelect = onNavigate,
            )
        },
        floatingActionButton = {
            if (state.isResident == true) {
                FloatingActionButton(
                    onClick = onCreateProposal,
                    containerColor = RaizPurple,
                    contentColor = RaizWhite,
                    shape = CircleShape,
                ) {
                    Icon(Icons.Outlined.Add, contentDescription = stringResource(R.string.governance_proposals_create))
                }
            }
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        val error = state.error
        when {
            state.isResident == null && error != null -> ErrorBox(error, Modifier.padding(padding))
            state.isResident == null -> LoadingBox(Modifier.padding(padding))
            state.isResident == false -> PendingRegistrationBox(
                onRedeemInvite = onRedeemInvite,
                modifier = Modifier.padding(padding),
            )
            else -> ProposalsList(
                state = state,
                onVote = onVote,
                onExecute = onExecute,
                onTally = onTally,
                onOpenTx = onOpenTx,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            )
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Lista de propuestas
// ─────────────────────────────────────────────────────────────────────────────

/** La lista: carga, error, vacía o las tarjetas de [state]. Sin estado propio. */
@Composable
internal fun ProposalsList(
    state: ProposalsUiState,
    onVote: (Long, Boolean) -> Unit,
    onExecute: (Long) -> Unit,
    onTally: (Long) -> Unit,
    onOpenTx: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val error = state.error
    when {
        state.loading && state.cards.isEmpty() -> LoadingBox(modifier)
        error != null && state.cards.isEmpty() -> ErrorBox(error, modifier)
        state.cards.isEmpty() -> EmptyBox(modifier)
        else -> LazyColumn(
            modifier = modifier.padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(vertical = 12.dp),
        ) {
            if (error != null) {
                item(key = "list_error") {
                    Text(
                        text = stringResource(R.string.governance_proposals_error, error.resolve()),
                        style = MaterialTheme.typography.bodyMedium,
                        color = ERROR_RED,
                    )
                }
            }
            items(state.cards, key = { it.id }) { card ->
                ProposalCard(
                    model = card,
                    onVote = { support -> onVote(card.id, support) },
                    onExecute = { onExecute(card.id) },
                    onTally = { onTally(card.id) },
                    onOpenTx = onOpenTx,
                )
            }
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Tarjeta de una propuesta
// ─────────────────────────────────────────────────────────────────────────────

/** La tarjeta de una propuesta: pinta [model] y avisa de los toques. Sin estado propio. */
@Composable
internal fun ProposalCard(
    model: ProposalCardModel,
    onVote: (Boolean) -> Unit,
    onExecute: () -> Unit,
    onTally: () -> Unit,
    onOpenTx: (String) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(RaizWhite)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = model.description,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            color = RaizBlack,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(R.string.governance_card_requested, usdcText(model.amountStroops)),
                style = MaterialTheme.typography.bodyMedium,
                color = RaizBlack.copy(alpha = 0.6f),
            )
            // Las flechas no se leen bien en voz alta: el lector de pantalla dice la frase.
            val votes = stringResource(R.string.governance_card_votes_description, model.votesFor, model.votesAgainst)
            Text(
                text = "${model.votesFor}↑ · ${model.votesAgainst}↓",
                style = MaterialTheme.typography.bodyMedium,
                color = RaizBlack.copy(alpha = 0.6f),
                modifier = Modifier.clearAndSetSemantics { contentDescription = votes },
            )
        }

        LinearProgressIndicator(
            progress = { if (model.totalVotes == 0L) 0f else model.votesFor.toFloat() / model.totalVotes },
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp)),
            color = RaizGreen,
            trackColor = RaizBlack.copy(alpha = 0.08f),
        )

        QuorumRow(model)

        val sending = model.sending
        if (sending != null) {
            SendingRow(sending)
        }
        model.notice?.let { NoticeRow(it, onOpenTx) }

        if (sending == null) {
            CardButtons(model.action, onVote, onExecute, onTally)
        }
    }
}

@Composable
private fun QuorumRow(model: ProposalCardModel) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val total = model.totalVotes.toQuantity()
        val target = model.quorumTarget.toQuantity()
        val text = when {
            model.quorumReached -> stringResource(R.string.governance_card_quorum_reached, total, target)
            model.census > 0L -> stringResource(R.string.governance_card_quorum_progress, total, target)
            else -> pluralStringResource(R.plurals.governance_card_quorum_votes, total, total)
        }
        Icon(
            imageVector = if (model.quorumReached) Icons.Outlined.CheckCircle else Icons.Outlined.Info,
            contentDescription = null,
            tint = if (model.quorumReached) RaizGreen else RaizBlack.copy(alpha = 0.4f),
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = if (model.quorumReached) RaizGreen else RaizBlack.copy(alpha = 0.55f),
        )
    }
}

@Composable
private fun SendingRow(text: UiText) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        CircularProgressIndicator(
            color = RaizGreen,
            strokeWidth = 2.dp,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = text.resolve(),
            style = MaterialTheme.typography.bodyMedium,
            color = RaizBlack.copy(alpha = 0.7f),
        )
    }
}

/** El aviso de la tarjeta y, si hay transacción, su enlace al explorador. */
@Composable
private fun NoticeRow(notice: CardNotice, onOpenTx: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (notice.tone == NoticeTone.SUCCESS) {
                Icon(Icons.Outlined.CheckCircle, contentDescription = null, tint = RaizGreen, modifier = Modifier.size(16.dp))
            }
            Text(
                text = notice.text.resolve(),
                style = MaterialTheme.typography.bodyMedium,
                color = when (notice.tone) {
                    NoticeTone.SUCCESS -> RaizGreen
                    NoticeTone.ERROR -> ERROR_RED
                    NoticeTone.NEUTRAL -> RaizBlack.copy(alpha = 0.7f)
                },
            )
        }
        val txHash = notice.txHash
        if (txHash != null) {
            TextButton(onClick = { onOpenTx(txHash) }) {
                Icon(
                    imageVector = Icons.Outlined.OpenInNew,
                    contentDescription = null,
                    modifier = Modifier
                        .padding(end = 6.dp)
                        .size(16.dp),
                    tint = RaizGreen,
                )
                Text(
                    text = stringResource(R.string.governance_card_view_tx),
                    style = MaterialTheme.typography.bodyMedium,
                    color = RaizGreen,
                )
            }
        }
    }
}

@Composable
private fun CardButtons(
    action: CardAction,
    onVote: (Boolean) -> Unit,
    onExecute: () -> Unit,
    onTally: () -> Unit,
) {
    when (action) {
        CardAction.VOTE, CardAction.VOTED -> {
            val voted = action == CardAction.VOTED
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { onVote(true) },
                    enabled = !voted,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = RaizGreen,
                        contentColor = RaizWhite,
                        disabledContainerColor = RaizGreen.copy(alpha = 0.4f),
                        disabledContentColor = RaizWhite.copy(alpha = 0.7f),
                    ),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    if (!voted) {
                        Icon(Icons.Outlined.ThumbUp, contentDescription = null)
                        Spacer(modifier = Modifier.size(6.dp))
                    }
                    Text(
                        stringResource(if (voted) R.string.governance_card_voted else R.string.governance_card_vote_for),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
                Button(
                    onClick = { onVote(false) },
                    enabled = !voted,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = RaizBlack,
                        contentColor = RaizWhite,
                        disabledContainerColor = RaizBlack.copy(alpha = 0.4f),
                        disabledContentColor = RaizWhite.copy(alpha = 0.7f),
                    ),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    if (!voted) {
                        Icon(Icons.Outlined.ThumbDown, contentDescription = null)
                        Spacer(modifier = Modifier.size(6.dp))
                    }
                    Text(
                        stringResource(if (voted) R.string.governance_card_voted else R.string.governance_card_vote_against),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
        CardAction.EXECUTE -> WideButton(
            text = stringResource(R.string.governance_card_execute),
            color = RaizPurple,
            onClick = onExecute,
        )
        CardAction.TALLY -> WideButton(
            text = stringResource(R.string.governance_card_tally),
            color = RaizBlack,
            onClick = onTally,
        )
        CardAction.NONE -> Unit
    }
}

@Composable
private fun WideButton(text: String, color: Color, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        colors = ButtonDefaults.buttonColors(containerColor = color, contentColor = RaizWhite),
        shape = RoundedCornerShape(10.dp),
    ) {
        Icon(Icons.Outlined.Gavel, contentDescription = null)
        Spacer(modifier = Modifier.size(6.dp))
        Text(text, style = MaterialTheme.typography.labelLarge)
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Estados especiales
// ─────────────────────────────────────────────────────────────────────────────

private val ERROR_RED = Color(0xFFB00020)

@Composable
private fun LoadingBox(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        CircularProgressIndicator(color = RaizGreen)
    }
}

@Composable
private fun EmptyBox(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.HowToVote,
                contentDescription = null,
                tint = RaizPurple.copy(alpha = 0.4f),
                modifier = Modifier.size(56.dp),
            )
            Text(
                text = stringResource(R.string.governance_proposals_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = RaizBlack.copy(alpha = 0.6f),
            )
            Text(
                text = stringResource(R.string.governance_proposals_empty_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = RaizBlack.copy(alpha = 0.4f),
            )
        }
    }
}

@Composable
private fun ErrorBox(error: UiText, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(R.string.governance_proposals_error, error.resolve()),
            style = MaterialTheme.typography.bodyMedium,
            color = RaizBlack.copy(alpha = 0.7f),
        )
    }
}

/**
 * Banner cuando la wallet no tiene credencial de residente: se obtiene canjeando un código de
 * invitación, y el botón abre esa pantalla (`ui/invite/`). El territorio sale de la invitación.
 */
@Composable
private fun PendingRegistrationBox(
    onRedeemInvite: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(RaizYellow.copy(alpha = 0.15f))
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                imageVector = Icons.Outlined.Info,
                contentDescription = null,
                tint = RaizBlack.copy(alpha = 0.5f),
                modifier = Modifier.size(40.dp),
            )
            Text(
                text = stringResource(R.string.governance_pending_title),
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = RaizBlack,
            )
            Text(
                text = stringResource(R.string.governance_pending_body),
                style = MaterialTheme.typography.bodyMedium,
                color = RaizBlack.copy(alpha = 0.7f),
            )

            Spacer(modifier = Modifier.size(4.dp))

            Button(
                onClick = onRedeemInvite,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = RaizPurple,
                    contentColor = RaizWhite,
                ),
                shape = RoundedCornerShape(14.dp),
            ) {
                Icon(Icons.Outlined.HowToVote, contentDescription = null)
                Spacer(modifier = Modifier.size(8.dp))
                Text(
                    stringResource(R.string.governance_pending_redeem),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}
