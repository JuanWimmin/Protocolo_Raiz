package com.raiz.app.ui.cobros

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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Storefront
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.raiz.app.R
import com.raiz.app.data.model.UserRole
import com.raiz.app.data.pocket.ReceivedEnvelope
import com.raiz.app.data.receipts.Cobro
import com.raiz.app.ui.components.QrCard
import com.raiz.app.ui.components.RaizBottomNav
import com.raiz.app.ui.components.RaizDestination
import com.raiz.app.ui.i18n.UiText
import com.raiz.app.ui.i18n.resolve
import com.raiz.app.ui.i18n.usdcNumber
import com.raiz.app.ui.i18n.usdcText
import com.raiz.app.ui.pocket.Notice
import com.raiz.app.ui.pocket.RisksLink
import com.raiz.app.ui.qr.rememberQrScanner
import com.raiz.app.ui.theme.RaizBlack
import com.raiz.app.ui.theme.RaizGreen
import com.raiz.app.ui.theme.RaizWhite
import com.raiz.app.ui.util.StellarExpert

/**
 * Pantalla de cobros — exclusiva para el rol MERCHANT.
 *
 * Contenido:
 *   1. Escanear un pago sin señal ([onScanned]), lo que conviene saber de ellos ([onRisks]) y, si los hay, los que faltan por cobrar.
 *   2. QR grande del address del comerciante (para que el pagador escanee).
 *   3. Resumen: total cobrado (la suma de los precios, sin el aporte) + número de cobros.
 *   4. Lista de cobros v2 (eventos `payment_v2` del comercio), con su territorio, el aporte aparte
 *      y el enlace a la transacción.
 *
 * Los pagos sin señal, el monto y el QR se ven siempre; si los cobros no se pueden leer, el error sale en su lugar.
 * El botón de actualizar en el TopAppBar recarga los cobros.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CobrosScreen(
    onRisks: () -> Unit,
    onNavigateHome: () -> Unit = {},
    onNavigateMap: () -> Unit = {},
    onNavigateProfile: () -> Unit = {},
    /** Lo que leyó la cámara, y el monto que se había puesto para cobrar (0 si ninguno). */
    onScanned: (text: String, amountStroops: Long) -> Unit = { _, _ -> },
    /** Ver un pago sin señal, o la lista entera. */
    onPromise: (ReceivedEnvelope) -> Unit = {},
    onPromises: () -> Unit = {},
    currentRole: UserRole = UserRole.MERCHANT,
    viewModel: CobrosViewModel = hiltViewModel(),
    inboxViewModel: EnvelopeInboxViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsState()
    val inbox by inboxViewModel.state.collectAsState()
    var selectedNav by remember { mutableStateOf(RaizDestination.Cobros) }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) { lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { inboxViewModel.watch() } }

    val scan = rememberQrScanner(stringResource(R.string.collect_scan_prompt)) { onScanned(it, state.montoStroops) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.cobros_bar_title),
                        style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                        color = RaizBlack,
                    )
                },
                actions = {
                    IconButton(onClick = viewModel::load) {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = stringResource(R.string.cobros_bar_refresh),
                            tint = RaizBlack,
                        )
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
                role = currentRole,
                onSelect = { dest ->
                    selectedNav = dest
                    when (dest) {
                        RaizDestination.Home    -> onNavigateHome()
                        RaizDestination.Map     -> onNavigateMap()
                        RaizDestination.Profile -> onNavigateProfile()
                        else -> Unit
                    }
                },
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            CobrosContent(
                state = state,
                inbox = inbox,
                onMontoCambiado = viewModel::onMontoCambiado,
                onScan = scan,
                onRisks = onRisks,
                onPromise = onPromise,
                onPromises = onPromises,
            )
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Contenido principal
// ─────────────────────────────────────────────────────────────────────────────

@Composable
internal fun CobrosContent(
    state: CobrosUiState,
    inbox: InboxState,
    onMontoCambiado: (String) -> Unit = {},
    onScan: () -> Unit = {},
    onRisks: () -> Unit = {},
    onPromise: (ReceivedEnvelope) -> Unit = {},
    onPromises: () -> Unit = {},
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Los pagos sin señal van antes que nada de lo que necesita internet, y aparte de las ventas.
        item { ScanCard(inbox, onScan) }
        item { RisksLink(onRisks) }
        if (inbox.blocked != null) item { Notice(inbox.blocked.resolve()) }
        // Mientras se lee la lista no se sabe qué falta en ella.
        val blocks = inbox.blocks(state.sales).filter { it.kind != InboxBlock.Kind.PAID || !state.loading }
        items(blocks, key = { it.kind }) { block ->
            InboxCard(block, inbox.nowMillis) { block.envelopes.singleOrNull()?.let(onPromise) ?: onPromises() }
        }

        // Campo de monto: el comerciante teclea cuánto quiere cobrar.
        // Si está vacío, el QR codifica solo la dirección (cobro abierto).
        item {
            MontoCobroCard(
                montoCobro = state.montoCobro,
                onMontoChange = onMontoCambiado,
                montoStroops = state.montoStroops,
            )
        }

        // QR del comerciante — incluye el monto si se especificó
        item {
            QrCard(
                content = state.qrContent,
                caption = if (state.montoStroops > 0L)
                    stringResource(R.string.cobros_qr_caption, usdcText(state.montoStroops))
                else
                    "${state.accountId.take(12)}…${state.accountId.takeLast(8)}",
                sizeDp = 240,
            )
        }

        // Ventas: cargando, error o resumen y lista.
        if (state.loading) {
            item { LoadingBox() }
            return@LazyColumn
        }
        if (state.error != null) {
            item { ErrorBox(text = state.error) }
            return@LazyColumn
        }

        // Resumen de ventas
        item {
            SalesSummaryCard(
                totalStroops = state.totalReceivedStroops,
                count = state.cobroCount,
            )
        }
        if (state.incomplete) {
            item { IncompleteNotice() }
        }

        // Últimos cobros
        if (state.ultimosCobros.isNotEmpty()) {
            item {
                Text(
                    text = stringResource(R.string.cobros_list_title),
                    style = MaterialTheme.typography.labelLarge,
                    color = RaizBlack,
                )
            }
            items(state.ultimosCobros, key = { it.id }) { cobro ->
                CobroRow(cobro)
            }
        } else {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.cobros_list_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = RaizBlack.copy(alpha = 0.5f),
                    )
                }
            }
        }
    }
}

