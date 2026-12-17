package com.raiz.app.ui.dashboard

import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Storefront
import androidx.compose.material.icons.outlined.TrendingUp
import androidx.compose.material.icons.outlined.Verified
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import com.raiz.app.ui.util.StellarExpert
import androidx.compose.material.icons.outlined.HowToVote
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import com.raiz.app.R
import com.raiz.app.data.chain.ContractsV2
import com.raiz.app.ui.i18n.resolve
import com.raiz.app.ui.i18n.usdcText
import com.raiz.app.ui.territory.TerritoryChips
import com.raiz.app.ui.theme.RaizBlack
import com.raiz.app.ui.theme.RaizGrayLight
import com.raiz.app.ui.theme.RaizGreen
import com.raiz.app.ui.theme.RaizPurple
import com.raiz.app.ui.theme.RaizWhite
import com.raiz.app.ui.theme.RaizYellow

/**
 * Prefijos de las claves de las filas de propuestas y de ejecuciones en la lista perezosa
 * (`items(key = …)`): separan las dos listas y no se muestran (excepciones `const` en
 * `android/i18n-exceptions.txt`).
 */
private object DashboardListKeys {
    const val PROPOSAL = "prop-"
    const val EXECUTION = "exec-"
}

/** Rojo de los mensajes de error. */
private val ErrorRed = Color(0xFFB00020)

/**
 * Sexta pantalla del spec — Dashboard de transparencia pública.
 *
 * Sin login (accesible desde Welcome). Muestra para cada territorio, con los contratos de v2 (C6):
 *   - Cifras del Pool (fondo, total recaudado, pagos, comercios) y ejecuciones del Treasury.
 *   - Barra apilada: % usado del fondo (ejecuciones) vs % disponible.
 *   - Las propuestas activas y las que se aprobaron y nadie ejecutó, con sus botones.
 *   - Lista de ejecuciones registradas en Treasury. Cada una enlaza a su
 *     transacción REAL en Stellar Expert cuando el hash se conoce (evento
 *     `execution_v2` del RPC o capturado al ejecutar desde esta app); si no,
 *     se marca como "histórica" sin link (D2 del SOW).
 *
 * Selector de territorio en chips arriba: los que registra el Pool, con su nombre en la cadena.
 */
@Composable
fun DashboardScreen(
    onBack: () -> Unit,
    onOpenYield: () -> Unit = {},
    viewModel: DashboardViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsState()
    // El Credential Manager la necesita para que una wallet passkey firme.
    val activity = LocalContext.current as? Activity

    Scaffold(containerColor = MaterialTheme.colorScheme.background) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            TopBar(
                title = stringResource(R.string.dashboard_bar_title),
                onBack = onBack,
                onRefresh = viewModel::refresh,
            )

            TerritoryChips(
                territories = state.territories.orEmpty(),
                selected = state.selectedTerritoryId,
                onSelect = { id -> if (id != null) viewModel.selectTerritory(id) },
                unselectedColor = RaizGrayLight.copy(alpha = 0.5f),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
            )

            // Entrada a "Tesorería que rinde" — siempre visible (no depende de
            // que carguen los datos on-chain del territorio).
            Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                YieldCta(onClick = onOpenYield)
            }

            val error = state.error
            when {
                state.territory != null -> DashboardBody(
                    state = state,
                    onCloseVoting = { viewModel.closeVoting(it, activity) },
                    onExecute = { viewModel.executeProposal(it, activity) },
                )
                state.loading -> LoadingState(PaddingValues(0.dp))
                state.noDeployment -> MessageState(stringResource(R.string.dashboard_no_deployment))
                error != null -> MessageState(stringResource(R.string.dashboard_load_error, error.resolve()))
                state.territories?.isEmpty() == true -> MessageState(stringResource(R.string.dashboard_territories_empty))
            }
        }
    }
}

@Composable
private fun TopBar(title: String, onBack: () -> Unit, onRefresh: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(Icons.Outlined.ArrowBack, contentDescription = stringResource(R.string.common_back), tint = RaizBlack)
        }
        Text(
            text = title,
            style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
            color = RaizBlack,
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = onRefresh) {
            Icon(Icons.Outlined.Refresh, contentDescription = stringResource(R.string.dashboard_bar_refresh), tint = RaizBlack)
        }
    }
}

