package com.raiz.app.ui.treasury

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.TrendingUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import com.raiz.app.R
import com.raiz.app.ui.i18n.UiText
import com.raiz.app.ui.i18n.resolve
import com.raiz.app.ui.i18n.usdcText
import com.raiz.app.ui.theme.RaizBlack
import com.raiz.app.ui.theme.RaizError
import com.raiz.app.ui.theme.RaizGreen
import com.raiz.app.ui.theme.RaizPurple
import com.raiz.app.ui.theme.RaizWhite
import com.raiz.app.ui.theme.RaizYellow

/**
 * Pantalla "Tesorería que rinde" (F1: Blend v2 directo vía `yield_adapter`).
 *
 * Muestra:
 *  1. Tarjeta de contexto del pool Blend (APY estimado del adapter, TVL y
 *     utilización de TODO el pool — no solo la posición de RAÍZ).
 *  2. Lista per-barrio: posición de cada uno de los 3 barrios del demo en la
 *     fuente de yield (depositado, valor actual, rendimiento).
 *  3. Sección secundaria "Mover fondos (admin)": deposit/withdraw del fondo
 *     ocioso de un barrio, vía Pool (único camino desde F1).
 */
@Composable
fun YieldScreen(
    onBack: () -> Unit,
    viewModel: YieldViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsState()

    Scaffold(containerColor = MaterialTheme.colorScheme.background) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            TopBar(onBack = onBack, onRefresh = viewModel::refresh)

            val error = state.error
            when {
                state.loading && state.reserveStats == null -> CenteredLoader()
                error != null && state.reserveStats == null -> ErrorBox(error)
                else -> Body(state = state, viewModel = viewModel)
            }
        }
    }
}

// ── Barra superior ───────────────────────────────────────────────────────────

@Composable
private fun TopBar(onBack: () -> Unit, onRefresh: () -> Unit) {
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
            text = stringResource(R.string.treasury_yield_title),
            style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
            color = RaizBlack,
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = onRefresh) {
            Icon(Icons.Outlined.Refresh, contentDescription = stringResource(R.string.treasury_yield_refresh), tint = RaizBlack)
        }
    }
}

// ── Cuerpo principal ─────────────────────────────────────────────────────────

@Composable
private fun Body(state: YieldUiState, viewModel: YieldViewModel) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. Tarjeta de contexto del pool Blend
        VaultGlobalCard(state = state)

        // 2. Posición por barrio
        SectionLabel(texto = stringResource(R.string.treasury_position_section))

        if (state.barriosYield.isEmpty()) {
            // Solo ocurre si todos los getVaultShares fallaron (red caída, etc.)
            Text(
                text = stringResource(R.string.treasury_position_error),
                style = MaterialTheme.typography.bodyMedium,
                color = RaizBlack.copy(alpha = 0.5f),
            )
        } else {
            state.barriosYield.forEach { item ->
                BarrioYieldCard(item = item)
            }
        }

        // 3. Mover fondos (admin), por barrio
        SectionLabel(texto = stringResource(R.string.treasury_action_section))
        ActionCard(state = state, viewModel = viewModel)

        // Nota informativa al pie: fuente y riesgo del yield, visibles a propósito.
        Text(
            text = stringResource(R.string.treasury_yield_footer),
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
            color = RaizBlack.copy(alpha = 0.55f),
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
        )
    }
}

// ── Tarjeta global del vault ─────────────────────────────────────────────────

/**
 * Muestra el contexto del pool USDC de Blend v2 (TestnetV2): APY estimado
 * del `yield_adapter`, TVL y utilización de TODO el pool Blend (no solo la
 * posición de RAÍZ — el pool es compartido con otros protocolos).
 */
