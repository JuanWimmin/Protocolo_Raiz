package com.raiz.app.ui.deposit

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.OpenInNew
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
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.raiz.app.R
import com.raiz.app.data.anchor.AnchorDepositState
import com.raiz.app.data.anchor.AnchorDepositStatus
import com.raiz.app.data.stellar.SwapMath
import com.raiz.app.ui.components.RaizSuccessAnimation
import com.raiz.app.ui.i18n.resolve
import com.raiz.app.ui.i18n.usdcNumber
import com.raiz.app.ui.i18n.usdcText
import com.raiz.app.ui.theme.RaizBlack
import com.raiz.app.ui.theme.RaizError
import com.raiz.app.ui.theme.RaizGreen
import com.raiz.app.ui.theme.RaizPurple
import com.raiz.app.ui.theme.RaizWhite
import com.raiz.app.ui.theme.RaizYellow
import com.raiz.app.ui.util.StellarExpert

/**
 * Pantalla "Depositar USDC" — on-ramp SEP-24 contra el testanchor del SDF, para TODAS las
 * wallets (semilla y passkey).
 *
 * El USDC que entrega el anchor de prueba (`testanchor.stellar.org`) es SIEMPRE distinto al
 * USDC (Blend) que usa el fondo del barrio — nunca se suma al balance principal de la wallet.
 * Tras el depósito la app lo convierte al USDC del fondo (sola, si el precio pasa la guarda) y,
 * en wallets passkey, lo envía de la cuenta de depósito al smart account.
 */
@Composable
fun DepositScreen(
    onBack: () -> Unit,
    viewModel: DepositViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current

    // Al volver del Custom Tab (o de otra app) reanuda el polling / el cierre si hace falta.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) viewModel.onResume()
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    // Evento one-shot: abre la URL interactiva SEP-24 en una Custom Tab.
    LaunchedEffect(Unit) {
        viewModel.openUrl.collect { url -> CustomTabs.open(context, url) }
    }

    Scaffold(containerColor = MaterialTheme.colorScheme.background) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            TopBar(onBack = onBack)

            when (state.phase) {
                DepositPhase.COMPLETED -> CompletedBody(state = state, viewModel = viewModel, onDone = onBack)
                else -> DefaultBody(state = state, viewModel = viewModel, onDone = onBack)
            }
        }
    }
}

// ── Barra superior ───────────────────────────────────────────────────────────

@Composable
private fun TopBar(onBack: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(Icons.Outlined.ArrowBack, contentDescription = stringResource(R.string.common_back), tint = RaizBlack)
        }
    }
}

// ── Cuerpo por defecto (todas las fases salvo COMPLETED) ──────────────────────

@Composable
private fun DefaultBody(state: DepositUiState, viewModel: DepositViewModel, onDone: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = stringResource(R.string.deposit_header_title),
            style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
            color = RaizBlack,
        )
        Text(
            text = stringResource(R.string.deposit_header_subtitle, state.anchorDomain),
            style = MaterialTheme.typography.bodyMedium,
            color = RaizBlack.copy(alpha = 0.6f),
        )

        AnchorBalanceCard(state = state)

        Text(
            text = stringResource(R.string.deposit_header_note),
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
            color = RaizBlack.copy(alpha = 0.5f),
        )

        // Lo que haya quedado a medio camino se muestra (y se termina) aunque el anchor no
        // responda: ni la conversión ni el envío a la wallet dependen de él.
        val showSettlement = state.phase == DepositPhase.READY || state.phase == DepositPhase.ANCHOR_UNAVAILABLE
        if (showSettlement && state.isPasskey && hasDepositInTransit(state)) {
            DepositInTransitCard(state = state, onFinish = viewModel::retryQuote)
        }
        if (showSettlement && showConvertCard(state)) {
            ConvertCard(
                state = state,
                onConvert = viewModel::convertAnchorUsdc,
                onRetry = viewModel::retryQuote,
                onDemoUsdc = viewModel::requestDemoUsdc,
            )
        }
        if (showSettlement && showForwardCard(state)) {
            ForwardCard(state = state, onRetry = viewModel::retryForward)
        }

        when (state.phase) {
            DepositPhase.LOADING_INFO -> LoadingCard(texto = stringResource(R.string.deposit_loading_message))
            DepositPhase.ANCHOR_UNAVAILABLE -> AnchorUnavailableCard(
                state = state,
                onRetry = viewModel::retryAnchor,
                onDemoUsdc = viewModel::requestDemoUsdc,
                onDone = onDone,
            )
            DepositPhase.NEEDS_XLM -> NeedsXlmCard(onFund = viewModel::fundWithFriendbot)
            DepositPhase.READY -> {
                if (state.isPasskey) PasskeyInfoCard()
                ReadyCard(
                    state = state,
                    onAmountChange = viewModel::onAmountChange,
                    onDeposit = viewModel::startDeposit,
                )
            }
            DepositPhase.PREPARING -> LoadingCard(
                texto = state.stepLabel?.resolve() ?: stringResource(R.string.deposit_preparing_message),
            )
            DepositPhase.AWAITING_USER, DepositPhase.POLLING -> AwaitingCard(
                state = state,
                onReopen = viewModel::reopenInteractive,
                onCancel = viewModel::reset,
            )
            DepositPhase.TIMED_OUT -> TimedOutCard(
                onResume = viewModel::resumePolling,
                onBack = viewModel::reset,
            )
            DepositPhase.FAILED -> FailedCard(
                message = state.error?.resolve() ?: stringResource(R.string.deposit_failed_default),
                onRetry = viewModel::reset,
            )
            DepositPhase.COMPLETED -> Unit // manejado en DepositScreen (CompletedBody)
        }

        Spacer(modifier = Modifier.height(8.dp))
    }
}

