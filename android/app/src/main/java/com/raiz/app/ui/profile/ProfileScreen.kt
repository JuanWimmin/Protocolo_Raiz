package com.raiz.app.ui.profile

import android.widget.Toast
import androidx.annotation.StringRes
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.ButtonDefaults
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.hilt.navigation.compose.hiltViewModel
import com.raiz.app.R
import com.raiz.app.data.model.PaymentRecord
import com.raiz.app.data.receipts.Cobro
import com.raiz.app.data.receipts.HistoryEntry
import com.raiz.app.data.receipts.plusSaturated
import com.raiz.app.ui.util.StellarExpert
import com.raiz.app.data.model.UserRole
import com.raiz.app.ui.components.QrCard
import com.raiz.app.ui.components.RaizBottomNav
import com.raiz.app.ui.components.RaizDestination
import com.raiz.app.ui.i18n.NO_VALUE
import com.raiz.app.ui.i18n.resolve
import com.raiz.app.ui.i18n.usdcText
import com.raiz.app.ui.pocket.OfflineHomeViewModel
import com.raiz.app.ui.pocket.OfflineLogoutDialog
import com.raiz.app.ui.pocket.Unfinished
import com.raiz.app.ui.security.DeviceConfirm
import com.raiz.app.ui.security.rememberDeviceConfirm
import com.raiz.app.ui.theme.RaizBlack
import com.raiz.app.ui.theme.RaizError
import com.raiz.app.ui.theme.RaizGreen
import com.raiz.app.ui.theme.RaizPurple
import com.raiz.app.ui.theme.RaizWhite
import com.raiz.app.ui.theme.RaizYellow

/**
 * Tabs de perfil — post-refactor.
 *
 *   HISTORIAL    → pagos a comercios hechos desde este teléfono (diario de recibos), los cobros
 *                  si la cuenta es un comercio, y los pagos clásicos de Horizon (salientes +
 *                  entrantes)
 *   QR           → QR de cobro (también útil para el comerciante)
 *   CONFIGURACION → seguridad (biométrico), los riesgos del pago sin señal, alta de comercio, canje de invitación, logout
 */
private enum class ProfileTab(@StringRes val labelRes: Int) {
    HISTORIAL(R.string.profile_tab_history),
    QR(R.string.profile_tab_qr),
    CONFIGURACION(R.string.profile_tab_settings),
}

/**
 * Pantalla de Perfil — versión limpia.
 *
 * La votación de propuestas se movió a [ProposalsScreen].
 * Las ventas del comerciante se movieron a [CobrosScreen].
 *
 * [currentRole] determina los tabs del bottom nav.
 */
