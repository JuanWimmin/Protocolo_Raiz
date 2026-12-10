package com.raiz.app.ui.dashboard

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
import androidx.compose.runtime.remember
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
import com.raiz.app.data.model.Execution
import com.raiz.app.data.model.Proposal
import com.raiz.app.data.model.ProposalStatus
import com.raiz.app.ui.i18n.UiText
import com.raiz.app.ui.i18n.resolve
import com.raiz.app.ui.i18n.usdcText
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

/**
 * Sexta pantalla del spec — Dashboard de transparencia pública.
 *
 * Sin login (accesible desde Welcome). Muestra para cada barrio:
 *   - Stats del Pool (pool_balance / total_collected / tx_count / unique_tourists).
 *   - Barra apilada: % usado del fondo (ejecuciones) vs % disponible.
 *   - Lista de ejecuciones registradas en Treasury. Cada una enlaza a su
 *     transacción REAL en Stellar Expert cuando el hash se conoce (evento
 *     `execution` del RPC o capturado al ejecutar desde esta app); si no,
 *     se marca como "histórica" sin link (D2 del SOW).
 *
 * Selector de barrio en chips arriba.
 */
@Composable
fun DashboardScreen(
    onBack: () -> Unit,
    onOpenYield: () -> Unit = {},
    viewModel: DashboardViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsState()
    val nowUnix = remember { System.currentTimeMillis() / 1000L }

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

            BarrioSelector(
                barrios = state.barriosMeta,
                selected = state.selectedBarrioId,
                onSelect = viewModel::selectBarrio,
            )

            // Entrada a "Tesorería que rinde" — siempre visible (no depende de
            // que carguen los datos on-chain del barrio).
            Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                YieldCta(onClick = onOpenYield)
            }

            when {
                state.loading && state.barrio == null -> LoadingState(PaddingValues(0.dp))
                state.error != null && state.barrio == null -> ErrorState(state.error!!)
                state.barrio != null -> DashboardBody(
                    state = state,
                    nowUnix = nowUnix,
                    onCloseVoting = viewModel::closeVoting,
                    onExecute = viewModel::executeProposal,
                )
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
private fun BarrioSelector(
    barrios: List<Pair<String, String>>,
    selected: String,
    onSelect: (String) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        barrios.forEach { (id, name) ->
            AssistChip(
                onClick = { onSelect(id) },
                label = {
                    Text(
                        name,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (id == selected) RaizWhite else RaizBlack,
                    )
                },
                colors = AssistChipDefaults.assistChipColors(
                    containerColor = if (id == selected) RaizGreen else RaizGrayLight.copy(alpha = 0.5f),
                ),
                border = null,
            )
        }
    }
}