/**
 * La card de conversión aparece con saldo del anchor que convertir o cuando la conversión ya
 * arrancó: tras convertir el saldo queda en 0 y la card debe seguir mostrando el resultado y
 * el hash.
 */
private fun showConvertCard(state: DepositUiState): Boolean =
    state.anchorUsdcBalanceStroops > 0L || state.swap !is SwapState.Idle

/** La card del envío a la wallet solo existe en passkey, con USDC del fondo pendiente o un envío en curso/terminado. */
private fun showForwardCard(state: DepositUiState): Boolean =
    state.isPasskey && (state.fundPendingStroops > 0L || state.forward !is ForwardState.Idle)

/** Passkey: ¿queda dinero en la cuenta de depósito (o una tx propia sin confirmar)? */
private fun hasDepositInTransit(state: DepositUiState): Boolean =
    state.anchorUsdcBalanceStroops > 0L || state.fundPendingStroops > 0L ||
        state.swap is SwapState.Quoting || state.swap is SwapState.Quoted ||
        state.swap is SwapState.Submitting || state.swap is SwapState.Confirming ||
        state.forward is ForwardState.Sending || state.forward is ForwardState.Confirming ||
        state.forward is ForwardState.Failed

/**
 * Passkey: queda dinero en la cuenta de depósito, el cierre no está corriendo y ninguna otra
 * card ofrece ya la acción (convertir, reintentar) ni hay una transacción confirmándose: hace
 * falta un tap en "Terminar depósito".
 */
private fun needsFinishTap(state: DepositUiState): Boolean {
    val anotherCardOffersAction = state.swap is SwapState.Quoted || state.swap is SwapState.Failed ||
        state.forward is ForwardState.Failed
    return state.isPasskey && !state.settling && !anotherCardOffersAction &&
        state.swap !is SwapState.Confirming && state.forward !is ForwardState.Confirming &&
        (state.anchorUsdcBalanceStroops > 0L || state.fundPendingStroops > 0L)
}

// ── Card negra de saldo (siempre visible salvo COMPLETED) ─────────────────────

@Composable
private fun AnchorBalanceCard(state: DepositUiState) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(RaizBlack)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = stringResource(R.string.deposit_balance_label),
            style = MaterialTheme.typography.bodyMedium,
            color = RaizWhite.copy(alpha = 0.7f),
        )
        Text(
            text = usdcText(state.anchorUsdcBalanceStroops),
            style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
            color = RaizYellow,
        )
        if (state.account.isNotBlank()) {
            Text(
                // Passkey: la cuenta que recibe del anchor no es la wallet del usuario sino su
                // cuenta de depósito; se rotula para que una G… desconocida no confunda.
                text = if (state.isPasskey) {
                    stringResource(R.string.deposit_balance_deposit_account, shortAddress(state.account))
                } else {
                    shortAddress(state.account)
                },
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
                color = RaizWhite.copy(alpha = 0.5f),
            )
        }
    }
}

// ── Passkey: aviso de depósito en camino ──────────────────────────────────────

/**
 * Wallet passkey con dinero todavía en la cuenta de depósito (USDC del anchor sin convertir,
 * USDC del fondo sin enviar, o una transacción propia sin confirmar). La app lo termina sola;
 * el botón solo aparece si la cadena se detuvo sin que otra card ofrezca ya la acción.
 */
