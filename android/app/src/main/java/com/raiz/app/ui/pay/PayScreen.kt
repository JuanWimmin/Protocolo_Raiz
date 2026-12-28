package com.raiz.app.ui.pay

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.SignalCellularOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.hilt.navigation.compose.hiltViewModel
import com.raiz.app.R
import com.raiz.app.data.model.MerchantCategory
import com.raiz.app.data.model.v2.PaymentReceipt
import com.raiz.app.ui.components.RaizSuccessAnimation
import com.raiz.app.ui.i18n.NO_VALUE
import com.raiz.app.ui.i18n.UiText
import com.raiz.app.ui.i18n.resolve
import com.raiz.app.ui.i18n.textRes
import com.raiz.app.ui.i18n.usdcText
import com.raiz.app.ui.pocket.MainButton
import com.raiz.app.ui.pocket.OfflineHomeViewModel
import com.raiz.app.ui.security.biometricConfirm
import com.raiz.app.ui.theme.RaizBlack
import com.raiz.app.ui.theme.RaizGrayLight
import com.raiz.app.ui.theme.RaizGreen
import com.raiz.app.ui.theme.RaizWhite
import com.raiz.app.ui.theme.RaizYellow
import com.raiz.app.ui.util.StellarExpert
import com.raiz.app.ui.util.busyLabel

/**
 * Pantalla de pago, contra el Pool v2 (C2). El comercio llega por la ruta (`merchant_address`, y el
 * monto si viene del QR de una orden de cobro; si no, lo escribe quien paga).
 *
 * Flujo:
 *   1. Comercio, monto, interruptor del aporte (encendido por defecto) y desglose. El aporte y el
 *      total salen de la simulación de `pay_merchant` con el estado del interruptor: la pantalla no
 *      calcula nada, y sin una simulación válida no se puede confirmar.
 *   2. "Confirmar pago": una cuenta G… firma por la puerta de C1; una wallet passkey, por el kit.
 *   3. El recibo del evento `payment_v2` de la transacción; o el pago hecho sin recibo, o pendiente
 *      (los dos con su enlace y sin invitar a pagar otra vez); o el error con su texto.
 *
 * Mientras se envía, el botón Atrás no cierra la pantalla: el pago entraría igual y nadie lo diría.
 */
@Composable
fun PayScreen(
    onDone: () -> Unit = {},
    onHome: () -> Unit = onDone,
    onPayOffline: () -> Unit = {},
    viewModel: PayViewModel = hiltViewModel(),
    offline: OfflineHomeViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsState()
    val offlineState by offline.state.collectAsState()

    // El Activity es necesario para que el Credential Manager pueda mostrar el
    // selector de passkey (WebAuthn). Se captura aquí (composable raíz del screen)
    // para pasarlo a la acción confirm() del ViewModel — patrón idéntico al de
    // CreatePasskeyWalletScreen. En la rama de cuenta G… se ignora.
    val context = LocalContext.current

    BackHandler(enabled = (state as? PayUiState.Editing)?.submitting == true) {}

    PayContent(
        state = state,
        onAmountChange = viewModel::updateAmount,
        onToggleContribution = viewModel::toggleContribution,
        onRetryQuote = viewModel::retryQuote,
        onConfirm = { viewModel.confirm(context as? Activity) },
        onDone = onDone,
        onHome = onHome,
        onPayOffline = onPayOffline.takeIf { offlineState.canPay },
    )
}

/**
 * La pantalla sin ViewModel: lo que muestra sale de [state]. Tras pagar se va a Inicio ([onHome]); tras un error, atrás
 * ([onDone]) o, si no hubo señal ni para empezar y hay con qué, a pagar sin ella ([onPayOffline]).
 */
