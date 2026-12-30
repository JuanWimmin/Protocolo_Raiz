package com.raiz.app.ui.pocket

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.PhonelinkOff
import androidx.compose.material.icons.outlined.SignalCellularOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.raiz.app.R
import com.raiz.app.data.model.abbreviated
import com.raiz.app.data.pocket.AttestationLevel
import com.raiz.app.data.pocket.SavedPocket
import com.raiz.app.data.pocket.SentEnvelope
import com.raiz.app.data.pocket.estimatedContribution
import com.raiz.app.ui.i18n.exactUsdcText
import com.raiz.app.ui.i18n.resolve
import com.raiz.app.ui.security.DeviceConfirm
import com.raiz.app.ui.security.rememberDeviceConfirm
import com.raiz.app.ui.theme.RaizBlack
import com.raiz.app.ui.theme.RaizGreen
import com.raiz.app.ui.theme.RaizWhite

/** «Pagar sin señal · Mis sobres»: separar dinero, el bolsillo que hay, lo que se ha pagado con él y lo que sobra. */
@Composable
fun PocketScreen(
    onPay: () -> Unit,
    onShow: (SentEnvelope) -> Unit,
    onRisks: () -> Unit,
    onHome: () -> Unit,
    viewModel: PocketViewModel = hiltViewModel(),
    confirm: DeviceConfirm = rememberDeviceConfirm(),
) {
    val state by viewModel.state.collectAsState()
    val activity = LocalContext.current as? FragmentActivity

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) { lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { viewModel.watch() } }

    val signed = state.signed
    LaunchedEffect(signed) {
        if (signed != null) {
            viewModel.shown()
            onShow(signed)
        }
    }

    // Con dinero en camino, Atrás no cierra la pantalla: entraría igual y nadie lo diría.
    BackHandler(enabled = state.work in setOf(PocketWork.OPENING, PocketWork.RESUMING, PocketWork.REFUNDING)) {}
    BackHandler(enabled = state.opensAnother && state.work == null, onBack = viewModel::backToPocket)

    // El aviso de la huella se abre desde un botón, fuera de la composición: sus textos se leen aquí.
    val openTitle = stringResource(R.string.pocket_open_confirm_blank)
    val signTitle = stringResource(R.string.pocket_pay_sign)
    val unlockSubtitle = stringResource(R.string.pocket_unlock_subtitle)
    val unlock: (String, () -> Unit) -> Unit = { title, action ->
        if (state.requireUnlock) confirm(title, unlockSubtitle, action) else action()
    }

    PocketContent(
        state = state,
        actions = PocketActions(
            onCap = viewModel::updateCap,
            onCount = viewModel::updateCount,
            onRetry = viewModel::retry,
            onOpen = { unlock(openTitle) { viewModel.open(activity) } },
            onResume = { unlock(openTitle) { viewModel.resume(activity) } },
            onReceipts = viewModel::askReceipts,
            onPay = onPay,
            onOpenAnother = viewModel::openAnother,
            onRefund = { viewModel.refund(it, activity) },
            onShow = onShow,
            onSign = { unlock(signTitle) { viewModel.sign(it) } },
            onDiscard = { viewModel.discard(it) },
            onRisks = onRisks,
            onHome = onHome,
        ),
    )
}

/** Lo que hacen los botones de la pantalla. */
internal class PocketActions(
    val onCap: (String) -> Unit = {},
    val onCount: (Int) -> Unit = {},
    val onRetry: () -> Unit = {},
    val onOpen: () -> Unit = {},
    val onResume: () -> Unit = {},
    val onReceipts: () -> Unit = {},
    val onPay: () -> Unit = {},
    val onOpenAnother: () -> Unit = {},
    val onRefund: (SavedPocket) -> Unit = {},
    val onShow: (SentEnvelope) -> Unit = {},
    val onSign: (SentEnvelope) -> Unit = {},
    val onDiscard: (SentEnvelope) -> Unit = {},
    val onRisks: () -> Unit = {},
    val onHome: () -> Unit = {},
)