@Composable
fun ProfileScreen(
    /** Abre «Lo que conviene saber». */
    onRisks: () -> Unit,
    onNavigateHome: () -> Unit = {},
    onNavigateRewards: () -> Unit = {},
    onNavigateMap: () -> Unit = {},
    onNavigateProposals: () -> Unit = {},
    onNavigateCobros: () -> Unit = {},
    onBecomeMerchant: () -> Unit = {},
    onRedeemInvite: () -> Unit = {},
    onLogout: () -> Unit = {},
    /** Abre la pantalla Depositar (para terminar un depósito en camino antes de cerrar sesión). */
    onNavigateDeposit: () -> Unit = {},
    currentRole: UserRole = UserRole.TOURIST,
    viewModel: ProfileViewModel = hiltViewModel(),
    offline: OfflineHomeViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsState()
    val offlineState by offline.state.collectAsState()
    // Se guarda: al volver de otra pantalla abierta desde aquí se sigue en la misma pestaña.
    var tab by rememberSaveable { mutableStateOf(ProfileTab.HISTORIAL) }
    var selectedNav by remember { mutableStateOf(RaizDestination.Profile) }

    // P8.1: si el rol cambia a MERCHANT (o ya era MERCHANT al entrar) y la tab
    // activa es QR, reseteamos a HISTORIAL porque los comerciantes cobran desde
    // CobrosScreen — la tab "Mi QR" no aplica para ellos.
    LaunchedEffect(state.effectiveRole) {
        if (state.effectiveRole == UserRole.MERCHANT && tab == ProfileTab.QR) {
            tab = ProfileTab.HISTORIAL
        }
    }

    // Refresco al volver a la pantalla (ON_RESUME) — sincroniza saldo, puntos e historial.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) viewModel.refresh()
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }
    LaunchedEffect(lifecycleOwner) { lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) { offline.look() } }

    Scaffold(
        bottomBar = {
            RaizBottomNav(
                selected = selectedNav,
                role = currentRole,
                onSelect = { dest ->
                    selectedNav = dest
                    when (dest) {
                        RaizDestination.Home      -> onNavigateHome()
                        RaizDestination.Rewards   -> onNavigateRewards()
                        RaizDestination.Map       -> onNavigateMap()
                        RaizDestination.Proposals -> onNavigateProposals()
                        RaizDestination.Cobros    -> onNavigateCobros()
                        else -> Unit
                    }
                },
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            Header(publicKey = state.wallet.publicKey, role = state.effectiveRole)
            BalancesRow(
                usdcStroops = state.wallet.usdcBalanceStroops,
                points = state.wallet.points,
            )
            TabBar(selected = tab, role = state.effectiveRole, onSelect = { tab = it })

            when (tab) {
                ProfileTab.HISTORIAL -> HistoryTab(state = state)
                ProfileTab.QR -> if (state.effectiveRole != UserRole.MERCHANT) {
                    // Solo turistas y residentes usan el QR de perfil para recibir pagos.
                    QrTab(publicKey = state.wallet.publicKey)
                } else {
                    // Fallback defensivo: el LaunchedEffect ya resetea el tab,
                    // pero si por alguna razón llegamos aquí mostramos historial.
                    HistoryTab(state = state)
                }
                ProfileTab.CONFIGURACION -> ConfigTab(
                    state = state,
                    unfinished = offlineState.unfinished,
                    appLockEnabled = state.appLockEnabled,
                    appLockAvailable = state.appLockAvailable,
                    onToggleLock = viewModel::setAppLockEnabled,
                    onRisks = onRisks,
                    onLogout = onLogout,
                    onFinishDeposit = onNavigateDeposit,
                    onBecomeMerchant = onBecomeMerchant,
                    onRedeemInvite = onRedeemInvite,
                )
            }
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Header
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun Header(publicKey: String, role: UserRole) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val copiedText = stringResource(R.string.profile_header_address_copied)

    Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(RaizBlack),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = publicKey.firstOrNull()?.toString() ?: "?",
                    color = RaizGreen,
                    style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                )
            }
            Spacer(modifier = Modifier.size(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.profile_header_title),
                    style = MaterialTheme.typography.bodyMedium,
                    color = RaizBlack.copy(alpha = 0.6f),
                )
                Text(
                    text = "${publicKey.take(8)}…${publicKey.takeLast(6)}",
                    style = MaterialTheme.typography.labelLarge.copy(fontFamily = FontFamily.Monospace),
                    color = RaizBlack,
                )
            }
            IconButton(onClick = {
                clipboard.setText(AnnotatedString(publicKey))
                Toast.makeText(context, copiedText, Toast.LENGTH_SHORT).show()
            }) {
                Icon(
                    imageVector = Icons.Outlined.ContentCopy,
                    contentDescription = stringResource(R.string.profile_header_copy_address),
                    tint = RaizBlack,
                )
            }
            // Enlace a Stellar Expert — abre la dirección (G… cuenta, C… contrato)
            IconButton(onClick = {
                StellarExpert.open(context, StellarExpert.addressUrl(publicKey))
            }) {
                Icon(
                    imageVector = Icons.Outlined.OpenInNew,
                    contentDescription = stringResource(R.string.profile_header_view_address),
                    tint = RaizGreen,
                )
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        RoleChip(role = role)
    }
}

@Composable
private fun RoleChip(role: UserRole) {
    val color = when (role) {
        UserRole.TOURIST  -> RaizYellow
        UserRole.RESIDENT -> RaizPurple
        UserRole.MERCHANT -> RaizGreen
    }
    AssistChip(
        onClick = { /* informativo */ },
        label = {
            Text(stringResource(role.textRes()), color = RaizBlack, style = MaterialTheme.typography.labelLarge)
        },
        colors = AssistChipDefaults.assistChipColors(
            containerColor = color.copy(alpha = 0.18f),
            labelColor = RaizBlack,
        ),
        border = null,
    )
}