@Composable
internal fun PayContent(
    state: PayUiState,
    onAmountChange: (String) -> Unit,
    onToggleContribution: () -> Unit,
    onRetryQuote: () -> Unit,
    onConfirm: () -> Unit,
    onDone: () -> Unit,
    onHome: () -> Unit,
    onPayOffline: (() -> Unit)? = null,
) {
    Scaffold(containerColor = MaterialTheme.colorScheme.background) { padding ->
        when (val s = state) {
            PayUiState.Loading -> Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CircularProgressIndicator(color = RaizGreen)
                Spacer(modifier = Modifier.height(12.dp))
                Text(stringResource(R.string.pay_loading_message), color = RaizBlack)
            }
            is PayUiState.Editing -> PayEditing(
                state = s,
                onAmountChange = onAmountChange,
                onToggleContribution = onToggleContribution,
                onRetryQuote = onRetryQuote,
                onConfirm = onConfirm,
                contentPadding = padding,
            )
            is PayUiState.Paid -> PayPaid(
                state = s,
                onDone = onHome,
                contentPadding = padding,
            )
            is PayUiState.PaidWithoutReceipt -> PayUnconfirmed(
                title = R.string.pay_no_receipt_title,
                message = R.string.pay_no_receipt_message,
                txHash = s.txHash,
                onDone = onHome,
                contentPadding = padding,
            )
            is PayUiState.Pending -> PayUnconfirmed(
                title = R.string.pay_pending_title,
                message = R.string.pay_pending_message,
                txHash = s.txHash,
                onDone = onHome,
                contentPadding = padding,
            )
            PayUiState.OutcomeUnknown -> PayUnconfirmed(
                title = R.string.pay_unknown_title,
                message = R.string.pay_unknown_message,
                txHash = null,
                onDone = onHome,
                contentPadding = padding,
            )
            is PayUiState.Error -> PayError(
                text = s.text,
                onDone = onDone,
                onPayOffline = onPayOffline.takeIf { s.neverStarted },
                contentPadding = padding,
            )
        }
    }
}

@Composable
private fun PayEditing(
    state: PayUiState.Editing,
    onAmountChange: (String) -> Unit,
    onToggleContribution: () -> Unit,
    onRetryQuote: () -> Unit,
    onConfirm: () -> Unit,
    contentPadding: PaddingValues,
) {
    val activity = LocalContext.current as? FragmentActivity
    // El aviso biométrico se abre desde onClick, fuera de la composición: sus textos se leen aquí.
    val biometricTitle = stringResource(R.string.pay_editing_biometric_title)
    val biometricSubtitle = stringResource(R.string.pay_editing_biometric_subtitle)
    // Si no cabe (letra grande, pantalla pequeña), se desplaza; si cabe, el botón queda abajo.
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding),
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .heightIn(min = maxHeight)
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = stringResource(R.string.pay_editing_title),
                style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                color = RaizBlack,
            )

            MerchantCard(name = state.merchantName, address = state.merchantAddress, category = state.category)

            // Banner amarillo cuando el monto viene fijo desde el QR del comerciante; si no, se escribe.
            if (state.esOrdenDeCobro) {
                OrdenDeCobroBanner(amountStroops = state.price)
            } else {
                AmountField(value = state.amountInput, enabled = !state.submitting, onChange = onAmountChange)
            }

            ContributionToggle(
                on = state.contribute,
                enabled = !state.submitting,
                onToggle = onToggleContribution,
            )

            Breakdown(state = state, onRetryQuote = onRetryQuote)

            Spacer(modifier = Modifier.weight(1f))

            if (state.submitting) {
                Text(
                    text = stringResource(R.string.pay_editing_submitting),
                    style = MaterialTheme.typography.bodyMedium,
                    color = RaizBlack.copy(alpha = 0.7f),
                    // Un lector de pantalla lo dice en cuanto aparece.
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            Button(
                onClick = {
                    if (state.requireBiometric) {
                        biometricConfirm(
                            activity = activity,
                            title = biometricTitle,
                            subtitle = biometricSubtitle,
                            onSuccess = onConfirm,
                        )
                    } else {
                        onConfirm()
                    }
                },
                // Sin la simulación del estado actual del interruptor no se puede autorizar.
                enabled = state.canConfirm,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp)
                    .busyLabel(state.submitting, stringResource(R.string.pay_editing_confirm)),
                colors = ButtonDefaults.buttonColors(
                    containerColor = RaizGreen,
                    contentColor = RaizWhite,
                    disabledContainerColor = RaizGreen.copy(alpha = 0.5f),
                    disabledContentColor = RaizWhite.copy(alpha = 0.5f),
                ),
                shape = RoundedCornerShape(16.dp),
            ) {
                if (state.submitting) {
                    CircularProgressIndicator(
                        color = RaizWhite,
                        strokeWidth = 2.dp,
                        modifier = Modifier.height(24.dp),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Outlined.Fingerprint,
                        contentDescription = null,
                        modifier = Modifier.padding(end = 12.dp),
                    )
                    Text(
                        text = stringResource(R.string.pay_editing_confirm),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}

/** El monto que escribe quien paga, cuando el comercio no lo fijó en su QR. */
@Composable
private fun AmountField(value: String, enabled: Boolean, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        enabled = enabled,
        label = { Text(stringResource(R.string.pay_editing_amount_label)) },
        suffix = { Text(stringResource(R.string.common_usdc_suffix), color = RaizBlack.copy(alpha = 0.6f)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = RaizWhite,
            unfocusedContainerColor = RaizWhite,
            disabledContainerColor = RaizWhite,
            focusedBorderColor = RaizGreen,
            focusedLabelColor = RaizGreen,
            unfocusedBorderColor = RaizBlack.copy(alpha = 0.15f),
        ),
    )
}

@Composable
private fun MerchantCard(name: String, address: String, category: MerchantCategory) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(RaizWhite)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        // En v2 el nombre es opcional: sin él, la dirección abreviada.
        Text(
            text = name.ifBlank { shortAddress(address) },
            style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.SemiBold),
            color = RaizBlack,
        )
        Text(
            text = stringResource(category.textRes()),
            style = MaterialTheme.typography.bodyMedium,
            color = RaizBlack.copy(alpha = 0.6f),
        )
    }
}