/** La pantalla sin ViewModel: lo que muestra sale de [state]. */
@Composable
internal fun PocketContent(state: PocketUiState, actions: PocketActions) {
    val pocket = state.pocket
    when (val view = state.view) {
        PocketView.LOADING -> Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = RaizGreen)
        }
        PocketView.BLOCKED -> PocketPage(actions = { MainButton(stringResource(R.string.pocket_back_home), actions.onHome) }) {
            PageTitle(stringResource(R.string.pocket_open_title))
            state.blocked?.let { Notice(it.resolve()) }
        }
        PocketView.UNSUPPORTED -> UnsupportedPage(actions)
        PocketView.FORM -> OpenPocketPage(state, actions)
        PocketView.DOUBTFUL, PocketView.NO_RECEIPTS, PocketView.REJECTED, PocketView.READY, PocketView.SPENT -> if (pocket != null) {
            when (view) {
                PocketView.DOUBTFUL -> DoubtfulPage(state, pocket, actions)
                PocketView.NO_RECEIPTS -> NoReceiptsPage(state, pocket, actions)
                PocketView.REJECTED -> RejectedPage(state, pocket, actions)
                PocketView.READY -> ReadyPage(state, pocket, actions)
                else -> SpentPage(state, pocket, actions)
            }
        }
    }
}

@Composable
private fun UnsupportedPage(actions: PocketActions) = PocketPage(
    spacing = 16.dp,
    actions = { MainButton(stringResource(R.string.pocket_back_home), actions.onHome) },
) {
    val text = paragraph.copy(fontSize = 16.sp, lineHeight = 23.sp)
    Box(
        modifier = Modifier
            .padding(top = 56.dp)
            .size(64.dp)
            .clip(CircleShape)
            .background(Color(0xFFEDEDE8)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Outlined.PhonelinkOff, contentDescription = null, tint = RaizBlack, modifier = Modifier.size(30.dp))
    }
    Text(
        text = stringResource(R.string.pocket_unsupported_title),
        style = MaterialTheme.typography.headlineMedium.copy(fontSize = 26.sp, lineHeight = 34.sp),
        color = RaizBlack,
        modifier = Modifier.semantics { heading() },
    )
    Text(stringResource(R.string.pocket_unsupported_text), style = text, color = MidText)
    Text(stringResource(R.string.pocket_unsupported_no_money), style = text.copy(fontWeight = FontWeight.SemiBold), color = RaizBlack)
    Text(stringResource(R.string.pocket_unsupported_online), style = text, color = MidText)
}

/** Si no entró, repetirlo separa el dinero, y con los plazos de la primera vez: se ve cuánto y hasta cuándo. */
@Composable
private fun DoubtfulPage(state: PocketUiState, pocket: SavedPocket, actions: PocketActions) = PocketPage(
    actions = {
        Outcome(state)
        if (state.canResume) {
            MainButton(
                text = stringResource(R.string.pocket_doubtful_retry),
                onClick = actions.onResume,
                enabled = state.work == null,
                busy = state.work == PocketWork.RESUMING,
            )
            SideButton(stringResource(R.string.pocket_back_home), actions.onHome, enabled = state.work == null)
        } else {
            MainButton(stringResource(R.string.pocket_back_home), actions.onHome)
        }
    },
) {
    PageTitle(stringResource(R.string.pocket_doubtful_title))
    Text(
        text = stringResource(if (state.canResume) R.string.pocket_doubtful_text else R.string.pocket_doubtful_wait),
        style = paragraph,
        color = MidText,
    )
    PocketCard { DetailRow(stringResource(R.string.pocket_doubtful_amount), exactUsdcText(pocket.locked), strong = true) }
    TimesCard(pocket.times)
    // Pudo entrar.
    PocketId(pocket)
    MoreMoney(state, actions)
}