@Composable
private fun DepositInTransitCard(state: DepositUiState, onFinish: () -> Unit) {
    val needsTap = needsFinishTap(state)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(RaizYellow.copy(alpha = 0.18f))
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.deposit_transit_title),
            style = MaterialTheme.typography.labelLarge,
            color = RaizBlack,
        )
        Text(
            text = stringResource(R.string.deposit_transit_message),
            style = MaterialTheme.typography.bodyMedium,
            color = RaizBlack.copy(alpha = 0.7f),
        )
        if (needsTap) {
            Button(
                onClick = onFinish,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = RaizGreen, contentColor = RaizWhite),
                shape = RoundedCornerShape(12.dp),
            ) {
                Text(stringResource(R.string.deposit_transit_finish), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

// ── Convertir a USDC del fondo (pool de liquidez de testnet) ──────────────────

/**
 * Card de la conversión "USDC del anchor de prueba → USDC del fondo (Blend)"
 * vía un `PathPaymentStrictSendOperation` NO custodial (firma la cuenta operativa,
 * destino esa misma cuenta). En mainnet este paso no existiría — el USDC de Circle
 * es uno solo; en testnet el anchor de prueba emite otro USDC distinto al de Blend.
 *
 * Tras un depósito la conversión arranca sola si la cotización pasa la guarda de precio
 * (≥ 97 % de lo enviado). Si no la pasa, la card muestra la cotización, el aviso y los
 * botones; por debajo del 50 % solo deja volver a cotizar.
 *
 * `send` sale de [SwapState.Done] cuando ya terminó (el saldo del anchor ya se refrescó a 0
 * en ese punto) o del saldo actual en el resto de sub-estados.
 */
@Composable
private fun ConvertCard(
    state: DepositUiState,
    onConvert: () -> Unit,
    onRetry: () -> Unit,
    onDemoUsdc: () -> Unit,
) {
    val swap = state.swap
    val send = if (swap is SwapState.Done) swap.sendStroops else state.anchorUsdcBalanceStroops

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .border(1.dp, RaizPurple, RoundedCornerShape(16.dp))
            .background(RaizWhite)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(R.string.deposit_convert_title),
            style = MaterialTheme.typography.labelLarge,
            color = RaizBlack,
        )
        // Sin saldo conocido (no se pudo leer la cuenta, o la conversión se recuperó por su hash
        // antes de leerla) no se afirma "Tienes 0 USDC": habla solo el estado de más abajo.
        if (swap is SwapState.Done || send > 0L) {
            Text(
                // usdcText() ya incluye la unidad ("4,5 USDC").
                text = if (swap is SwapState.Done) {
                    stringResource(R.string.deposit_convert_done_summary, usdcText(send))
                } else {
                    stringResource(R.string.deposit_convert_balance_summary, usdcText(send))
                },
                style = MaterialTheme.typography.bodyMedium,
                color = RaizBlack.copy(alpha = 0.7f),
            )
        }

        when (swap) {
            is SwapState.Idle -> Unit

            is SwapState.Quoting ->
                SpinnerRow(texto = stringResource(R.string.deposit_convert_quoting), color = RaizPurple)

            is SwapState.Quoted -> when (swap.guard) {
                SwapMath.QuoteGuard.OK -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = stringResource(R.string.deposit_convert_quote, usdcText(swap.destStroops)),
                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
                        color = RaizBlack.copy(alpha = 0.6f),
                    )
                    Button(
                        onClick = onConvert,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = RaizPurple, contentColor = RaizWhite),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text(
                            stringResource(R.string.deposit_convert_action, usdcText(swap.sendStroops)),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }

                // Fuera de la guarda de precio: NO se convierte sola.
                SwapMath.QuoteGuard.BELOW_AUTO, SwapMath.QuoteGuard.BELOW_HARD_FLOOR -> PriceGuardNotice(
                    swap = swap,
                    isPasskey = state.isPasskey,
                    faucet = state.demoFaucet,
                    onConvert = onConvert,
                    onRetry = onRetry,
                    onDemoUsdc = onDemoUsdc,
                )
            }

            is SwapState.Submitting -> SpinnerRow(
                texto = state.swapStepLabel?.resolve() ?: stringResource(R.string.deposit_convert_sending),
                color = RaizPurple,
            )

            is SwapState.Confirming -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = if (state.settling) {
                        stringResource(R.string.deposit_convert_confirming_checking, shortHash(swap.txHash))
                    } else {
                        stringResource(R.string.deposit_convert_confirming, shortHash(swap.txHash))
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = RaizBlack.copy(alpha = 0.7f),
                )
                // El sondeo se detuvo sin veredicto. Volver a comprobar es seguro: primero se
                // resuelve esa tx por su hash y no se construye otra mientras pueda entrar.
                if (!state.settling) CheckNowButton(onClick = onRetry)
            }

            is SwapState.Done -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = when {
                        swap.destStroops <= 0L -> stringResource(R.string.deposit_convert_done)
                        swap.destIsExact ->
                            stringResource(R.string.deposit_convert_done_exact, usdcNumber(swap.destStroops))
                        else -> stringResource(R.string.deposit_convert_done_estimate, usdcNumber(swap.destStroops))
                    },
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                    color = RaizGreen,
                )
                TxChip(hash = swap.txHash)
            }

            is SwapState.Failed -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(text = swap.text.resolve(), style = MaterialTheme.typography.bodyMedium, color = RaizError)
                Button(
                    onClick = onRetry,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = RaizBlack, contentColor = RaizWhite),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text(stringResource(R.string.deposit_action_retry), style = MaterialTheme.typography.labelLarge)
                }
            }
        }

        Text(
            text = stringResource(R.string.deposit_convert_mainnet_note),
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 11.sp),
            color = RaizBlack.copy(alpha = 0.45f),
        )
    }
}

