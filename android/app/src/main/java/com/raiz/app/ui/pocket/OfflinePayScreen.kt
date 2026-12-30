package com.raiz.app.ui.pocket

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.raiz.app.R
import com.raiz.app.data.pocket.SentEnvelope
import com.raiz.app.ui.i18n.NO_VALUE
import com.raiz.app.ui.i18n.exactUsdcText
import com.raiz.app.ui.i18n.resolve
import com.raiz.app.ui.qr.rememberQrScanner
import com.raiz.app.ui.security.DeviceConfirm
import com.raiz.app.ui.security.rememberDeviceConfirm
import com.raiz.app.ui.theme.RaizBlack
import com.raiz.app.ui.theme.RaizGrayLight
import com.raiz.app.ui.theme.RaizGreen
import com.raiz.app.ui.theme.RaizWhite

/** Pagar sin señal. Acaba en el QR del sobre firmado, y también abre el de uno que el comercio no ha cobrado ([onShow]). */
@Composable
fun OfflinePayScreen(
    onShow: (SentEnvelope) -> Unit,
    onPocket: () -> Unit,
    viewModel: OfflinePayViewModel = hiltViewModel(),
    confirm: DeviceConfirm = rememberDeviceConfirm(),
) {
    val state by viewModel.state.collectAsState()

    // Al volver a la app puede haberse acabado el plazo, o haber llegado señal.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) { lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { viewModel.look() } }

    val signed = state.signed
    LaunchedEffect(signed) { if (signed != null) onShow(signed) }

    BackHandler(enabled = state.signing) {}

    val scan = rememberQrScanner(stringResource(R.string.wallet_scan_prompt), viewModel::scanned)
    val signTitle = stringResource(R.string.pocket_pay_sign)
    val unlockSubtitle = stringResource(R.string.pocket_unlock_subtitle)

    OfflinePayContent(
        state = state,
        actions = OfflinePayActions(
            onScan = scan,
            onChoose = viewModel::choose,
            onAcceptUnknown = viewModel::acceptUnknown,
            onAmount = viewModel::updateAmount,
            onContribution = viewModel::toggleContribution,
            onSign = { shown ->
                if (state.requireUnlock) {
                    confirm(signTitle, unlockSubtitle) { viewModel.sign(shown) }
                } else {
                    viewModel.sign(shown)
                }
            },
            onDiscard = viewModel::discard,
            onShow = onShow,
            onPocket = onPocket,
        ),
    )
}

/** Lo que hacen los botones de la pantalla. */
internal class OfflinePayActions(
    val onScan: () -> Unit = {},
    val onChoose: (Payee?) -> Unit = {},
    val onAcceptUnknown: (Boolean) -> Unit = {},
    val onAmount: (String) -> Unit = {},
    val onContribution: () -> Unit = {},
    val onSign: (OfflinePayment) -> Unit = {},
    val onDiscard: () -> Unit = {},
    val onShow: (SentEnvelope) -> Unit = {},
    val onPocket: () -> Unit = {},
)

/** La pantalla sin ViewModel: lo que muestra sale de [state]. */
@Composable
internal fun OfflinePayContent(state: OfflinePayState, actions: OfflinePayActions) {
    when (state.view) {
        OfflinePayView.LOADING -> Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = RaizGreen)
        }
        OfflinePayView.BLOCKED, OfflinePayView.NO_MONEY -> NoMoneyPage(state, actions)
        OfflinePayView.PICK -> MerchantPicker(state, actions)
        OfflinePayView.PAY -> state.payee?.let { PayPage(it, state, actions) }
    }
}

@Composable
private fun NoMoneyPage(state: OfflinePayState, actions: OfflinePayActions) = PocketPage(
    actions = {
        // Lo que pasó con el último pago, si su llave era la última.
        state.problem?.let { Notice(it.resolve()) }
        MainButton(stringResource(R.string.pocket_pay_none_open), actions.onPocket)
    },
) {
    PageTitle(stringResource(R.string.pocket_pay_none_title)) { OfflineTag() }
    if (state.blocked != null) {
        Notice(state.blocked.resolve())
    } else {
        if (state.left > 0) Text(stringResource(R.string.pocket_pay_late_text), style = paragraph, color = MidText)
        Text(stringResource(R.string.pocket_pay_none_text), style = paragraph, color = MidText)
    }
}