@Composable
private fun SalesSummaryCard(totalStroops: Long, count: Int) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(RaizBlack)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Outlined.Storefront,
                contentDescription = null,
                tint = RaizGreen,
            )
            Spacer(modifier = Modifier.size(8.dp))
            Text(
                text = stringResource(R.string.cobros_summary_title),
                style = MaterialTheme.typography.labelLarge,
                color = RaizWhite.copy(alpha = 0.7f),
            )
        }
        Text(
            text = usdcText(totalStroops),
            style = MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.Bold),
            color = RaizGreen,
        )
        Text(
            text = pluralStringResource(R.plurals.cobros_summary_count, count, count),
            style = MaterialTheme.typography.bodyMedium,
            color = RaizWhite.copy(alpha = 0.5f),
        )
    }
}

/** El aviso de que el barrido no llegó al principio de la ventana del RPC. */
@Composable
private fun IncompleteNotice() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(RaizBlack.copy(alpha = 0.05f))
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Info, contentDescription = null, tint = RaizBlack.copy(alpha = 0.6f))
        Spacer(modifier = Modifier.size(10.dp))
        Text(
            text = stringResource(R.string.cobros_list_incomplete),
            style = MaterialTheme.typography.bodyMedium,
            color = RaizBlack.copy(alpha = 0.7f),
        )
    }
}

/**
 * Un cobro: lo que recibió el comercio (el precio) y el territorio; el aporte del pagador, si lo
 * hubo, va aparte y no se suma. Con hash, la fila abre la transacción en Stellar Expert.
 */