/**
 * Aviso de la guarda de precio: la cotización del pool está lejos de 1 a 1 y por eso la app no
 * convirtió sola. Entre el 50 % y el 97 % se puede convertir a mano ("Convertir de todos modos");
 * por debajo del 50 % solo se ofrece volver a cotizar.
 */
@Composable
private fun PriceGuardNotice(
    swap: SwapState.Quoted,
    /** Dónde sigue el USDC: en la cuenta de depósito (passkey) o en la cuenta (semilla). */
    isPasskey: Boolean,
    faucet: DemoFaucetState,
    onConvert: () -> Unit,
    onRetry: () -> Unit,
    onDemoUsdc: () -> Unit,
) {
    val percent = SwapMath.ratioBps(swap.sendStroops, swap.destStroops) / 100
    val belowHardFloor = swap.guard == SwapMath.QuoteGuard.BELOW_HARD_FLOOR
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            text = stringResource(
                if (belowHardFloor) {
                    R.string.deposit_price_guard_warning_hard_floor
                } else {
                    R.string.deposit_price_guard_warning
                },
                usdcNumber(swap.sendStroops),
                usdcNumber(swap.destStroops),
                percent,
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = RaizError,
        )
        Text(
            text = stringResource(
                if (isPasskey) {
                    R.string.deposit_price_guard_note_deposit_account
                } else {
                    R.string.deposit_price_guard_note_account
                },
            ),
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
            color = RaizBlack.copy(alpha = 0.6f),
        )
        Button(
            onClick = onRetry,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = RaizBlack, contentColor = RaizWhite),
            shape = RoundedCornerShape(12.dp),
        ) {
            Text(stringResource(R.string.deposit_price_guard_requote), style = MaterialTheme.typography.labelLarge)
        }
        if (!belowHardFloor) {
            OutlinedButton(
                onClick = onConvert,
                modifier = Modifier.fillMaxWidth(),
                border = androidx.compose.foundation.BorderStroke(1.dp, RaizPurple),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = RaizPurple),
                shape = RoundedCornerShape(12.dp),
            ) {
                Text(
                    stringResource(R.string.deposit_price_guard_convert_anyway),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        } else {
            // Sin conversión posible, la única forma de seguir probando RAÍZ es el USDC demo del
            // relayer: la misma contingencia que cuando el anchor no responde.
            Text(
                text = stringResource(R.string.deposit_price_guard_demo_hint),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
                color = RaizBlack.copy(alpha = 0.6f),
            )
            DemoFaucetFallback(faucet = faucet, onDemoUsdc = onDemoUsdc)
        }
    }
}

/**
 * Contingencia "USDC demo (relayer)": botón, progreso y resultado. La usan el aviso de anchor
 * caído y el de pool de liquidez sin precio — los dos casos en los que el depósito normal no
 * puede terminar en USDC del fondo por causas ajenas a RAÍZ.
 */