@Composable
private fun NoReceiptsPage(state: PocketUiState, pocket: SavedPocket, actions: PocketActions) = PocketPage(
    actions = {
        Outcome(state)
        if (state.work == PocketWork.RECEIPTS) Progress(stringResource(R.string.pocket_no_receipts_asking))
        if (state.now.canRefund(pocket)) {
            RefundButton(state, pocket, actions)
        } else {
            MainButton(
                text = stringResource(R.string.pocket_no_receipts_retry),
                onClick = actions.onReceipts,
                enabled = state.work == null,
                busy = state.work == PocketWork.RECEIPTS,
            )
        }
        SideButton(stringResource(R.string.pocket_back_home), actions.onHome)
    },
) {
    PageTitle(stringResource(R.string.pocket_no_receipts_title))
    Text(stringResource(R.string.pocket_no_receipts_text), style = paragraph, color = MidText)
    TimesCard(pocket.times)
    PocketId(pocket)
    MoreMoney(state, actions)
}

@Composable
private fun RejectedPage(state: PocketUiState, pocket: SavedPocket, actions: PocketActions) = PocketPage(
    actions = {
        Outcome(state)
        RefundButton(state, pocket, actions)
        SideButton(stringResource(R.string.pocket_back_home), actions.onHome)
    },
) {
    PageTitle(stringResource(R.string.pocket_rejected_title))
    Text(stringResource(R.string.pocket_rejected_text), style = paragraph, color = MidText)
    PocketCard(background = SoftYellow, spacing = 4.dp) {
        Text(stringResource(R.string.pocket_rejected_money), style = paragraph.copy(fontWeight = FontWeight.SemiBold), color = RaizBlack)
        Text(
            text = exactUsdcText(state.leftover(pocket)),
            style = MaterialTheme.typography.headlineMedium.copy(fontSize = 30.sp, lineHeight = 38.sp, fontWeight = FontWeight.Bold),
            color = RaizBlack,
        )
        Text(
            text = if (state.now.canRefund(pocket)) {
                stringResource(R.string.pocket_refund_now)
            } else {
                stringResource(R.string.pocket_rejected_when, dateText(pocket.times.refundFrom), theHourText(pocket.times.refundFrom))
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MidText,
        )
    }
    Text(stringResource(R.string.pocket_rejected_meanwhile), style = paragraph, color = MidText)
    PocketId(pocket)
    MoreMoney(state, actions)
}

@Composable
private fun ReadyPage(state: PocketUiState, pocket: SavedPocket, actions: PocketActions) = PocketPage(
    actions = {
        Outcome(state)
        MainButton(
            text = stringResource(R.string.pocket_ready_pay),
            onClick = actions.onPay,
            enabled = state.work == null,
            icon = Icons.Outlined.SignalCellularOff,
        )
    },
) {
    if (state.now.mayBeLate(pocket)) {
        PageTitle(stringResource(R.string.pocket_open_title))
        PocketCard(background = SoftYellow) {
            Text(stringResource(R.string.pocket_pay_no_clock), style = MaterialTheme.typography.bodyMedium, color = MidText)
        }
    } else {
        PageTitle(stringResource(R.string.pocket_ready_title))
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(RaizBlack)
            .padding(horizontal = 22.dp, vertical = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(R.string.pocket_ready_next), style = MaterialTheme.typography.bodyMedium, color = RaizWhite)
            Text(
                text = stringResource(R.string.pocket_ready_up_to, exactUsdcText(pocket.terms.cap)),
                style = MaterialTheme.typography.headlineMedium.copy(fontSize = 32.sp, lineHeight = 40.sp, fontWeight = FontWeight.Bold),
                color = RaizWhite,
            )
            if (state.left > 1) {
                Text(
                    text = pluralStringResource(R.plurals.pocket_ready_left, state.left, state.left),
                    style = MaterialTheme.typography.bodyMedium,
                    color = RaizWhite,
                )
            }
        }
        pocket.level?.let { Tag(stringResource(it.label), background = RaizWhite, color = RaizBlack) }
    }
    pocket.level?.let { level ->
        PocketCard(spacing = 4.dp) {
            Text(
                text = stringResource(if (level == AttestationLevel.A) R.string.pocket_level_a_title else R.string.pocket_level_b_title),
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = RaizBlack,
            )
            Text(
                text = stringResource(if (level == AttestationLevel.A) R.string.pocket_level_a_text else R.string.pocket_level_b_text),
                style = MaterialTheme.typography.bodyMedium,
                color = MidText,
            )
        }
    }
    RisksLink(actions.onRisks, enabled = state.work == null)
    TimesCard(pocket.times)
    PocketId(pocket)
    MoreMoney(state, actions, whenNone = stringResource(R.string.pocket_sent_none))
}