@Composable
private fun VaultGlobalCard(state: YieldUiState) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(RaizBlack)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Encabezado: pool Blend + badge APY
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column {
                Text(
                    text = stringResource(R.string.treasury_pool_title),
                    style = MaterialTheme.typography.bodyMedium,
                    color = RaizWhite.copy(alpha = 0.7f),
                )
                Text(
                    text = stringResource(R.string.treasury_pool_subtitle),
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 11.sp),
                    color = RaizWhite.copy(alpha = 0.45f),
                )
            }
            ApyBadge(apyBps = state.apyBps)
        }

        // TVL y utilización del pool Blend en fila
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // TVL del pool Blend (todo el pool, no solo RAÍZ)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.treasury_pool_tvl_label),
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 11.sp),
                    color = RaizWhite.copy(alpha = 0.5f),
                )
                Text(
                    text = usdcText(state.reserveStats?.tvlStroops ?: 0L),
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                    ),
                    color = RaizYellow,
                )
            }
            // Utilización (pasivos/activos del pool)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.treasury_pool_utilization_label),
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 11.sp),
                    color = RaizWhite.copy(alpha = 0.5f),
                )
                Text(
                    text = stringResource(
                        R.string.treasury_pool_utilization,
                        (state.reserveStats?.utilizationBps ?: 0) / 100.0,
                    ),
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                    ),
                    color = RaizWhite,
                )
            }
        }

        // Estrategia + riesgo visible
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.TrendingUp,
                contentDescription = null,
                tint = RaizGreen,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = stringResource(R.string.treasury_pool_risk),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 11.sp),
                color = RaizWhite.copy(alpha = 0.55f),
            )
        }
    }
}

@Composable
private fun ApyBadge(apyBps: Int?) {
    val label = if (apyBps != null) {
        stringResource(R.string.treasury_pool_apy, apyBps / 100.0)
    } else {
        stringResource(R.string.treasury_pool_apy_unknown)
    }
    Column(horizontalAlignment = Alignment.End) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(RaizGreen)
                .padding(horizontal = 12.dp, vertical = 6.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                color = RaizWhite,
            )
        }
        Text(
            text = stringResource(R.string.treasury_pool_apy_note),
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 9.sp),
            color = RaizWhite.copy(alpha = 0.45f),
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

// ── Card por barrio ──────────────────────────────────────────────────────────

/**
 * Muestra la posición de un barrio en el vault: depositado, valor actual y
 * rendimiento (en verde). Los valores difieren entre barrios según las shares
 * que cada uno tenga acumuladas on-chain.
 */
@Composable
private fun BarrioYieldCard(item: BarrioYieldItem) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(RaizWhite)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Nombre del barrio con acento púrpura izquierdo (borde decorativo via padding)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(width = 3.dp, height = 18.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(RaizPurple),
            )
            Text(
                text = item.nombre,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                color = RaizBlack,
            )
        }

        // Tres métricas en fila: depositado | valor actual | rendimiento
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BarrioYieldStat(
                label = stringResource(R.string.treasury_position_deposited),
                value = usdcText(item.depositadoStroops),
                valueColor = RaizBlack,
                modifier = Modifier.weight(1f),
            )
            BarrioYieldStat(
                label = stringResource(R.string.treasury_position_current_value),
                value = usdcText(item.valorActualStroops),
                valueColor = RaizBlack,
                modifier = Modifier.weight(1f),
            )
            BarrioYieldStat(
                label = stringResource(R.string.treasury_position_yield),
                value = stringResource(R.string.treasury_position_yield_value, usdcText(item.rendimientoStroops)),
                valueColor = RaizGreen,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** Una sola métrica dentro de [BarrioYieldCard]: etiqueta + valor formateado. */
@Composable
private fun BarrioYieldStat(
    label: String,
    value: String,
    valueColor: Color,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 10.sp),
            color = RaizBlack.copy(alpha = 0.5f),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
            color = valueColor,
        )
    }
}

// ── Sección "Reserva del protocolo": deposit / withdraw del admin ─────────────