/** El interruptor del aporte. Lo que aporta, en el desglose: lo devuelve el contrato. */
@Composable
private fun ContributionToggle(
    on: Boolean,
    enabled: Boolean,
    onToggle: () -> Unit,
) {
    val label = stringResource(R.string.pay_editing_contribution_toggle)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(if (on) RaizGreen.copy(alpha = 0.1f) else RaizWhite)
            .padding(20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = RaizBlack,
            )
            Text(
                text = stringResource(if (on) R.string.pay_editing_contribution_on else R.string.pay_editing_contribution_off),
                style = MaterialTheme.typography.bodyMedium,
                color = RaizBlack.copy(alpha = 0.6f),
            )
        }
        Switch(
            checked = on,
            onCheckedChange = { onToggle() },
            // El texto de al lado es otro nodo: sin esto, un lector de pantalla no dice qué se enciende.
            modifier = Modifier.semantics { contentDescription = label },
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = RaizWhite,
                checkedTrackColor = RaizGreen,
                uncheckedThumbColor = RaizWhite,
                uncheckedTrackColor = RaizGrayLight,
            ),
        )
    }
}

/**
 * Precio, aporte y total. El aporte y el total son los de la simulación del estado actual del
 * interruptor; mientras no la hay, un guion, y debajo lo que pasa con ella.
 */
