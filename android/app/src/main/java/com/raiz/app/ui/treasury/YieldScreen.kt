package com.raiz.app.ui.treasury

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.TrendingUp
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import com.raiz.app.R
import com.raiz.app.ui.i18n.UiText
import com.raiz.app.ui.i18n.resolve
import com.raiz.app.ui.i18n.usdcText
import com.raiz.app.ui.theme.RaizBlack
import com.raiz.app.ui.theme.RaizGreen
import com.raiz.app.ui.theme.RaizPurple
import com.raiz.app.ui.theme.RaizWhite
import com.raiz.app.ui.theme.RaizYellow

/**
 * "Tesorería que rinde" (C5, Pool v2), solo de lectura: por territorio, su fondo líquido
 * (`pool_balance`), sus shares en el adaptador de yield (`get_vault_shares`) y lo que valen hoy
 * (`get_vault_value`). Arriba, el pool de Blend donde se presta ese fondo: APY estimado, lo
 * depositado por todos sus usuarios y la parte en uso. Mover el fondo al vault o rescatarlo lo firman el operador o el Treasury, no
 * la wallet, y el relayer solo documenta el vault de v1: esta pantalla no ofrece ninguna acción.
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
            TopBar(onBack = onBack, onRefresh = viewModel::refresh, refreshing = state.loading)

            val error = state.error
            when {
                state.loading && state.territories.isEmpty() -> CenteredLoader()
                error != null && state.territories.isEmpty() -> ErrorBox(error)
                else -> Body(state = state)
            }
        }
    }
}

// ── Barra superior ───────────────────────────────────────────────────────────

@Composable
private fun TopBar(onBack: () -> Unit, onRefresh: () -> Unit, refreshing: Boolean) {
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
        IconButton(onClick = onRefresh, enabled = !refreshing) {
            Icon(Icons.Outlined.Refresh, contentDescription = stringResource(R.string.treasury_yield_refresh), tint = RaizBlack)
        }
    }
}

// ── Cuerpo principal ─────────────────────────────────────────────────────────

@Composable
private fun Body(state: YieldUiState) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        BlendPoolCard(state = state)

        ReadOnlyNote()

        SectionLabel(texto = stringResource(R.string.treasury_position_section))

        if (state.territories.isEmpty()) {
            Text(
                text = stringResource(R.string.treasury_position_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = RaizBlack.copy(alpha = 0.5f),
            )
        } else {
            state.territories.forEach { item -> TerritoryYieldCard(item = item) }
        }

        // Nota informativa al pie: fuente y riesgo del yield, visibles a propósito.
        Text(
            text = stringResource(R.string.treasury_yield_footer),
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
            color = RaizBlack.copy(alpha = 0.55f),
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
        )
    }
}

/**
 * El pool de Blend entero, que RAÍZ comparte con otros usuarios: APY estimado del `yield_adapter`,
 * lo depositado y la parte en uso. Un valor que no se pudo leer es una raya, nunca un 0.
 */
@Composable
private fun BlendPoolCard(state: YieldUiState) {
    val unknown = stringResource(R.string.treasury_position_unknown)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(RaizBlack)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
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

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            BlendPoolStat(
                label = stringResource(R.string.treasury_pool_tvl_label),
                value = state.blend?.let { usdcText(it.suppliedStroops) } ?: unknown,
                valueColor = RaizYellow,
                modifier = Modifier.weight(1f),
            )
            BlendPoolStat(
                label = stringResource(R.string.treasury_pool_utilization_label),
                value = state.blend?.let { stringResource(R.string.treasury_pool_utilization, it.utilizationBps / 100.0) } ?: unknown,
                valueColor = RaizWhite,
                modifier = Modifier.weight(1f),
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(Icons.Outlined.TrendingUp, contentDescription = null, tint = RaizGreen, modifier = Modifier.size(14.dp))
            Text(
                text = stringResource(R.string.treasury_pool_risk),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 11.sp),
                color = RaizWhite.copy(alpha = 0.55f),
            )
        }
    }
}

/** Una cifra de [BlendPoolCard]: etiqueta y valor. */
@Composable
private fun BlendPoolStat(label: String, value: String, valueColor: Color, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 11.sp),
            color = RaizWhite.copy(alpha = 0.5f),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold, fontSize = 15.sp),
            color = valueColor,
        )
    }
}

@Composable
private fun ApyBadge(apyBps: Long?) {
    Column(horizontalAlignment = Alignment.End) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(RaizGreen)
                .padding(horizontal = 12.dp, vertical = 6.dp),
        ) {
            Text(
                text = apyBps?.let { stringResource(R.string.treasury_pool_apy, it / 100.0) }
                    ?: stringResource(R.string.treasury_pool_apy_unknown),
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

/** Por qué la pantalla no ofrece depositar ni rescatar. */
@Composable
private fun ReadOnlyNote() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(RaizPurple.copy(alpha = 0.08f))
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(Icons.Outlined.Info, contentDescription = null, tint = RaizPurple, modifier = Modifier.size(20.dp))
        Text(
            text = stringResource(R.string.treasury_read_only),
            style = MaterialTheme.typography.bodyMedium,
            color = RaizBlack.copy(alpha = 0.75f),
        )
    }
}

// ── Card por territorio ──────────────────────────────────────────────────────

/** La posición de un territorio, tal como la leyó el Pool. Un valor que no se pudo leer es una raya, nunca un 0. */
@Composable
private fun TerritoryYieldCard(item: TerritoryYield) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(RaizWhite)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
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
                text = item.name ?: stringResource(R.string.treasury_position_unnamed, item.territoryId.take(8)),
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                color = RaizBlack,
            )
        }

        val unknown = stringResource(R.string.treasury_position_unknown)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            YieldStat(
                label = stringResource(R.string.treasury_position_fund),
                value = item.fundStroops?.let { usdcText(it) } ?: unknown,
                valueColor = RaizBlack,
                modifier = Modifier.weight(1f),
            )
            YieldStat(
                label = stringResource(R.string.treasury_position_value),
                value = item.valueStroops?.let { usdcText(it) } ?: unknown,
                valueColor = RaizGreen,
                modifier = Modifier.weight(1f),
            )
            YieldStat(
                label = stringResource(R.string.treasury_position_shares),
                value = item.shares?.let { stringResource(R.string.treasury_position_shares_value, it) } ?: unknown,
                valueColor = RaizBlack,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** Una métrica de [TerritoryYieldCard]: etiqueta + valor formateado. */
@Composable
private fun YieldStat(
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