@Composable
private fun DemoFaucetFallback(faucet: DemoFaucetState, onDemoUsdc: () -> Unit) {
    if (faucet is DemoFaucetState.Done) {
        Text(
            // El texto lleva la unidad: el argumento es solo el número ("✓ Recibiste 20 USDC demo").
            text = stringResource(R.string.deposit_faucet_done, usdcNumber(faucet.amountStroops)),
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
            color = RaizGreen,
        )
        TxChip(hash = faucet.txHash)
        return
    }
    OutlinedButton(
        onClick = onDemoUsdc,
        enabled = faucet !is DemoFaucetState.Requesting,
        modifier = Modifier.fillMaxWidth(),
        border = androidx.compose.foundation.BorderStroke(1.dp, RaizGreen),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = RaizGreen),
        shape = RoundedCornerShape(12.dp),
    ) {
        Text(stringResource(R.string.deposit_faucet_action), style = MaterialTheme.typography.labelLarge)
    }
    if (faucet is DemoFaucetState.Requesting) {
        SpinnerRow(
            texto = faucet.stepLabel?.resolve() ?: stringResource(R.string.deposit_faucet_requesting),
            color = RaizGreen,
        )
    }
    if (faucet is DemoFaucetState.Failed) {
        Text(text = faucet.text.resolve(), style = MaterialTheme.typography.bodyMedium, color = RaizError)
    }
}

/** "Comprobar ahora": relanza el cierre cuando una transacción quedó sin veredicto y nadie la sondea. */
@Composable
private fun CheckNowButton(onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        border = androidx.compose.foundation.BorderStroke(1.dp, RaizBlack),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = RaizBlack),
        shape = RoundedCornerShape(12.dp),
    ) {
        Text(stringResource(R.string.deposit_action_check_now), style = MaterialTheme.typography.labelLarge)
    }
}

// ── Passkey: envío del USDC del fondo a la wallet ─────────────────────────────

/**
 * Último tramo del depósito de una wallet passkey: la cuenta de depósito envía el USDC del
 * fondo al smart account (`transfer` del SAC). El smart account solo recibe: sin huella.
 */
@Composable
private fun ForwardCard(state: DepositUiState, onRetry: () -> Unit) {
    val forward = state.forward
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .border(1.dp, RaizGreen, RoundedCornerShape(16.dp))
            .background(RaizWhite)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(R.string.deposit_forward_title),
            style = MaterialTheme.typography.labelLarge,
            color = RaizBlack,
        )
        when (forward) {
            is ForwardState.Idle -> Text(
                // El texto lleva la unidad: el argumento es solo el número.
                text = stringResource(R.string.deposit_forward_pending, usdcNumber(state.fundPendingStroops)),
                style = MaterialTheme.typography.bodyMedium,
                color = RaizBlack.copy(alpha = 0.7f),
            )

            is ForwardState.Sending ->
                SpinnerRow(texto = stringResource(R.string.deposit_forward_sending), color = RaizGreen)

            is ForwardState.Confirming -> if (forward.stalled) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = if (state.settling) {
                            stringResource(R.string.deposit_forward_confirming_checking, shortHash(forward.txHash))
                        } else {
                            stringResource(R.string.deposit_forward_confirming, shortHash(forward.txHash))
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = RaizBlack.copy(alpha = 0.7f),
                    )
                    if (!state.settling) CheckNowButton(onClick = onRetry)
                }
            } else {
                SpinnerRow(texto = stringResource(R.string.deposit_forward_confirming_spinner), color = RaizGreen)
            }

            is ForwardState.Done -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    // usdcText() ya incluye la unidad.
                    text = stringResource(R.string.deposit_forward_done, usdcText(forward.amountStroops)),
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                    color = RaizGreen,
                )
                TxChip(hash = forward.txHash)
                Text(
                    text = stringResource(R.string.deposit_forward_done_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = RaizBlack.copy(alpha = 0.7f),
                )
            }

            is ForwardState.Failed -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(text = forward.text.resolve(), style = MaterialTheme.typography.bodyMedium, color = RaizError)
                Button(
                    onClick = onRetry,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = RaizBlack, contentColor = RaizWhite),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text(stringResource(R.string.deposit_action_retry), style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

// ── Piezas compartidas ────────────────────────────────────────────────────────

@Composable
private fun SpinnerRow(texto: String, color: Color) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        CircularProgressIndicator(color = color, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
        Text(
            text = texto,
            style = MaterialTheme.typography.bodyMedium,
            color = RaizBlack.copy(alpha = 0.6f),
        )
    }
}

/** Chip verde "Ver en Stellar Expert · abc123…xyz789": abre la transacción en el explorador. */
@Composable
private fun TxChip(hash: String) {
    val context = LocalContext.current
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(24.dp))
            .background(RaizGreen)
            .clickable { StellarExpert.open(context, StellarExpert.txUrl(hash)) }
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.Outlined.OpenInNew,
            contentDescription = null,
            tint = RaizWhite,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = stringResource(R.string.deposit_tx_chip, shortAddress(hash)),
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold, fontSize = 12.sp),
            color = RaizWhite,
        )
    }
}