internal val AttestationLevel.label: Int
    get() = if (this == AttestationLevel.A) R.string.pocket_level_a else R.string.pocket_level_b

/** Con este bolsillo ya no se paga: se gastó o se acabó su plazo. */
@Composable
private fun SpentPage(state: PocketUiState, pocket: SavedPocket, actions: PocketActions) {
    val leftover = state.leftover(pocket)
    val waiting = state.money?.sentWith(pocket).orEmpty().any { state.stateOf(it) == SentState.WAITING }
    PocketPage(
        spacing = 10.dp,
        actions = {
            Outcome(state)
            if (leftover > 0) RefundButton(state, pocket, actions)
            if (state.canOpenAnother) {
                val text = stringResource(R.string.pocket_open_again)
                if (leftover > 0) {
                    SideButton(text, actions.onOpenAnother, enabled = state.work == null, outlined = true)
                } else {
                    MainButton(text, actions.onOpenAnother, enabled = state.work == null)
                }
            }
        },
    ) {
        PageTitle(stringResource(R.string.pocket_sent_title))
        if (state.late) Text(stringResource(R.string.pocket_pay_late_text), style = paragraph, color = MidText)
        SentList(state, actions)
        when {
            // Hasta cuándo lo puede cobrar el comercio, y cuándo vuelve lo demás.
            waiting -> TimesCard(pocket.times)
            leftover > 0 -> Text(refundText(state, pocket), style = note, color = SoftText)
        }
        if (pocket.locked > 0) PocketId(pocket)
        OtherPockets(state, actions)
    }
}

/** Cómo acabó lo último, y lo que se está esperando. Va junto a los botones, que es donde se está mirando. */
@Composable
internal fun ColumnScope.Outcome(state: PocketUiState) {
    if (state.work == PocketWork.REFUNDING) Progress(stringResource(R.string.pocket_refund_sending))
    state.problem?.let { Notice(it.resolve()) }
    state.done?.let { Notice(it.resolve(), good = true) }
}

@Composable
private fun refundText(state: PocketUiState, pocket: SavedPocket): String =
    if (state.now.canRefund(pocket)) {
        stringResource(R.string.pocket_refund_now)
    } else {
        stringResource(R.string.pocket_refund_when, theHourText(pocket.times.refundFrom), dateText(pocket.times.refundFrom))
    }

/** Recuperar lo que sobra. Hasta que se pueda, sale con su candado: quien separó dinero tiene que ver por dónde vuelve. */
@Composable
private fun RefundButton(state: PocketUiState, pocket: SavedPocket, actions: PocketActions) = MainButton(
    text = stringResource(R.string.pocket_refund_button, exactUsdcText(state.leftover(pocket))),
    onClick = { actions.onRefund(pocket) },
    enabled = state.work == null,
    busy = state.work == PocketWork.REFUNDING,
    locked = !state.now.canRefund(pocket),
)

/** Los tres plazos, con horas del teléfono. */
@Composable
internal fun TimesCard(times: PocketTimes) = PocketCard {
    Text(stringResource(R.string.pocket_open_times), style = note, color = SoftText)
    DetailRow(stringResource(R.string.pocket_times_pay), dateTimeText(times.payUntil))
    DetailRow(stringResource(R.string.pocket_times_redeem), dateTimeText(times.redeemUntil))
    DetailRow(stringResource(R.string.pocket_times_refund), dateTimeText(times.refundFrom))
}