@Composable
private fun DashboardBody(
    state: DashboardUiState,
    nowUnix: Long,
    onCloseVoting: (Long) -> Unit,
    onExecute: (Long) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item("stats") { StatsGrid(state = state) }
        item("usage") { UsageBar(state = state) }
        if (state.vaultSharesStroops > 0L) {
            item("vault-pos") { VaultPositionCard(state.vaultSharesStroops) }
        }

        // ── Propuestas (con countdown + acciones trustless) ──────────
        item("proposals-title") {
            Text(
                text = stringResource(R.string.dashboard_proposals_title, state.proposals.size),
                style = MaterialTheme.typography.labelLarge,
                color = RaizBlack,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        // visibleProposals = activas + las que esta sesión acaba de ejecutar (para
        // que la card conserve el hash real aunque la propuesta ya no sea Active).
        val visibleProposals = state.visibleProposals
        if (visibleProposals.isEmpty()) {
            item("proposals-empty") {
                Text(
                    text = stringResource(R.string.dashboard_proposals_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = RaizBlack.copy(alpha = 0.6f),
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            }
        } else {
            items(visibleProposals, key = { "${DashboardListKeys.PROPOSAL}${it.id}" }) { p ->
                ProposalRow(
                    proposal = p,
                    nowUnix = nowUnix,
                    action = state.proposalAction[p.id],
                    onCloseVoting = { onCloseVoting(p.id) },
                    onExecute = { onExecute(p.id) },
                )
            }
        }

        // ── Ejecuciones registradas ──────────────────────────────────
        item("executions-title") {
            Column(modifier = Modifier.padding(top = 8.dp)) {
                Text(
                    text = if (state.executionsLoadFailed) stringResource(R.string.dashboard_executions_title)
                    else stringResource(R.string.dashboard_executions_title_count, state.executions.size),
                    style = MaterialTheme.typography.labelLarge,
                    color = RaizBlack,
                )
                if (state.executions.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.dashboard_executions_verifiable, state.verifiedExecutions),
                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
                        color = RaizBlack.copy(alpha = 0.55f),
                    )
                }
            }
        }
        if (state.executionsLoadFailed) {
            // Un fallo de lectura NO es "0 ejecuciones": decirlo, no pintar un dato falso.
            item("exec-failed") {
                Text(
                    text = stringResource(R.string.dashboard_executions_load_failed),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color(0xFFB00020),
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            }
        } else if (state.executions.isEmpty()) {
            item("exec-empty") {
                Text(
                    text = stringResource(R.string.dashboard_executions_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = RaizBlack.copy(alpha = 0.6f),
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            }
        } else {
            items(state.executions, key = { "${DashboardListKeys.EXECUTION}${it.proposalId}" }) { exec ->
                ExecutionRow(
                    exec = exec,
                    eventsOk = state.executionEventsOk,
                    eventsLoading = state.executionEventsLoading,
                )
            }
        }

        // ── Contratos verificados (footer de transparencia) ──────────────
        if (state.contractPool.isNotBlank()) {
            item("contracts-title") {
                Text(
                    text = stringResource(R.string.dashboard_contracts_title),
                    style = MaterialTheme.typography.labelLarge,
                    color = RaizBlack,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            item("contracts") {
                ContratosCard(state = state)
            }
        }
    }
}

@Composable
private fun ProposalRow(
    proposal: Proposal,
    nowUnix: Long,
    action: ProposalActionState?,
    onCloseVoting: () -> Unit,
    onExecute: () -> Unit,
) {
    val secondsToClose = (proposal.closesAt - nowUnix).coerceAtLeast(0L)
    val closed = proposal.closesAt <= nowUnix
    val isPassed = proposal.status == ProposalStatus.PASSED
    // `list_active_proposals` solo devuelve propuestas Active: si se exigiera Passed,
    // "Ejecutar" sería inalcanzable (tras el tally la propuesta desaparece de la lista).
    // El Treasury hace el tally dentro de `execute_proposal`, así que una propuesta
    // cerrada y aún Active se puede ejecutar directamente.
    val closedActive = closed && proposal.status == ProposalStatus.ACTIVE
    val canExecute = isPassed || closedActive
    val executedHere = action is ProposalActionState.Ok && action.txHash != null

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
                    text = stringResource(R.string.dashboard_proposal_requested, usdcText(proposal.amountStroops), proposal.id),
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
                if (proposal.totalVotes == 0) 0f
                else proposal.votesFor.toFloat() / proposal.totalVotes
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
            text = when {
                isPassed -> stringResource(R.string.dashboard_proposal_status_passed)
                proposal.status == ProposalStatus.REJECTED -> stringResource(R.string.dashboard_proposal_status_rejected)
                proposal.status == ProposalStatus.EXECUTED -> stringResource(R.string.dashboard_proposal_status_executed)
                closedActive -> stringResource(R.string.dashboard_proposal_status_closed)
                else -> stringResource(R.string.dashboard_proposal_status_closes_in, formatCountdown(secondsToClose))
            },
            style = MaterialTheme.typography.bodyMedium,
            color = when {
                isPassed || closedActive || proposal.status == ProposalStatus.EXECUTED -> RaizGreen
                proposal.status == ProposalStatus.REJECTED -> Color(0xFFB00020)
                else -> RaizBlack.copy(alpha = 0.7f)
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
            is ProposalActionState.Ok -> {
                val txHash = action.txHash
                if (txHash == null) {
                    Text(
                        stringResource(R.string.dashboard_proposal_confirmed),
                        style = MaterialTheme.typography.bodyMedium,
                        color = RaizGreen,
                    )
                } else {
                    // Camino feliz D2: el hash lo devolvió el sendTransaction de ESTA app.
                    val context = LocalContext.current
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            stringResource(R.string.dashboard_proposal_executed_tx, txHash.take(8), txHash.takeLast(6)),
                            style = MaterialTheme.typography.bodyMedium,
                            color = RaizGreen,
                        )
                        AssistChip(
                            onClick = { StellarExpert.open(context, StellarExpert.txUrl(txHash)) },
                            label = {
                                Text(
                                    stringResource(R.string.common_view_on_stellar_expert),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = RaizWhite,
                                )
                            },
                            trailingIcon = {
                                Icon(Icons.Outlined.OpenInNew, contentDescription = null, tint = RaizWhite, modifier = Modifier.size(14.dp))
                            },
                            colors = AssistChipDefaults.assistChipColors(containerColor = RaizGreen),
                            border = null,
                        )
                    }
                }
            }
            is ProposalActionState.Failed -> Text(
                action.text.resolve(),
                style = MaterialTheme.typography.bodyMedium,
                color = Color(0xFFB00020),
            )
            null -> Unit
        }

        // Botón según estado
        when {
            canExecute && !executedHere -> Button(
                onClick = onExecute,
                enabled = action !is ProposalActionState.Submitting,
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
            else -> Unit
        }
        // Secundario: si la ejecución falló (p. ej. sin quórum), permitir registrar el
        // resultado on-chain con `tally` para que la propuesta salga de "activas".
        when {
            closedActive && action is ProposalActionState.Failed -> Button(
                onClick = onCloseVoting,
                enabled = action !is ProposalActionState.Submitting,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = RaizYellow,
                    contentColor = RaizBlack,
                ),
                shape = RoundedCornerShape(10.dp),
            ) {
                Text(stringResource(R.string.dashboard_proposal_close_voting), style = MaterialTheme.typography.labelLarge)
            }
            else -> Unit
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
    val barrio = state.barrio ?: return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatTile(
                label = stringResource(R.string.dashboard_stats_pool_balance),
                value = usdcText(barrio.poolBalanceStroops),
                accent = RaizGreen,
                modifier = Modifier.weight(1f),
            )
            StatTile(
                label = stringResource(R.string.dashboard_stats_total_collected),
                value = usdcText(barrio.totalCollectedStroops),
                accent = RaizPurple,
                modifier = Modifier.weight(1f),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatTile(
                label = stringResource(R.string.dashboard_stats_payments),
                value = barrio.txCount.toString(),
                accent = RaizBlack,
                modifier = Modifier.weight(1f),
            )
            // Visitantes únicos del contrato v1: los quita la pista C, no este bloque de textos.
            StatTile(
                label = stringResource(R.string.dashboard_stats_unique_payers),
                value = barrio.uniqueTourists.toString(),
                accent = RaizBlack,
                modifier = Modifier.weight(1f),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatTile(
                label = stringResource(R.string.dashboard_stats_merchants),
                value = state.merchantCount.toString(),
                accent = RaizBlack,
                modifier = Modifier.weight(1f),
            )
            StatTile(
                label = stringResource(R.string.dashboard_stats_executions),
                value = if (state.executionsLoadFailed) "—" else state.executions.size.toString(),
                accent = RaizYellow,
                modifier = Modifier.weight(1f),
            )
        }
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
    val executedStroops = state.totalExecutedStroops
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
                else stringResource(R.string.dashboard_usage_executed, usdcText(executedStroops), used),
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
 * (evento `execution` del RPC o capturado por esta app al ejecutar), mostramos
 * el chip "Ver en Stellar Expert" que abre la tx. Si no, la ejecución es
 * "histórica": está en `get_execution_log` pero su evento ya salió de la
 * ventana de retención del RPC — y NUNCA inventamos un link.
 *
 * `Execution.txHash` (sha256 determinístico del contrato) es un ID de
 * auditoría, no un tx hash: no se muestra como tal.
 */
@Composable
private fun ExecutionRow(exec: Execution, eventsOk: Boolean, eventsLoading: Boolean) {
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
                text = usdcText(exec.amountStroops),
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                color = RaizGreen,
            )
        }

        val realHash = exec.realTxHash
        if (realHash != null) {
            // Hash en su propia línea, encima del chip: probado en Moto G04 (720 px), al
            // lado del chip no cabe y se cortaba por la derecha.
            Text(
                // Procedencia a la vista: "archivo" = hash real tomado del índice versionado
                // (el evento ya caducó en el RPC); sin sufijo = evento del RPC o envío de esta app.
                // Textos medidos en Moto G04 (720 px, mono 12 sp ≈ 43 caracteres por línea).
                text = stringResource(
                    if (exec.realTxHashFromArchive) R.string.dashboard_execution_verified_archive
                    else R.string.dashboard_execution_verified,
                    realHash.take(8),
                    realHash.takeLast(6),
                ),
                maxLines = 1,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                ),
                color = RaizBlack.copy(alpha = 0.6f),
            )
            AssistChip(
                onClick = { StellarExpert.open(context, StellarExpert.txUrl(realHash)) },
                label = {
                    Text(
                        stringResource(R.string.common_view_on_stellar_expert),
                        style = MaterialTheme.typography.labelLarge,
                        color = RaizWhite,
                    )
                },
                leadingIcon = {
                    Icon(Icons.Outlined.Verified, contentDescription = null, tint = RaizWhite, modifier = Modifier.size(16.dp))
                },
                trailingIcon = {
                    Icon(Icons.Outlined.OpenInNew, contentDescription = null, tint = RaizWhite, modifier = Modifier.size(14.dp))
                },
                colors = AssistChipDefaults.assistChipColors(containerColor = RaizGreen),
                border = null,
            )
        } else {
            // Solo una ejecución reciente puede tener aún su evento en el RPC (~7 días):
            // las antiguas son "históricas" desde el primer momento, no "buscando".
            val couldHaveEvent = exec.executedAt >= System.currentTimeMillis() / 1000L - 8L * 24 * 3600
            Text(
                text = when {
                    eventsLoading && couldHaveEvent -> stringResource(R.string.dashboard_execution_searching)
                    !eventsOk -> stringResource(R.string.dashboard_execution_rpc_unavailable)
                    else -> stringResource(R.string.dashboard_execution_historical)
                },
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
                color = RaizBlack.copy(alpha = 0.55f),
            )
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Contratos verificados
// ─────────────────────────────────────────────────────────────────────────────

/**
 * Card footer de transparencia: lista los 5 contratos Soroban desplegados con
 * su dirección C… truncada y un enlace a Stellar Expert para cada uno.
 * Solo se muestra si [DashboardUiState.contractPool] no está vacío (deployments cargados).
 */
@Composable
private fun ContratosCard(state: DashboardUiState) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(RaizWhite)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        ContratoFila(nombre = stringResource(R.string.dashboard_contracts_pool), address = state.contractPool)
        ContratoFila(nombre = stringResource(R.string.dashboard_contracts_governance), address = state.contractGovernance)
        ContratoFila(nombre = stringResource(R.string.dashboard_contracts_treasury), address = state.contractTreasury)
        ContratoFila(nombre = stringResource(R.string.dashboard_contracts_rewards), address = state.contractRewards)
        ContratoFila(nombre = stringResource(R.string.dashboard_contracts_yield_adapter), address = state.contractYieldAdapter)
    }
}

@Composable
private fun ContratoFila(nombre: String, address: String) {
    if (address.isBlank()) return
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

@Composable
private fun ErrorState(message: UiText) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            stringResource(R.string.dashboard_load_error, message.resolve()),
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

/** Camino A: posición del fondo del barrio en Blend v2, vía yield_adapter (cross-contract). */
@Composable
private fun VaultPositionCard(vaultStroops: Long) {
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
            Text(
                text = stringResource(R.string.dashboard_vault_message, usdcText(vaultStroops)),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
                color = RaizBlack.copy(alpha = 0.6f),
            )
        }
    }
}