@Composable
private fun Breakdown(state: PayUiState.Editing, onRetryQuote: () -> Unit) {
    val contribution = state.contribution
    val total = state.total
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(RaizWhite)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // "Al comercio" deja inequívoco que el comercio recibe el precio y el aporte es ADICIONAL.
        BreakdownRow(stringResource(R.string.pay_editing_to_merchant), if (state.price > 0L) usdcText(state.price) else NO_VALUE)
        BreakdownRow(
            label = stringResource(R.string.pay_editing_contribution_row),
            value = if (contribution != null) usdcText(contribution) else NO_VALUE,
            accent = RaizGreen,
        )
        BreakdownRow(
            label = stringResource(R.string.pay_editing_total),
            value = if (total != null) usdcText(total) else NO_VALUE,
            bold = true,
        )
        when (val quote = state.quote) {
            QuoteState.NoAmount -> Text(
                text = stringResource(R.string.pay_editing_no_amount),
                style = MaterialTheme.typography.bodySmall,
                color = RaizBlack.copy(alpha = 0.6f),
            )
            QuoteState.Quoting -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(
                    color = RaizGreen,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(14.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.pay_editing_quoting),
                    style = MaterialTheme.typography.bodySmall,
                    color = RaizBlack.copy(alpha = 0.6f),
                )
            }
            is QuoteState.Failed -> Column {
                Text(
                    text = quote.text.resolve(),
                    style = MaterialTheme.typography.bodySmall,
                    color = RaizBlack.copy(alpha = 0.7f),
                )
                Text(
                    text = stringResource(R.string.pay_editing_quote_required),
                    style = MaterialTheme.typography.bodySmall,
                    color = RaizBlack.copy(alpha = 0.6f),
                )
                TextButton(onClick = onRetryQuote, enabled = !state.submitting) {
                    Text(
                        text = stringResource(R.string.pay_editing_quote_retry),
                        style = MaterialTheme.typography.bodyMedium,
                        color = RaizGreen,
                    )
                }
            }
            is QuoteState.Ready -> Unit
        }
    }
}

@Composable
private fun BreakdownRow(
    label: String,
    value: String,
    bold: Boolean = false,
    accent: Color = RaizBlack,
) {
    Row(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
            ),
            color = if (bold) RaizBlack else RaizBlack.copy(alpha = 0.7f),
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
            ),
            color = accent,
        )
    }
}

/**
 * Banner amarillo que indica que el monto viene pre-definido en la orden de cobro
 * generada por el comerciante. Aparece entre la card del merchant y el interruptor del aporte.
 */
@Composable
private fun OrdenDeCobroBanner(amountStroops: Long) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(RaizYellow.copy(alpha = 0.15f))
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Outlined.ReceiptLong,
            contentDescription = null,
            tint = RaizBlack,
            modifier = Modifier.padding(end = 10.dp),
        )
        Column {
            Text(
                text = stringResource(R.string.pay_editing_request_title),
                style = MaterialTheme.typography.labelLarge,
                color = RaizBlack,
            )
            Text(
                text = usdcText(amountStroops),
                style = MaterialTheme.typography.bodyMedium,
                color = RaizBlack.copy(alpha = 0.7f),
            )
        }
    }
}

/**
 * Pago hecho, con la animación nativa RAÍZ y el recibo del evento `payment_v2`: precio, aporte, si
 * el interruptor estuvo encendido, comercio, territorio y el enlace a la transacción. Si el recibo
 * no cabe en la pantalla, se desplaza; si cabe, queda como antes, centrado sobre el botón.
 */
@Composable
private fun PayPaid(
    state: PayUiState.Paid,
    onDone: () -> Unit,
    contentPadding: PaddingValues,
) {
    val context = LocalContext.current
    val receipt = state.receipt
    val merchant = state.merchantName.ifBlank { shortAddress(receipt.merchant) }
    val territory = state.territoryName ?: shortId(receipt.territoryId)

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding),
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .heightIn(min = maxHeight)
                .padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(modifier = Modifier.weight(1f))

            // Animación principal: círculo + check + texto + cápsula del aporte, si lo hubo.
            RaizSuccessAnimation(
                titulo = stringResource(R.string.pay_success_title),
                subtitulo = stringResource(R.string.pay_success_subtitle, usdcText(state.total), merchant),
                contributionUsdc = if (receipt.contribution > 0L) usdcText(receipt.contribution) else null,
            )

            Spacer(modifier = Modifier.height(16.dp))
            ReceiptCard(receipt = receipt, merchant = merchant, territory = territory)

            Spacer(modifier = Modifier.height(8.dp))
            TransactionLink(txHash = receipt.txHash, onOpen = { StellarExpert.open(context, it) })

            Spacer(modifier = Modifier.weight(1f))

            Button(
                onClick = onDone,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = RaizGreen,
                    contentColor = RaizWhite,
                ),
                shape = RoundedCornerShape(12.dp),
            ) {
                Text(stringResource(R.string.pay_success_done), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun ReceiptCard(receipt: PaymentReceipt, merchant: String, territory: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(RaizWhite)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.pay_success_receipt_title),
            style = MaterialTheme.typography.labelLarge,
            color = RaizBlack,
        )
        BreakdownRow(stringResource(R.string.pay_success_price), usdcText(receipt.price))
        BreakdownRow(stringResource(R.string.pay_success_contribution), usdcText(receipt.contribution), accent = RaizGreen)
        BreakdownRow(
            label = stringResource(R.string.pay_success_switch),
            value = stringResource(if (receipt.contribute) R.string.pay_success_switch_on else R.string.pay_success_switch_off),
        )
        BreakdownRow(stringResource(R.string.pay_success_merchant), merchant)
        BreakdownRow(stringResource(R.string.pay_success_territory), territory)
    }
}