/** Con el identificador, cualquiera puede pedir que lo que sobre vuelva a su dueño, aunque ya no esté la app. */
@Composable
private fun PocketId(pocket: SavedPocket) {
    val clipboard = LocalClipboardManager.current
    val id = pocket.terms.pocketId
    var copied by remember(id) { mutableStateOf(false) }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.pocket_ready_id, id.abbreviated()),
            style = note,
            color = SoftText,
            modifier = Modifier.weight(1f),
        )
        TextButton(
            onClick = {
                clipboard.setText(AnnotatedString(id))
                copied = true
            },
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Icon(Icons.Outlined.ContentCopy, contentDescription = null, tint = RaizGreen, modifier = Modifier.size(18.dp))
            Text(
                text = stringResource(if (copied) R.string.pocket_ready_copied else R.string.pocket_ready_copy),
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = RaizGreen,
                modifier = Modifier.padding(start = 6.dp),
            )
        }
    }
}

/** Los pagos hechos y los bolsillos anteriores en los que queda dinero. Sin ningún pago, [whenNone]. */
@Composable
internal fun MoreMoney(state: PocketUiState, actions: PocketActions, whenNone: String? = null) {
    if (state.money?.sent.orEmpty().isNotEmpty() || whenNone != null) {
        Text(
            text = stringResource(R.string.pocket_sent_title),
            style = MaterialTheme.typography.labelLarge,
            color = RaizBlack,
            modifier = Modifier.semantics { heading() },
        )
        SentList(state, actions)
        if (state.money?.sent.orEmpty().isEmpty() && whenNone != null) {
            Text(whenNone, style = MaterialTheme.typography.bodyMedium, color = SoftText)
        }
    }
    OtherPockets(state, actions)
}

@Composable
private fun SentList(state: PocketUiState, actions: PocketActions) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        state.money?.sent.orEmpty().forEach { SentCard(it, state, actions) }
    }
}

/** Los anteriores en los que queda dinero. También el que está prometido: si no se cobra, vuelve a ser de quien pagó. */
@Composable
private fun OtherPockets(state: PocketUiState, actions: PocketActions) {
    state.money?.others.orEmpty().filter { it.locked > 0 }.forEach { other ->
        val leftover = state.leftover(other) > 0
        PocketCard(spacing = 8.dp) {
            Text(
                text = stringResource(R.string.pocket_other_title, dateText(other.createdAtMillis)),
                style = MaterialTheme.typography.labelLarge,
                color = RaizBlack,
            )
            Text(
                text = if (leftover) refundText(state, other) else stringResource(R.string.pocket_other_promised),
                style = note,
                color = MidText,
            )
            if (leftover) RefundButton(state, other, actions)
            PocketId(other)
        }
    }
}

@Composable
private fun SentCard(payment: SentEnvelope, state: PocketUiState, actions: PocketActions) {
    val how = state.stateOf(payment)
    val opens = if (how == SentState.UNFINISHED) Modifier else Modifier.clickable(role = Role.Button) { actions.onShow(payment) }
    PocketCard(modifier = opens, spacing = 6.dp, padding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(modifier = Modifier.weight(1f)) {
                Text(exactUsdcText(payment.envelope.amount), style = MaterialTheme.typography.labelLarge, color = RaizBlack)
                Text(
                    text = stringResource(
                        R.string.pocket_sent_line,
                        payment.merchantText,
                        shortSinceText(payment.createdAtMillis, state.now.millis),
                    ),
                    style = note,
                    color = SoftText,
                )
            }
            StateTag(how)
        }
        Text(stringResource(how.text), style = note, color = MidText)
        if (how == SentState.UNFINISHED) {
            // Es lo que se firmaría: que se vea entero.
            if (payment.envelope.contribute) {
                Text(
                    text = stringResource(R.string.pocket_qr_contribution, exactUsdcText(payment.envelope.estimatedContribution)),
                    style = note,
                    color = MidText,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (state.canSign(payment)) {
                    CardButton(stringResource(R.string.pocket_sent_sign), { actions.onSign(payment) }, enabled = state.work == null, filled = true)
                }
                CardButton(stringResource(R.string.pocket_sent_discard), { actions.onDiscard(payment) }, enabled = state.work == null)
            }
        }
    }
}