// ─────────────────────────────────────────────────────────────────────────────
// Balances row
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun BalancesRow(usdcStroops: Long?, points: Long?) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        BalanceTile(stringResource(R.string.profile_balance_usdc), usdcStroops?.let { usdcText(it) } ?: NO_VALUE, RaizGreen, Modifier.weight(1f))
        BalanceTile(stringResource(R.string.common_points), points?.toString() ?: NO_VALUE, RaizPurple, Modifier.weight(1f))
    }
}

@Composable
private fun BalanceTile(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(RaizWhite)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = RaizBlack.copy(alpha = 0.6f))
        Text(
            value,
            style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
            color = accent,
        )
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Tabs
// ─────────────────────────────────────────────────────────────────────────────

/**
 * Barra de tabs de Perfil.
 *
 * P8.1: para el rol MERCHANT se oculta la tab "Mi QR" porque los comerciantes
 * generan y muestran su QR de cobro desde la pantalla CobrosScreen. Mantener
 * el QR aquí sería confuso (el QR del perfil es solo la dirección, sin monto).
 *
 * Para turistas y residentes se muestran los tres tabs completos.
 */
@Composable
private fun TabBar(selected: ProfileTab, role: UserRole, onSelect: (ProfileTab) -> Unit) {
    // Los comerciantes no necesitan "Mi QR" aquí — lo tienen en CobrosScreen.
    val tabs: List<ProfileTab> = if (role == UserRole.MERCHANT)
        ProfileTab.entries.filter { it != ProfileTab.QR }
    else
        ProfileTab.entries.toList()

    // Buscar el índice de la tab activa dentro de la lista filtrada.
    // coerceAtLeast(0): si `selected` no está en la lista filtrada (ej. QR con MERCHANT),
    // el índice es -1 → forzamos 0 (HISTORIAL) visualmente hasta que el LaunchedEffect actúe.
    val selectedIndex = tabs.indexOf(selected).coerceAtLeast(0)

    TabRow(
        selectedTabIndex = selectedIndex,
        containerColor = MaterialTheme.colorScheme.background,
        contentColor = RaizBlack,
    ) {
        tabs.forEach { t ->
            Tab(
                selected = t == selected,
                onClick = { onSelect(t) },
                selectedContentColor = RaizBlack,
                unselectedContentColor = RaizBlack.copy(alpha = 0.5f),
                text = {
                    Text(stringResource(t.labelRes), style = MaterialTheme.typography.labelLarge)
                },
            )
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Tab: Historial
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun HistoryTab(state: ProfileUiState) {
    when {
        state.historyLoading -> CenteredSpinner()
        state.historyError != null -> CenteredText(
            stringResource(R.string.profile_history_error, state.historyError.resolve()),
        )
        state.history.isEmpty() -> Column {
            DeviceOnlyNote()
            CenteredText(stringResource(R.string.profile_history_empty))
        }
        else -> LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item { DeviceOnlyNote() }
            items(state.history, key = ::historyKey) { entry ->
                when (entry) {
                    is HistoryEntry.MerchantPayment -> MerchantPaymentRow(entry)
                    is HistoryEntry.Sale -> SaleRow(entry.cobro)
                    is HistoryEntry.Classic -> PaymentRow(payment = entry.record)
                }
            }
        }
    }
}

private fun historyKey(entry: HistoryEntry): String = when (entry) {
    is HistoryEntry.MerchantPayment -> "m" + entry.payment.receipt.txHash
    is HistoryEntry.Sale -> "s" + entry.cobro.id
    is HistoryEntry.Classic -> with(entry.record) { "c$txHash$from$to$amountStroops" }
}

/** El historial de pagos a comercios sale del diario del teléfono: se dice en la pantalla. */
@Composable
private fun DeviceOnlyNote() {
    Text(
        text = stringResource(R.string.profile_history_device_only),
        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
        color = RaizBlack.copy(alpha = 0.55f),
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
    )
}

/** Un pago a un comercio del diario: lo que salió de la wallet (precio + aporte), con el aporte aparte. */
@Composable
private fun MerchantPaymentRow(entry: HistoryEntry.MerchantPayment) {
    val receipt = entry.payment.receipt
    ContractPaymentRow(
        outgoing = true,
        title = stringResource(
            R.string.profile_history_paid_to,
            entry.merchantName ?: "${receipt.merchant.take(8)}…${receipt.merchant.takeLast(6)}",
        ),
        territory = entry.territoryName ?: "${receipt.territoryId.take(8)}…",
        contribution = receipt.contribution,
        amount = "−${usdcText(receipt.price.plusSaturated(receipt.contribution))}",
        txHash = receipt.txHash,
    )
}

/** Un cobro de la cuenta, si es un comercio: el precio, con el aporte aparte porque no lo recibe. */
@Composable
private fun SaleRow(cobro: Cobro) {
    ContractPaymentRow(
        outgoing = false,
        title = "${stringResource(R.string.profile_history_received)} · ${stringResource(R.string.common_usdc_suffix)}",
        territory = cobro.territoryName ?: "${cobro.territoryId.take(8)}…",
        contribution = cobro.contribution,
        amount = "+${usdcText(cobro.price)}",
        txHash = cobro.txHash,
    )
}

/** Una fila de un pago del Pool, con su territorio. Abre la transacción en Stellar Expert. */
@Composable
private fun ContractPaymentRow(
    outgoing: Boolean,
    title: String,
    territory: String,
    contribution: Long,
    amount: String,
    txHash: String,
) {
    val context = LocalContext.current
    val accent = if (outgoing) RaizBlack else RaizGreen
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(RaizWhite)
            .clickable(
                enabled = txHash.isNotBlank(),
                onClick = { StellarExpert.open(context, StellarExpert.txUrl(txHash)) },
            )
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(accent.copy(alpha = 0.1f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (outgoing) Icons.Outlined.ArrowUpward else Icons.Outlined.ArrowDownward,
                contentDescription = stringResource(
                    if (outgoing) R.string.profile_history_sent else R.string.profile_history_received,
                ),
                tint = accent,
            )
        }
        Spacer(modifier = Modifier.size(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.labelLarge, color = RaizBlack)
            Text(
                stringResource(R.string.profile_history_territory, territory),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
                color = RaizBlack.copy(alpha = 0.5f),
            )
            if (contribution > 0L) {
                Text(
                    stringResource(R.string.profile_history_contribution, usdcText(contribution)),
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
                    color = RaizGreen,
                )
            }
        }
        Text(
            amount,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
            color = accent,
        )
        if (txHash.isNotBlank()) {
            Spacer(modifier = Modifier.size(6.dp))
            Icon(
                imageVector = Icons.Outlined.OpenInNew,
                contentDescription = stringResource(R.string.profile_history_view_tx),
                tint = RaizPurple.copy(alpha = 0.55f),
                modifier = Modifier.size(15.dp),
            )
        }
    }
}

@Composable
private fun PaymentRow(payment: PaymentRecord) {
    val context = LocalContext.current
    val accent = if (payment.isOutgoing) RaizBlack else RaizGreen
    val arrow = if (payment.isOutgoing) Icons.Outlined.ArrowUpward else Icons.Outlined.ArrowDownward
    val direction = stringResource(
        if (payment.isOutgoing) R.string.profile_history_sent else R.string.profile_history_received,
    )
    val counterparty = if (payment.isOutgoing) payment.to else payment.from
    val signo = if (payment.isOutgoing) "−" else "+"

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(RaizWhite)
            // Toda la fila abre la tx en Stellar Expert con un toque
            .clickable(
                enabled = payment.txHash.isNotBlank(),
                onClick = { StellarExpert.open(context, StellarExpert.txUrl(payment.txHash)) },
            )
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(accent.copy(alpha = 0.1f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(arrow, contentDescription = direction, tint = accent)
        }
        Spacer(modifier = Modifier.size(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                "$direction · ${payment.assetCode}",
                style = MaterialTheme.typography.labelLarge,
                color = RaizBlack,
            )
            Text(
                "${counterparty.take(8)}…${counterparty.takeLast(6)}",
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                ),
                color = RaizBlack.copy(alpha = 0.5f),
            )
        }
        Text(
            "$signo${usdcText(payment.amountStroops)}",
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
            color = accent,
        )
        // Ícono de enlace externo — affordance visual de que la fila es tappable
        if (payment.txHash.isNotBlank()) {
            Spacer(modifier = Modifier.size(6.dp))
            Icon(
                imageVector = Icons.Outlined.OpenInNew,
                contentDescription = stringResource(R.string.profile_history_view_tx),
                tint = RaizPurple.copy(alpha = 0.55f),
                modifier = Modifier.size(15.dp),
            )
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Tab: Mi QR
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun QrTab(publicKey: String) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = stringResource(R.string.profile_qr_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = RaizBlack.copy(alpha = 0.7f),
        )
        QrCard(
            content = publicKey,
            caption = "${publicKey.take(12)}…${publicKey.takeLast(8)}",
            sizeDp = 240,
        )
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Tab: Configuración
// ─────────────────────────────────────────────────────────────────────────────

@Composable
internal fun ConfigTab(
    state: ProfileUiState,
    /** Dinero del pago sin señal que aún se está moviendo. */
    unfinished: Unfinished?,
    appLockEnabled: Boolean,
    appLockAvailable: Boolean,
    onToggleLock: (Boolean) -> Unit,
    onRisks: () -> Unit,
    onLogout: () -> Unit,
    /** Lleva a Depositar para terminar un depósito que quedó a medio camino. */
    onFinishDeposit: () -> Unit,
    onBecomeMerchant: () -> Unit,
    onRedeemInvite: () -> Unit,
) {
    // Estado local para el diálogo de confirmación de "Eliminar cuenta".
    var mostrarDialogoEliminar by remember { mutableStateOf(false) }
    // Wallet passkey con un depósito en camino: se avisa antes de salir (el dinero queda en la
    // cuenta de depósito de este teléfono hasta volver a entrar con la misma passkey).
    var mostrarDialogoDeposito by remember { mutableStateOf(false) }
    val salirConDeposito: () -> Unit = {
        if (state.depositInTransit) {
            mostrarDialogoDeposito = true
        } else {
            onLogout()
        }
    }
    // Lo mismo con un bolsillo abierto o pagos por cobrar. Es lo primero que se dice.
    var mostrarDialogoSinSenal by remember { mutableStateOf(false) }
    val salir: () -> Unit = {
        if (unfinished != null) {
            mostrarDialogoSinSenal = true
        } else {
            salirConDeposito()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {

        // Cambio a comerciante (turista que quiere registrar su negocio).
        if (state.effectiveRole == UserRole.TOURIST) {
            OutlinedButton(
                onClick = onBecomeMerchant,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = RaizGreen,
                ),
            ) {
                Text(stringResource(R.string.profile_settings_become_merchant), style = MaterialTheme.typography.labelLarge)
            }
            // Cambio a residente. Propuestas, la otra entrada al canje, solo sale en la barra de quien
            // ya es residente o eligió serlo al crear la cuenta: quien recupera su wallet no la ve.
            OutlinedButton(
                onClick = onRedeemInvite,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = RaizGreen,
                ),
            ) {
                Text(stringResource(R.string.profile_settings_redeem_invite), style = MaterialTheme.typography.labelLarge)
            }
        }

        // Seguridad — bloqueo biométrico.
        SecuritySettingsCard(
            enabled = appLockEnabled,
            available = appLockAvailable,
            onToggle = onToggleLock,
        )
        RisksCard(onRisks)

        Spacer(modifier = Modifier.height(4.dp))

        // Cerrar sesión — limpia el acceso local. La passkey queda sincronizada en Google
        // Password Manager y la semilla BIP-39 sigue siendo recuperable: el usuario puede
        // volver a entrar cuando quiera. Solo se avisa si queda dinero en camino.
        OutlinedButton(
            onClick = salir,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.profile_settings_logout), style = MaterialTheme.typography.labelLarge)
        }

        // Eliminar cuenta — muestra un diálogo de advertencia antes de actuar.
        // A nivel on-chain la cuenta no se borra; solo se borra el acceso del dispositivo.
        OutlinedButton(
            onClick = { mostrarDialogoEliminar = true },
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.outlinedButtonColors(
                contentColor = RaizError,
            ),
        ) {
            Text(stringResource(R.string.profile_settings_delete_account), style = MaterialTheme.typography.labelLarge)
        }
    }

    // Diálogo de advertencia antes de "eliminar" la cuenta del dispositivo.
    if (mostrarDialogoEliminar) {
        AlertDialog(
            onDismissRequest = { mostrarDialogoEliminar = false },
            title = {
                Text(
                    text = stringResource(R.string.profile_delete_title),
                    style = MaterialTheme.typography.titleMedium,
                )
            },
            text = {
                Text(
                    text = stringResource(R.string.profile_delete_message),
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        mostrarDialogoEliminar = false
                        salir()
                    },
                ) {
                    Text(
                        text = stringResource(R.string.profile_delete_confirm),
                        color = RaizError,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { mostrarDialogoEliminar = false }) {
                    Text(
                        text = stringResource(R.string.profile_delete_cancel),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            },
        )
    }

    if (mostrarDialogoSinSenal && unfinished != null) {
        OfflineLogoutDialog(
            unfinished = unfinished,
            onStay = { mostrarDialogoSinSenal = false },
            onLeave = {
                mostrarDialogoSinSenal = false
                salirConDeposito()
            },
        )
    }

    // Aviso antes de salir con un depósito passkey a medio camino. No bloquea: se puede salir
    // igual, y la cuenta de depósito (ligada a su smart account) no se borra al cerrar sesión.
    if (mostrarDialogoDeposito) {
        AlertDialog(
            onDismissRequest = { mostrarDialogoDeposito = false },
            title = {
                Text(
                    text = stringResource(R.string.profile_deposit_title),
                    style = MaterialTheme.typography.titleMedium,
                )
            },
            text = {
                Text(
                    text = stringResource(R.string.profile_deposit_message),
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        mostrarDialogoDeposito = false
                        onFinishDeposit()
                    },
                ) {
                    Text(
                        text = stringResource(R.string.profile_deposit_finish),
                        color = RaizGreen,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        mostrarDialogoDeposito = false
                        onLogout()
                    },
                ) {
                    Text(
                        text = stringResource(R.string.profile_deposit_logout),
                        color = RaizError,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            },
        )
    }
}

/** El bloqueo de la app. Apagarlo pide la huella: si no, quien coja el teléfono con la app abierta podría apagarlo y pagar. */
@Composable
internal fun SecuritySettingsCard(
    enabled: Boolean,
    available: Boolean,
    onToggle: (Boolean) -> Unit,
    confirm: DeviceConfirm = rememberDeviceConfirm(),
) {
    val title = stringResource(R.string.profile_security_title)
    val turnOff = stringResource(R.string.profile_security_turn_off)
    val turnOffConfirm = stringResource(R.string.profile_security_turn_off_confirm)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(RaizWhite)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Lock, contentDescription = null, tint = RaizGreen)
        Spacer(modifier = Modifier.size(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                color = RaizBlack,
            )
            Text(
                text = stringResource(
                    if (available) R.string.profile_security_available else R.string.profile_security_unavailable,
                ),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
                color = RaizBlack.copy(alpha = 0.6f),
            )
        }
        Switch(
            checked = enabled && available,
            enabled = available,
            onCheckedChange = { on -> if (on) onToggle(true) else confirm(turnOff, turnOffConfirm) { onToggle(false) } },
            // El título es otro nodo: sin esto, un lector de pantalla no dice qué se enciende.
            modifier = Modifier.semantics { contentDescription = title },
            colors = SwitchDefaults.colors(
                checkedThumbColor = RaizWhite,
                checkedTrackColor = RaizGreen,
            ),
        )
    }
}

/** Abre «Lo que conviene saber», para leerlo sin estar pagando ni cobrando. */
@Composable
private fun RisksCard(onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(RaizWhite)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Info, contentDescription = null, tint = RaizGreen)
        Spacer(modifier = Modifier.size(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(text = stringResource(R.string.risks_title), style = MaterialTheme.typography.labelLarge, color = RaizBlack)
            Text(
                text = stringResource(R.string.risks_intro),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
                color = RaizBlack.copy(alpha = 0.6f),
            )
        }
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = RaizGreen)
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Helpers
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun CenteredSpinner() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(40.dp),
        contentAlignment = Alignment.Center,
    ) {
        CircularProgressIndicator(color = RaizGreen)
    }
}

@Composable
private fun CenteredText(text: String) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            color = RaizBlack.copy(alpha = 0.7f),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}