// ── Fases ─────────────────────────────────────────────────────────────────────

@Composable
private fun LoadingCard(texto: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(RaizWhite)
            .padding(20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CircularProgressIndicator(color = RaizGreen, strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
        Text(text = texto, style = MaterialTheme.typography.bodyMedium, color = RaizBlack.copy(alpha = 0.75f))
    }
}

/**
 * Wallet passkey: explica en una frase la cuenta de depósito. SEP-10 clásico solo autentica
 * cuentas Ed25519 (G…); la autenticación directa del smart account (SEP-45) — que el anchor de
 * prueba SÍ ofrece ya — está en el roadmap de RAÍZ.
 */
@Composable
private fun PasskeyInfoCard() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(RaizWhite)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.deposit_passkey_info_title),
            style = MaterialTheme.typography.labelLarge,
            color = RaizBlack,
        )
        Text(
            text = stringResource(R.string.deposit_passkey_info_message),
            style = MaterialTheme.typography.bodyMedium,
            color = RaizBlack.copy(alpha = 0.7f),
        )
        Text(
            text = stringResource(R.string.deposit_passkey_info_roadmap),
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
            color = RaizBlack.copy(alpha = 0.5f),
        )
    }
}

/**
 * El anchor de prueba no respondió (toml / `/info`). Se puede reintentar o, como contingencia
 * — también en builds release —, pedir USDC demo (Blend) al relayer directo a la wallet.
 */
@Composable
private fun AnchorUnavailableCard(
    state: DepositUiState,
    onRetry: () -> Unit,
    onDemoUsdc: () -> Unit,
    onDone: () -> Unit,
) {
    val faucet = state.demoFaucet
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(RaizWhite)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(
                if (state.anchorUntrusted) R.string.deposit_untrusted_title else R.string.deposit_unavailable_title,
            ),
            style = MaterialTheme.typography.labelLarge,
            color = RaizBlack,
        )
        Text(
            text = stringResource(
                if (state.anchorUntrusted) R.string.error_anchor_untrusted else R.string.deposit_unavailable_message,
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = RaizBlack.copy(alpha = 0.7f),
        )

        if (faucet !is DemoFaucetState.Done) {
            Button(
                onClick = onRetry,
                enabled = faucet !is DemoFaucetState.Requesting,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = RaizBlack, contentColor = RaizWhite),
                shape = RoundedCornerShape(12.dp),
            ) {
                Text(stringResource(R.string.deposit_action_retry), style = MaterialTheme.typography.labelLarge)
            }
        }
        DemoFaucetFallback(faucet = faucet, onDemoUsdc = onDemoUsdc)
        if (faucet is DemoFaucetState.Done) {
            Button(
                onClick = onDone,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = RaizGreen, contentColor = RaizWhite),
                shape = RoundedCornerShape(12.dp),
            ) {
                Text(
                    stringResource(R.string.deposit_action_back_to_wallet),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
        Text(
            text = stringResource(R.string.deposit_unavailable_demo_note),
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 11.sp),
            color = RaizBlack.copy(alpha = 0.45f),
        )
    }
}

@Composable
private fun NeedsXlmCard(onFund: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(RaizYellow.copy(alpha = 0.18f))
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = stringResource(R.string.deposit_needs_xlm_title),
            style = MaterialTheme.typography.labelLarge,
            color = RaizBlack,
        )
        Text(
            text = stringResource(R.string.deposit_needs_xlm_message),
            style = MaterialTheme.typography.bodyMedium,
            color = RaizBlack.copy(alpha = 0.7f),
        )
        Button(
            onClick = onFund,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = RaizGreen, contentColor = RaizWhite),
            shape = RoundedCornerShape(12.dp),
        ) {
            Text(stringResource(R.string.deposit_needs_xlm_fund), style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun ReadyCard(
    state: DepositUiState,
    onAmountChange: (String) -> Unit,
    onDeposit: () -> Unit,
) {
    val min = state.minUsdc ?: 1.0
    val max = state.maxUsdc ?: 10.0
    // Un cierre en curso o una tx propia sin confirmar y un depósito nuevo no se solapan
    // (comparten cuenta y secuencia).
    val busy = state.settling ||
        state.swap is SwapState.Submitting || state.swap is SwapState.Confirming ||
        state.forward is ForwardState.Sending || state.forward is ForwardState.Confirming
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(RaizWhite)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        OutlinedTextField(
            value = state.amountInput,
            onValueChange = onAmountChange,
            label = { Text(stringResource(R.string.deposit_ready_amount_label)) },
            suffix = { Text(stringResource(R.string.common_usdc_suffix)) },
            supportingText = {
                Text(
                    state.amountError?.resolve() ?: stringResource(
                        R.string.deposit_ready_amount_limits,
                        usdcNumber(usdcLimitToStroops(min)),
                        usdcNumber(usdcLimitToStroops(max)),
                    ),
                )
            },
            isError = state.amountError != null,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth(),
        )
        Button(
            onClick = onDeposit,
            enabled = state.amountError == null && !busy,
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = RaizYellow,
                contentColor = RaizBlack,
                disabledContainerColor = RaizYellow.copy(alpha = 0.5f),
                disabledContentColor = RaizBlack.copy(alpha = 0.5f),
            ),
            shape = RoundedCornerShape(14.dp),
        ) {
            Text(stringResource(R.string.deposit_ready_deposit), style = MaterialTheme.typography.labelLarge)
        }
        DepositSteps(isPasskey = state.isPasskey)
    }
}