@Composable
private fun ActionCard(state: YieldUiState, viewModel: YieldViewModel) {
    val submitting = state.action is TreasuryAction.Submitting
    // Modo lectura: sin relayer configurado, health() todavía sin responder (H6),
    // o relayer sin los endpoints /v1/vault/deposit|redeem (RelayerHealth.vaultEndpoints).
    val vaultDisabled = !state.relayerConfigured || !state.vaultEndpoints
    // Bloqueo de 60 s tras un error "transacción pendiente" (H1d): el reintento
    // reutiliza la misma idempotency-key, pero antes hay que dar tiempo a la red.
    val pendingCooldown = state.retryLocked
    val readOnlyText: UiText? = when {
        !state.relayerConfigured -> UiText.Resource(R.string.common_relayer_missing)
        !state.relayerChecked -> UiText.Resource(R.string.treasury_action_checking)
        !state.vaultEndpoints -> YieldViewModel.readOnlyMessage(state.vaultUnavailableReason)
        else -> null
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(RaizWhite)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(R.string.treasury_action_title),
            style = MaterialTheme.typography.labelLarge,
            color = RaizBlack,
        )
        if (readOnlyText != null) {
            Text(
                text = readOnlyText.resolve(),
                style = MaterialTheme.typography.bodyMedium,
                // "Comprobando…" es un estado transitorio, no un error.
                color = if (state.relayerConfigured && !state.relayerChecked) RaizBlack.copy(alpha = 0.6f) else RaizError,
            )
        }
        BarrioSelector(
            barrios = state.barriosYield,
            selectedBarrioId = state.selectedBarrioId,
            enabled = !submitting && !vaultDisabled,
            onSelect = viewModel::onBarrioSelected,
        )
        OutlinedTextField(
            value = state.amountInput,
            onValueChange = viewModel::onAmountChange,
            label = { Text(stringResource(R.string.treasury_action_amount_label)) },
            singleLine = true,
            enabled = !submitting && !vaultDisabled,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = viewModel::deposit,
                enabled = !submitting && !vaultDisabled && !pendingCooldown,
                modifier = Modifier
                    .weight(1f)
                    .height(52.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = RaizGreen,
                    contentColor = RaizWhite,
                    disabledContainerColor = RaizGreen.copy(alpha = 0.5f),
                ),
                shape = RoundedCornerShape(12.dp),
            ) {
                Text(
                    text = stringResource(
                        if (pendingCooldown) R.string.treasury_action_pending else R.string.treasury_action_deposit,
                    ),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
            OutlinedButton(
                onClick = viewModel::withdrawAll,
                enabled = !submitting && !vaultDisabled && !pendingCooldown &&
                    (state.selectedBarrioItem?.depositadoStroops ?: 0L) > 0L,
                modifier = Modifier
                    .weight(1f)
                    .height(52.dp),
                shape = RoundedCornerShape(12.dp),
            ) {
                Text(
                    text = stringResource(R.string.treasury_action_redeem_all),
                    style = MaterialTheme.typography.labelLarge,
                    color = RaizBlack,
                )
            }
        }
        if (pendingCooldown) {
            Text(
                text = stringResource(R.string.treasury_action_pending_note),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
                color = RaizBlack.copy(alpha = 0.6f),
            )
        }
        ActionFeedback(action = state.action)
    }
}

/** Selector de barrio (pills horizontales) para la acción admin de mover fondos. */
@Composable
private fun BarrioSelector(
    barrios: List<BarrioYieldItem>,
    selectedBarrioId: String,
    enabled: Boolean,
    onSelect: (String) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        barrios.forEach { item ->
            val selected = item.barrioId == selectedBarrioId
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(if (selected) RaizPurple else RaizPurple.copy(alpha = 0.10f))
                    .clickable(enabled = enabled) { onSelect(item.barrioId) }
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Text(
                    text = item.nombre,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                    color = if (selected) RaizWhite else RaizBlack.copy(alpha = 0.7f),
                )
            }
        }
    }
}

@Composable
private fun ActionFeedback(action: TreasuryAction) {
    when (action) {
        TreasuryAction.Idle -> Unit
        TreasuryAction.Submitting -> Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(
                color = RaizGreen,
                strokeWidth = 2.dp,
                modifier = Modifier.size(14.dp),
            )
            Spacer(Modifier.size(8.dp))
            Text(
                text = stringResource(R.string.common_verifying_territory),
                style = MaterialTheme.typography.bodyMedium,
                color = RaizBlack.copy(alpha = 0.7f),
            )
        }
        is TreasuryAction.Ok -> Text(
            text = stringResource(R.string.treasury_action_done, action.text.resolve()),
            style = MaterialTheme.typography.bodyMedium,
            color = RaizGreen,
        )
        is TreasuryAction.Failed -> Text(
            text = action.text.resolve(),
            style = MaterialTheme.typography.bodyMedium,
            color = RaizError,
        )
    }
}

// ── Helpers de layout ────────────────────────────────────────────────────────

@Composable
private fun SectionLabel(texto: String) {
    Text(
        text = texto,
        style = MaterialTheme.typography.labelLarge,
        color = RaizBlack.copy(alpha = 0.6f),
    )
}

// ── Estados loading / error ──────────────────────────────────────────────────

@Composable
private fun CenteredLoader() {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        CircularProgressIndicator(color = RaizGreen)
    }
}

@Composable
private fun ErrorBox(error: UiText) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(R.string.treasury_yield_error, error.resolve()),
            color = RaizBlack.copy(alpha = 0.7f),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}