/** El enlace a la transacción en el explorador de testnet que ya usa la app. */
@Composable
private fun TransactionLink(txHash: String, onOpen: (String) -> Unit) {
    TextButton(onClick = { onOpen(StellarExpert.txUrl(txHash)) }) {
        Icon(
            imageVector = Icons.Outlined.OpenInNew,
            contentDescription = null,
            modifier = Modifier
                .padding(end = 6.dp)
                .size(16.dp),
            tint = RaizGreen,
        )
        Text(
            text = stringResource(R.string.pay_success_view_tx),
            style = MaterialTheme.typography.bodyMedium,
            color = RaizGreen,
        )
    }
}

/**
 * La transacción salió y no hay recibo: entró pero no se pudo leer, o la red aún no la confirma. O no
 * se sabe si salió, y entonces tampoco hay [txHash] que enlazar. La pantalla lo dice y no ofrece pagar.
 */
@Composable
private fun PayUnconfirmed(
    @StringRes title: Int,
    @StringRes message: Int,
    txHash: String?,
    onDone: () -> Unit,
    contentPadding: PaddingValues,
) {
    val context = LocalContext.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding)
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = stringResource(title),
            style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
            color = RaizBlack,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = stringResource(message),
            style = MaterialTheme.typography.bodyMedium,
            color = RaizBlack.copy(alpha = 0.7f),
        )
        Spacer(modifier = Modifier.height(16.dp))
        if (txHash != null) TransactionLink(txHash = txHash, onOpen = { StellarExpert.open(context, it) })
        Spacer(modifier = Modifier.height(24.dp))
        Button(
            onClick = onDone,
            colors = ButtonDefaults.buttonColors(
                containerColor = RaizGreen,
                contentColor = RaizWhite,
            ),
            shape = RoundedCornerShape(12.dp),
        ) {
            Text(stringResource(R.string.pay_success_done), style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun PayError(
    text: UiText,
    onDone: () -> Unit,
    onPayOffline: (() -> Unit)?,
    contentPadding: PaddingValues,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding)
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = stringResource(R.string.pay_error_title),
            style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
            color = RaizBlack,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = text.resolve(),
            style = MaterialTheme.typography.bodyMedium,
            color = RaizBlack.copy(alpha = 0.7f),
        )
        Spacer(modifier = Modifier.height(32.dp))
        if (onPayOffline != null) {
            MainButton(stringResource(R.string.pocket_ready_pay), onPayOffline, icon = Icons.Outlined.SignalCellularOff)
            Spacer(modifier = Modifier.height(8.dp))
        }
        Button(
            onClick = onDone,
            colors = ButtonDefaults.buttonColors(
                containerColor = RaizBlack,
                contentColor = RaizWhite,
            ),
            shape = RoundedCornerShape(12.dp),
        ) {
            Text(stringResource(R.string.pay_error_back), style = MaterialTheme.typography.labelLarge)
        }
    }
}

/** Una dirección de Stellar abreviada, como en las demás pantallas: `GABC1234…XYZ789`. */
private fun shortAddress(address: String): String =
    if (address.length <= 14) address else "${address.take(8)}…${address.takeLast(6)}"

/** Un identificador de territorio (64 hexadecimales) abreviado, cuando no se pudo leer su nombre. */
private fun shortId(id: String): String = if (id.length <= 8) id else "${id.take(8)}…"