@Composable
private fun DepositSteps(isPasskey: Boolean) {
    val steps = if (isPasskey) {
        listOf(
            R.string.deposit_ready_step_passkey_1,
            R.string.deposit_ready_step_passkey_2,
            R.string.deposit_ready_step_interactive,
            R.string.deposit_ready_step_passkey_4,
        )
    } else {
        listOf(
            R.string.deposit_ready_step_seed_1,
            R.string.deposit_ready_step_seed_2,
            R.string.deposit_ready_step_interactive,
            R.string.deposit_ready_step_seed_4,
        )
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        steps.forEach { step ->
            Text(
                text = stringResource(step),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
                color = RaizBlack.copy(alpha = 0.55f),
            )
        }
    }
}

@Composable
private fun AwaitingCard(
    state: DepositUiState,
    onReopen: () -> Unit,
    onCancel: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(RaizWhite)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        state.status?.let { StatusChip(it) }
        Text(
            text = stringResource(statusHumanLabel(state.phase, state.status)),
            style = MaterialTheme.typography.bodyMedium,
            color = RaizBlack.copy(alpha = 0.75f),
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CircularProgressIndicator(color = RaizGreen, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
            Text(
                text = stringResource(R.string.deposit_awaiting_elapsed, state.elapsedSec),
                style = MaterialTheme.typography.bodyMedium,
                color = RaizBlack.copy(alpha = 0.6f),
            )
        }
        // Tras una restauración del proceso la URL interactiva no se conserva (lleva el
        // token del anchor; SavedStateHandle acabaría en disco) y `more_info_url` llega con
        // la primera respuesta del anchor: hasta entonces el botón no tiene nada que abrir.
        val canReopen = state.interactiveUrl != null || state.status?.moreInfoUrl != null
        OutlinedButton(
            onClick = onReopen,
            enabled = canReopen,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
        ) {
            Text(
                text = stringResource(R.string.deposit_awaiting_reopen),
                color = if (canReopen) RaizBlack else RaizBlack.copy(alpha = 0.4f),
            )
        }
        TextButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.deposit_awaiting_cancel), color = RaizBlack.copy(alpha = 0.6f))
        }
    }
}

@Composable
private fun StatusChip(status: AnchorDepositStatus) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(RaizPurple)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(
            text = status.rawStatus,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold, fontSize = 11.sp),
            color = RaizWhite,
        )
    }
}

@Composable
private fun TimedOutCard(onResume: () -> Unit, onBack: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(RaizWhite)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(R.string.deposit_timed_out_title),
            style = MaterialTheme.typography.labelLarge,
            color = RaizBlack,
        )
        Text(
            text = stringResource(R.string.deposit_timed_out_message),
            style = MaterialTheme.typography.bodyMedium,
            color = RaizBlack.copy(alpha = 0.6f),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = onResume,
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(containerColor = RaizGreen, contentColor = RaizWhite),
                shape = RoundedCornerShape(12.dp),
            ) {
                Text(
                    stringResource(R.string.deposit_timed_out_keep_waiting),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
            OutlinedButton(
                onClick = onBack,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp),
            ) {
                Text(stringResource(R.string.deposit_timed_out_back), color = RaizBlack)
            }
        }
    }
}

@Composable
private fun FailedCard(message: String, onRetry: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(RaizWhite)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = RaizError,
        )
        Button(
            onClick = onRetry,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = RaizBlack, contentColor = RaizWhite),
            shape = RoundedCornerShape(12.dp),
        ) {
            Text(stringResource(R.string.deposit_action_retry), style = MaterialTheme.typography.labelLarge)
        }
    }
}