@Composable
private fun DashboardBody(
    state: DashboardUiState,
    onCloseVoting: (Long) -> Unit,
    onExecute: (Long) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Refrescar no pudo releer el territorio: se dice, y lo de abajo es lo último que se leyó.
        state.error?.let { error ->
            item("error") { ErrorNote(stringResource(R.string.dashboard_load_error, error.resolve())) }
        }
        item("stats") { StatsGrid(state = state) }
        item("usage") { UsageBar(state = state) }
        // Sin participaciones no hay posición que enseñar; si no se pudieron leer, se dice.
        if (state.vaultShares != 0L) {
            item("vault-pos") { VaultPositionCard(shares = state.vaultShares, value = state.vaultValue) }
        }

        // ── Propuestas (con countdown + acciones trustless) ──────────
        item("proposals-title") {
            Text(
                text = state.activeCount?.let { stringResource(R.string.dashboard_proposals_title_count, it) }
                    ?: stringResource(R.string.dashboard_proposals_title),
                style = MaterialTheme.typography.labelLarge,
                color = RaizBlack,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        // Activas + las que esta sesión acaba de ejecutar o contar (para que la card
        // conserve el hash real aunque la propuesta ya no sea Active).
        val openCards = state.openCards
        if (state.proposalsLoadFailed) {
            // Un fallo de lectura no es "no hay propuestas".
            item("proposals-failed") { ErrorNote(stringResource(R.string.dashboard_proposals_load_failed)) }
        } else if (openCards.isEmpty()) {
            item("proposals-empty") { Note(stringResource(R.string.dashboard_proposals_empty)) }
        }
        items(openCards, key = { "${DashboardListKeys.PROPOSAL}${it.proposal.id}" }) { card ->
            ProposalRow(
                card = card,
                onCloseVoting = { onCloseVoting(card.proposal.id) },
                onExecute = { onExecute(card.proposal.id) },
            )
        }

        // ── Aprobadas que nadie ejecutó ──────────────────────────────
        // En cuanto alguien cierra el recuento salen de las activas: se buscan en los
        // eventos del RPC, que guarda unos 7 días. Nunca se afirma más que eso.
        val approvedCards = state.approvedCards
        item("approved-title") {
            Text(
                text = state.waitingCount?.let { stringResource(R.string.dashboard_approved_title_count, it) }
                    ?: stringResource(R.string.dashboard_approved_title),
                style = MaterialTheme.typography.labelLarge,
                color = RaizBlack,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        items(approvedCards, key = { "${DashboardListKeys.PROPOSAL}${it.proposal.id}" }) { card ->
            ProposalRow(
                card = card,
                onCloseVoting = { onCloseVoting(card.proposal.id) },
                onExecute = { onExecute(card.proposal.id) },
            )
        }
        item("approved-search") {
            Note(
                stringResource(
                    when (state.approvedSearch) {
                        ApprovedSearch.SEARCHING -> R.string.dashboard_approved_searching
                        ApprovedSearch.INCOMPLETE -> R.string.dashboard_approved_incomplete
                        ApprovedSearch.COMPLETE ->
                            if (approvedCards.isEmpty()) R.string.dashboard_approved_none else R.string.dashboard_approved_scope
                    },
                ),
            )
        }

        // ── Ejecuciones registradas ──────────────────────────────────
        item("executions-title") {
            Text(
                text = if (state.executionsLoadFailed) stringResource(R.string.dashboard_executions_title)
                else stringResource(R.string.dashboard_executions_title_count, state.executions.size),
                style = MaterialTheme.typography.labelLarge,
                color = RaizBlack,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        if (state.executionsLoadFailed) {
            // Un fallo de lectura NO es "0 ejecuciones": decirlo, no pintar un dato falso.
            item("exec-failed") { ErrorNote(stringResource(R.string.dashboard_executions_load_failed)) }
        } else if (state.executions.isEmpty()) {
            item("exec-empty") { Note(stringResource(R.string.dashboard_executions_empty)) }
        } else {
            items(state.executions, key = { "${DashboardListKeys.EXECUTION}${it.execution.proposalId}" }) { row ->
                ExecutionRow(row)
            }
        }

        // ── Contratos verificados (footer de transparencia) ──────────────
        state.contracts?.let { contracts ->
            item("contracts-title") {
                Text(
                    text = stringResource(R.string.dashboard_contracts_title),
                    style = MaterialTheme.typography.labelLarge,
                    color = RaizBlack,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            item("contracts") {
                ContratosCard(contracts)
            }
        }
    }
}

/** Un aviso de la lista: un estado vacío o el alcance de una búsqueda. */
@Composable
private fun Note(text: String) = Text(
    text = text,
    style = MaterialTheme.typography.bodyMedium,
    color = RaizBlack.copy(alpha = 0.6f),
    modifier = Modifier.padding(vertical = 8.dp),
)

/** Algo que no se pudo leer. */
@Composable
private fun ErrorNote(text: String) = Text(
    text = text,
    style = MaterialTheme.typography.bodyMedium,
    color = ErrorRed,
    modifier = Modifier.padding(vertical = 8.dp),
)

/** El enlace a una transacción en Stellar Expert. */
@Composable
private fun TransactionChip(txHash: String, leadingIcon: (@Composable () -> Unit)? = null) {
    val context = LocalContext.current
    AssistChip(
        onClick = { StellarExpert.open(context, StellarExpert.txUrl(txHash)) },
        label = {
            Text(
                stringResource(R.string.common_view_on_stellar_expert),
                style = MaterialTheme.typography.labelLarge,
                color = RaizWhite,
            )
        },
        leadingIcon = leadingIcon,
        trailingIcon = {
            Icon(Icons.Outlined.OpenInNew, contentDescription = null, tint = RaizWhite, modifier = Modifier.size(14.dp))
        },
        colors = AssistChipDefaults.assistChipColors(containerColor = RaizGreen),
        border = null,
    )
}

@Composable
private fun ProposalRow(
    card: ProposalCard,
    onCloseVoting: () -> Unit,
    onExecute: () -> Unit,
) {
    val proposal = card.proposal
    val action = card.action
    val submitting = action is ProposalActionState.Submitting
    val totalVotes = proposal.votesFor + proposal.votesAgainst

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(RaizWhite)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Header con id + título + monto
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(RaizPurple.copy(alpha = 0.15f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Outlined.HowToVote, contentDescription = null, tint = RaizPurple)
            }
            Spacer(modifier = Modifier.size(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = proposal.description,
                    style = MaterialTheme.typography.labelLarge,
                    color = RaizBlack,
                )
                Text(
                    text = stringResource(R.string.dashboard_proposal_requested, usdcText(proposal.amount), proposal.id),
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
                    color = RaizBlack.copy(alpha = 0.6f),
                )
            }
        }

        // Votos
        Text(
            text = stringResource(R.string.dashboard_proposal_votes, proposal.votesFor, proposal.votesAgainst),
            style = MaterialTheme.typography.bodyMedium,
            color = RaizBlack.copy(alpha = 0.6f),
        )
        LinearProgressIndicator(
            progress = {
                if (totalVotes == 0L) 0f
                else proposal.votesFor.toFloat() / totalVotes
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(5.dp)
                .clip(RoundedCornerShape(3.dp)),
            color = RaizGreen,
            trackColor = RaizGrayLight,
        )

        // Estado y countdown
        Text(
            text = when (card.phase) {
                ProposalPhase.PASSED -> stringResource(R.string.dashboard_proposal_status_passed)
                ProposalPhase.REJECTED -> stringResource(R.string.dashboard_proposal_status_rejected)
                ProposalPhase.EXECUTED -> stringResource(R.string.dashboard_proposal_status_executed)
                ProposalPhase.CLOSED_PASSING -> stringResource(R.string.dashboard_proposal_status_closed)
                ProposalPhase.CLOSED_SHORT -> stringResource(R.string.dashboard_proposal_status_closed_short)
                ProposalPhase.OPEN -> stringResource(R.string.dashboard_proposal_status_closes_in, formatCountdown(card.secondsToClose))
            },
            style = MaterialTheme.typography.bodyMedium,
            color = when (card.phase) {
                ProposalPhase.PASSED, ProposalPhase.CLOSED_PASSING, ProposalPhase.EXECUTED -> RaizGreen
                ProposalPhase.REJECTED -> ErrorRed
                ProposalPhase.OPEN, ProposalPhase.CLOSED_SHORT -> RaizBlack.copy(alpha = 0.7f)
            },
        )

        // Feedback de acción
        when (action) {
            ProposalActionState.Submitting -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(
                    color = RaizGreen,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(14.dp),
                )
                Spacer(modifier = Modifier.size(6.dp))
                Text(
                    stringResource(R.string.dashboard_proposal_sending),
                    style = MaterialTheme.typography.bodyMedium,
                    color = RaizBlack.copy(alpha = 0.7f),
                )
            }
            // Camino feliz D2: el hash es el de la transacción que envió ESTA app.
            is ProposalActionState.Sent -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    action.text.resolve(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (action.settled) RaizGreen else RaizBlack.copy(alpha = 0.7f),
                )
                TransactionChip(action.txHash)
            }
            is ProposalActionState.Failed -> Text(
                action.text.resolve(),
                style = MaterialTheme.typography.bodyMedium,
                color = ErrorRed,
            )
            null -> Unit
        }

        // Botones según estado: los decide proposalCard().
        if (card.canExecute) {
            Button(
                onClick = onExecute,
                enabled = !submitting,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = RaizGreen,
                    contentColor = RaizWhite,
                ),
                shape = RoundedCornerShape(10.dp),
            ) {
                Icon(Icons.Outlined.PlayArrow, contentDescription = null)
                Spacer(modifier = Modifier.size(8.dp))
                Text(stringResource(R.string.dashboard_proposal_execute), style = MaterialTheme.typography.labelLarge)
            }
        }
        // Registrar el resultado on-chain con `tally` para que la propuesta salga de
        // "activas": sin votos suficientes, o si la ejecución falló.
        if (card.canCloseVoting) {
            Button(
                onClick = onCloseVoting,
                enabled = !submitting,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = RaizYellow,
                    contentColor = RaizBlack,
                ),
                shape = RoundedCornerShape(10.dp),
            ) {
                Text(stringResource(R.string.dashboard_proposal_close_voting), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

/** Formato amigable de segundos → "3d 4h" / "12h 30m" / "5m", con las unidades de los recursos. */
@Composable
private fun formatCountdown(seconds: Long): String {
    val days = seconds / 86_400
    val hours = (seconds % 86_400) / 3_600
    val minutes = (seconds % 3_600) / 60
    return when {
        days > 0 -> stringResource(R.string.dashboard_proposal_countdown_days, days, hours)
        hours > 0 -> stringResource(R.string.dashboard_proposal_countdown_hours, hours, minutes)
        else -> stringResource(R.string.dashboard_proposal_countdown_minutes, minutes)
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Stats grid
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun StatsGrid(state: DashboardUiState) {
    val territory = state.territory ?: return
    // "—": no se pudo leer. Un cero es un dato.
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatTile(
                label = stringResource(R.string.dashboard_stats_pool_balance),
                value = state.poolBalance?.let { usdcText(it) } ?: "—",
                accent = RaizGreen,
                modifier = Modifier.weight(1f),
            )
            StatTile(
                label = stringResource(R.string.dashboard_stats_total_collected),
                value = usdcText(territory.totalCollected),
                accent = RaizPurple,
                modifier = Modifier.weight(1f),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatTile(
                label = stringResource(R.string.dashboard_stats_payments),
                value = territory.paymentCount.toString(),
                accent = RaizBlack,
                modifier = Modifier.weight(1f),
            )
            StatTile(
                label = stringResource(R.string.dashboard_stats_merchants),
                value = state.merchantCount?.toString() ?: "—",
                accent = RaizBlack,
                modifier = Modifier.weight(1f),
            )
        }
        StatTile(
            label = stringResource(R.string.dashboard_stats_executions),
            value = if (state.executionsLoadFailed) "—" else state.executions.size.toString(),
            accent = RaizYellow,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun StatTile(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(RaizWhite)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
            color = RaizBlack.copy(alpha = 0.6f),
        )
        Text(
            value,
            style = MaterialTheme.typography.headlineMedium.copy(
                fontWeight = FontWeight.Bold,
                fontSize = 22.sp,
            ),
            color = accent,
        )
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Barra de uso del fondo
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun UsageBar(state: DashboardUiState) {
    val used = state.usedPct
    val available = (100 - used).coerceAtLeast(0)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(RaizWhite)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            stringResource(R.string.dashboard_usage_title),
            style = MaterialTheme.typography.labelLarge,
            color = RaizBlack,
        )
        // Barra apilada: amarillo (ejecutado) + verde (disponible).
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(14.dp)
                .clip(RoundedCornerShape(7.dp))
                .background(RaizGrayLight),
        ) {
            if (used > 0) {
                Box(
                    modifier = Modifier
                        .weight(used.toFloat())
                        .fillMaxSize()
                        .background(RaizYellow),
                )
            }
            if (available > 0) {
                Box(
                    modifier = Modifier
                        .weight(available.toFloat())
                        .fillMaxSize()
                        .background(RaizGreen),
                )
            }
        }
        Row(modifier = Modifier.fillMaxWidth()) {
            Text(
                // Si get_execution_log falló, "0 USDC (0%)" sería un dato inventado.
                text = if (state.executionsLoadFailed) stringResource(R.string.dashboard_usage_executed_unavailable)
                else stringResource(R.string.dashboard_usage_executed, usdcText(state.totalExecuted), used),
                style = MaterialTheme.typography.bodyMedium,
                color = RaizBlack.copy(alpha = 0.7f),
                modifier = Modifier.weight(1f),
            )
            Text(
                text = if (state.executionsLoadFailed) stringResource(R.string.dashboard_usage_available_unavailable)
                else stringResource(R.string.dashboard_usage_available, available),
                style = MaterialTheme.typography.bodyMedium,
                color = RaizGreen,
            )
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Execution row (link a Stellar Expert)
// ─────────────────────────────────────────────────────────────────────────────

/**
 * Fila de ejecución (D2 del SOW): si conocemos el hash REAL de la transacción
 * (evento `execution_v2` del RPC o capturado por esta app al ejecutar), mostramos
 * el chip "Ver en Stellar Expert" que abre la tx. Si no, la ejecución es
 * "histórica": está en `get_execution_log` pero su evento ya salió de la
 * ventana de retención del RPC — y NUNCA inventamos un link.
 *
 * `Execution.refHash` es una referencia que calcula el contrato, no un tx hash: no se
 * muestra ni se enlaza.
 */
@Composable
private fun ExecutionRow(row: DashboardExecution) {
    val exec = row.execution
    val context = LocalContext.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(RaizWhite)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(RaizYellow.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Outlined.Storefront, contentDescription = null, tint = RaizYellow)
            }
            Spacer(modifier = Modifier.size(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.dashboard_execution_title, exec.proposalId),
                    style = MaterialTheme.typography.labelLarge,
                    color = RaizBlack,
                )
                Text(
                    text = "→ ${exec.recipient.take(8)}…${exec.recipient.takeLast(6)}",
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                    ),
                    color = RaizBlack.copy(alpha = 0.5f),
                    modifier = Modifier.clickable {
                        StellarExpert.open(context, StellarExpert.addressUrl(exec.recipient))
                    },
                )
            }
            Text(
                text = usdcText(exec.amount),
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                color = RaizGreen,
            )
        }

        when (val link = row.link) {
            is ExecutionLink.Known -> {
                // Hash en su propia línea, encima del chip: probado en Moto G04 (720 px), al
                // lado del chip no cabe y se cortaba por la derecha.
                Text(
                    // Procedencia a la vista: "archivo" = hash real tomado del índice versionado
                    // (el evento ya caducó en el RPC); sin sufijo = evento del RPC o envío de esta app.
                    // Textos medidos en Moto G04 (720 px, mono 12 sp ≈ 43 caracteres por línea).
                    text = stringResource(
                        if (link.fromArchive) R.string.dashboard_execution_tx_archive else R.string.dashboard_execution_tx,
                        link.txHash.take(8),
                        link.txHash.takeLast(6),
                    ),
                    maxLines = 1,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                    ),
                    color = RaizBlack.copy(alpha = 0.6f),
                )
                TransactionChip(link.txHash) {
                    Icon(Icons.Outlined.Verified, contentDescription = null, tint = RaizWhite, modifier = Modifier.size(16.dp))
                }
            }
            ExecutionLink.Searching -> NoLink(stringResource(R.string.dashboard_execution_searching))
            ExecutionLink.Unavailable -> NoLink(stringResource(R.string.dashboard_execution_rpc_unavailable))
            ExecutionLink.Historical -> NoLink(stringResource(R.string.dashboard_execution_historical))
        }
    }
}

/** Por qué una ejecución no enlaza a su transacción. */
@Composable
private fun NoLink(text: String) = Text(
    text = text,
    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
    color = RaizBlack.copy(alpha = 0.55f),
)

// ─────────────────────────────────────────────────────────────────────────────
// Contratos verificados
// ─────────────────────────────────────────────────────────────────────────────

/**
 * Card footer de transparencia: lista los 5 contratos Soroban del despliegue de v2 con
 * su dirección C… truncada y un enlace a Stellar Expert para cada uno.
 */
@Composable
private fun ContratosCard(contracts: ContractsV2) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(RaizWhite)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        ContratoFila(nombre = stringResource(R.string.dashboard_contracts_pool), address = contracts.pool.id)
        ContratoFila(nombre = stringResource(R.string.dashboard_contracts_governance), address = contracts.governance.id)
        ContratoFila(nombre = stringResource(R.string.dashboard_contracts_treasury), address = contracts.treasury.id)
        ContratoFila(nombre = stringResource(R.string.dashboard_contracts_rewards), address = contracts.rewards.id)
        ContratoFila(nombre = stringResource(R.string.dashboard_contracts_yield_adapter), address = contracts.yieldAdapter.id)
    }
}

@Composable
private fun ContratoFila(nombre: String, address: String) {
    val context = LocalContext.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable { StellarExpert.open(context, StellarExpert.contractUrl(address)) }
            .padding(vertical = 6.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = nombre,
            style = MaterialTheme.typography.bodyMedium,
            color = RaizBlack.copy(alpha = 0.7f),
            modifier = Modifier.weight(1f),
        )
        Text(
            text = "${address.take(8)}…${address.takeLast(6)}",
            style = MaterialTheme.typography.bodyMedium.copy(
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
            ),
            color = RaizPurple,
        )
        Spacer(modifier = Modifier.size(4.dp))
        Icon(
            imageVector = Icons.Outlined.OpenInNew,
            contentDescription = stringResource(R.string.dashboard_contracts_open, nombre),
            tint = RaizPurple,
            modifier = Modifier.size(14.dp),
        )
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Helpers
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun LoadingState(padding: PaddingValues) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(padding),
        contentAlignment = Alignment.Center,
    ) { CircularProgressIndicator(color = RaizGreen) }
}

/** Sin nada que enseñar del territorio: por qué. */
@Composable
private fun MessageState(message: String) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            message,
            color = RaizBlack.copy(alpha = 0.7f),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

/** Tarjeta de entrada a la pantalla "Tesorería que rinde" (Blend v2). */
@Composable
private fun YieldCta(onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(RaizGreen)
            .clickable(onClick = onClick)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(RaizWhite.copy(alpha = 0.18f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Outlined.TrendingUp, contentDescription = null, tint = RaizWhite)
        }
        Spacer(modifier = Modifier.size(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.dashboard_yield_title),
                style = MaterialTheme.typography.labelLarge,
                color = RaizWhite,
            )
            Text(
                text = stringResource(R.string.dashboard_yield_subtitle),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
                color = RaizWhite.copy(alpha = 0.85f),
            )
        }
        Icon(Icons.Outlined.OpenInNew, contentDescription = null, tint = RaizWhite)
    }
}

/**
 * Camino A: posición del fondo del territorio en Blend v2, vía yield_adapter (cross-contract): lo que
 * valen hoy sus participaciones ([value], si se pudo leer) y cuántas son ([shares], que no son USDC;
 * `null`: no se pudieron leer).
 */
@Composable
private fun VaultPositionCard(shares: Long?, value: Long?) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(RaizPurple.copy(alpha = 0.10f))
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(RaizGreen.copy(alpha = 0.15f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Outlined.TrendingUp, contentDescription = null, tint = RaizGreen)
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.dashboard_vault_title),
                style = MaterialTheme.typography.labelLarge,
                color = RaizBlack,
            )
            listOfNotNull(
                value?.let { stringResource(R.string.dashboard_vault_message, usdcText(it)) },
                shares?.let { stringResource(R.string.dashboard_vault_shares, it) }
                    ?: stringResource(R.string.dashboard_vault_unavailable),
            ).forEach { line ->
                Text(
                    text = line,
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
                    color = RaizBlack.copy(alpha = 0.6f),
                )
            }
        }
    }
}