@Composable
private fun PayPage(payee: Payee, state: OfflinePayState, actions: OfflinePayActions) = PocketPage(
    actions = {
        state.problem?.let { Notice(it.resolve()) }
        val payment = state.payment
        MainButton(
            text = stringResource(R.string.pocket_pay_sign),
            onClick = { payment?.let(actions.onSign) },
            enabled = payment != null,
            busy = state.signing,
            icon = Icons.Outlined.QrCode2,
        )
        if (state.prepared != null && state.signed == null && !state.signing) {
            SideButton(stringResource(R.string.pocket_pay_discard), actions.onDiscard)
        }
    },
) {
    PageTitle(stringResource(R.string.pocket_pay_title)) { OfflineTag() }
    PayeeCard(payee, state, actions)
    if (state.already.isNotEmpty()) AlreadySigned(state.already, state, actions)
    AmountField(stringResource(R.string.pocket_pay_amount), state.amountInput, actions.onAmount, enabled = state.editable)
    if (state.overCap) {
        state.pocket?.let { Notice(stringResource(R.string.pocket_pay_over_cap, exactUsdcText(it.terms.cap))) }
    }
    ContributionSwitch(state, actions)
    PocketCard {
        DetailRow(stringResource(R.string.pocket_pay_to_merchant), if (state.amount > 0) exactUsdcText(state.amount) else NO_VALUE)
        DetailRow(
            label = stringResource(R.string.pocket_pay_contribution),
            value = state.contribution?.let { exactUsdcText(it) } ?: NO_VALUE,
            valueColor = RaizGreen,
        )
        DetailRow(stringResource(R.string.pocket_pay_total), state.total?.let { exactUsdcText(it) } ?: NO_VALUE, strong = true)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(Line),
        )
        Text(stringResource(R.string.pocket_pay_computed), style = note, color = SoftText)
    }
    // Con el pago ya apartado, su llave no cuenta entre las que quedan.
    if (state.prepared == null && state.left > 0) {
        Text(
            text = pluralStringResource(R.plurals.pocket_pay_later, state.left, state.left),
            style = MaterialTheme.typography.bodyMedium,
            color = MidText,
        )
    }
    if (state.now.unknown) Text(stringResource(R.string.pocket_pay_no_clock), style = MaterialTheme.typography.bodyMedium, color = MidText)
}

/**
 * Un pago firmado no se puede anular: si el comercio dice que no le salió y se le firma otro, puede cobrar los dos. Se avisa y no se
 * impide, porque también puede ser otra compra.
 */
@Composable
private fun AlreadySigned(payments: List<SentEnvelope>, state: OfflinePayState, actions: OfflinePayActions) =
    PocketCard(background = SoftYellow, spacing = 4.dp) {
        Text(
            text = pluralStringResource(R.plurals.pocket_pay_again_title, payments.size, payments.size),
            style = paragraph.copy(fontWeight = FontWeight.SemiBold),
            color = RaizBlack,
        )
        Text(
            text = pluralStringResource(R.plurals.pocket_pay_again_text, payments.size, exactUsdcText(payments.sumOf { it.envelope.amount })),
            style = MaterialTheme.typography.bodyMedium,
            color = MidText,
        )
        val one = payments.singleOrNull()
        TextButton(
            onClick = { if (one != null) actions.onShow(one) else actions.onPocket() },
            enabled = !state.signing,
            modifier = Modifier.heightIn(min = 48.dp),
            contentPadding = PaddingValues(0.dp),
        ) {
            Text(
                text = stringResource(if (one != null) R.string.pocket_pay_again_show else R.string.pocket_pay_none_open),
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = if (state.signing) SoftText else RaizGreen,
            )
        }
    }

@Composable
internal fun OfflineTag() = Tag(stringResource(R.string.pocket_pay_tag), background = RaizBlack, color = RaizWhite)

/** El aporte: encendido, y se apaga con un toque. Un lector de pantalla dice la fila entera, con lo que hace. */
@Composable
private fun ContributionSwitch(state: OfflinePayState, actions: OfflinePayActions) {
    val enabled = state.editable && state.canContribute
    PocketCard(
        modifier = Modifier.toggleable(
            value = state.contribute,
            enabled = enabled,
            role = Role.Switch,
            onValueChange = { actions.onContribution() },
        ),
        background = if (state.contribute) SoftGreen else RaizWhite,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.pocket_pay_contribute),
                    style = paragraph.copy(fontWeight = FontWeight.SemiBold),
                    color = RaizBlack,
                )
                Text(
                    text = when {
                        !state.canContribute -> stringResource(R.string.error_contribution_changed)
                        state.contribute -> stringResource(R.string.pocket_pay_contribute_on)
                        else -> stringResource(R.string.pocket_pay_contribute_off)
                    },
                    style = note,
                    color = Color(0xFF4F5B56),
                )
            }
            Switch(
                checked = state.contribute,
                onCheckedChange = null,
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
}