@Composable
private fun CobroRow(cobro: Cobro) {
    val context = LocalContext.current
    val hasTx = cobro.txHash.isNotBlank()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(RaizWhite)
            .clickable(enabled = hasTx) { StellarExpert.open(context, StellarExpert.txUrl(cobro.txHash)) }
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(RaizGreen.copy(alpha = 0.1f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Outlined.ArrowDownward,
                contentDescription = stringResource(R.string.cobros_row_icon),
                tint = RaizGreen,
            )
        }
        Spacer(modifier = Modifier.size(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.cobros_row_received, stringResource(R.string.common_usdc_suffix)),
                style = MaterialTheme.typography.labelLarge,
                color = RaizBlack,
            )
            Text(
                text = stringResource(
                    R.string.cobros_row_territory,
                    cobro.territoryName ?: "${cobro.territoryId.take(8)}…",
                ),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
                color = RaizBlack.copy(alpha = 0.6f),
            )
            if (cobro.contribution > 0L) {
                Text(
                    text = stringResource(R.string.cobros_row_contribution, usdcText(cobro.contribution)),
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
                    color = RaizGreen,
                )
            }
        }
        Text(
            text = "+${usdcText(cobro.price)}",
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
            color = RaizGreen,
        )
        if (hasTx) {
            Spacer(modifier = Modifier.size(6.dp))
            Icon(
                imageVector = Icons.Outlined.OpenInNew,
                contentDescription = stringResource(R.string.common_view_on_stellar_expert),
                tint = RaizBlack.copy(alpha = 0.4f),
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

/**
 * Card con el campo de monto a cobrar.
 *
 * El comerciante teclea el importe en USDC. El ViewModel sanea el texto y
 * calcula los stroops. Cuando [montoStroops] > 0, el QR de arriba codifica
 * la orden de cobro; si está vacío, el QR es solo la dirección (cobro abierto).
 */
@Composable
private fun MontoCobroCard(
    montoCobro: String,
    onMontoChange: (String) -> Unit,
    montoStroops: Long,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(RaizWhite)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(R.string.cobros_amount_label),
            style = MaterialTheme.typography.labelLarge,
            color = RaizBlack,
        )
        OutlinedTextField(
            value = montoCobro,
            onValueChange = onMontoChange,
            // Con el separador decimal del idioma: "0.00" en inglés, "0,00" en español.
            placeholder = { Text(usdcNumber(0L, minDecimals = 2), color = RaizBlack.copy(alpha = 0.35f)) },
            suffix = {
                Text(
                    text = stringResource(R.string.common_usdc_suffix),
                    style = MaterialTheme.typography.bodyMedium,
                    color = RaizBlack.copy(alpha = 0.6f),
                )
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = RaizGreen,
                unfocusedBorderColor = RaizBlack.copy(alpha = 0.15f),
            ),
        )
        // P8.3: texto instructivo claro — el turista REVISA y CONFIRMA antes de pagar.
        // El QR lleva al turista a la pantalla de orden (PayScreen) con el monto y el
        // toggle de Tip Barrio; el pago solo se ejecuta cuando pulsa "Confirmar pago".
        Text(
            text = if (montoStroops > 0L)
                stringResource(R.string.cobros_amount_hint_fixed, usdcText(montoStroops))
            else
                stringResource(R.string.cobros_amount_hint_open),
            style = MaterialTheme.typography.bodyMedium,
            color = if (montoStroops > 0L) RaizGreen else RaizBlack.copy(alpha = 0.5f),
        )
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Estados de carga / error
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun LoadingBox() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(40.dp),
        contentAlignment = Alignment.Center,
    ) {
        CircularProgressIndicator(color = RaizGreen)
    }
}

@Composable
private fun ErrorBox(text: UiText) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(R.string.cobros_error_message, text.resolve()),
            style = MaterialTheme.typography.bodyMedium,
            color = RaizBlack.copy(alpha = 0.7f),
        )
    }
}