// ── Éxito ─────────────────────────────────────────────────────────────────────

/**
 * "¡Depósito recibido!" y, debajo, el cierre a la vista: el chip del pago del anchor, la card
 * de la conversión (con su chip) y — en wallets passkey — la del envío a la wallet (con su chip
 * y el "✓ Llegó a tu wallet"). Los tres chips abren Stellar Expert.
 */
@Composable
private fun CompletedBody(state: DepositUiState, viewModel: DepositViewModel, onDone: () -> Unit) {
    val amountOut = state.status?.amountOutUsdc ?: state.amountInput
    // Lo que pagó el anchor, con los separadores del idioma; si no se puede leer como número, tal cual.
    val amountOutText = decimalUsdcToStroops(amountOut)?.let { usdcText(it) }
        ?: stringResource(R.string.common_amount_usdc, amountOut)
    val hash = state.txHash

    // Con las cards debajo del chip el contenido ya no cabe centrado en pantallas
    // de 360×640 dp: la columna es desplazable (verticalScroll) y los dos
    // Spacer(weight(1f)) que centraban se sustituyen por alturas fijas — weight() dentro
    // de un scroll lanza IllegalStateException (altura no acotada) en Compose.
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(modifier = Modifier.height(24.dp))

        RaizSuccessAnimation(
            titulo = stringResource(R.string.deposit_completed_title),
            subtitulo = stringResource(R.string.deposit_completed_amount, amountOutText),
        )

        if (!hash.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(16.dp))
            TxChip(hash = hash)
        }

        // Solo cuando hay algo que convertir (saldo del anchor ya refrescado > 0) o la
        // conversión ya arrancó (Quoting/Quoted/Submitting/Done/Failed): mientras el
        // refresh post-depósito sigue en vuelo el saldo aún es el previo (0 en el primer
        // depósito) y la card diría "Tienes 0,00 USDC…".
        if (showConvertCard(state)) {
            Spacer(modifier = Modifier.height(16.dp))
            ConvertCard(
                state = state,
                onConvert = viewModel::convertAnchorUsdc,
                onRetry = viewModel::retryQuote,
                onDemoUsdc = viewModel::requestDemoUsdc,
            )
        }

        if (showForwardCard(state)) {
            Spacer(modifier = Modifier.height(16.dp))
            ForwardCard(state = state, onRetry = viewModel::retryForward)
        }

        // El cierre arrancó pero Horizon aún no refleja el pago del anchor: todavía no hay
        // card que mostrar (diría "Tienes 0 USDC…"), solo que la app sigue trabajando.
        if (state.settling && !showConvertCard(state) && !showForwardCard(state)) {
            Spacer(modifier = Modifier.height(16.dp))
            SpinnerRow(texto = stringResource(R.string.deposit_completed_preparing_conversion), color = RaizPurple)
        }

        // Passkey: el cierre se detuvo con dinero todavía en la cuenta de depósito y sin otra
        // card que ofrezca la acción.
        if (needsFinishTap(state)) {
            Spacer(modifier = Modifier.height(16.dp))
            DepositInTransitCard(state = state, onFinish = viewModel::retryQuote)
        }

        Spacer(modifier = Modifier.height(24.dp))

        Button(
            onClick = onDone,
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp),
            colors = ButtonDefaults.buttonColors(containerColor = RaizGreen, contentColor = RaizWhite),
            shape = RoundedCornerShape(12.dp),
        ) {
            Text(stringResource(R.string.deposit_action_back_to_wallet), style = MaterialTheme.typography.labelLarge)
        }

        // El botón nunca se deshabilita: salir no pierde nada, lo pendiente se retoma después.
        if (state.settling) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.deposit_completed_leave_note),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
                color = RaizBlack.copy(alpha = 0.5f),
            )
        }
    }
}

private fun shortAddress(addr: String): String =
    if (addr.length <= 12) addr else "${addr.take(6)}…${addr.takeLast(6)}"

/** Inicio de un hash para los avisos de "aún no se confirma" ("abc123…"). */
private fun shortHash(hash: String): String = if (hash.length <= 6) hash else "${hash.take(6)}…"

@StringRes
private fun statusHumanLabel(phase: DepositPhase, status: AnchorDepositStatus?): Int = when {
    phase == DepositPhase.AWAITING_USER -> R.string.deposit_awaiting_user
    status?.state == AnchorDepositState.PENDING_TRUST -> R.string.deposit_awaiting_pending_trust
    else -> R.string.deposit_awaiting_processing
}
