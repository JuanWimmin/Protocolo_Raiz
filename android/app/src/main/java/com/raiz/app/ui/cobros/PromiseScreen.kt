package com.raiz.app.ui.cobros

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.raiz.app.R
import com.raiz.app.data.model.UserRole
import com.raiz.app.data.pocket.ReceivedEnvelope
import com.raiz.app.data.pocket.Settlement
import com.raiz.app.ui.components.EnvelopeQr
import com.raiz.app.ui.components.HoldStill
import com.raiz.app.ui.i18n.exactUsdcText
import com.raiz.app.ui.i18n.resolve
import com.raiz.app.ui.pocket.DarkPurple
import com.raiz.app.ui.pocket.DarkRed
import com.raiz.app.ui.pocket.DetailRow
import com.raiz.app.ui.pocket.MainButton
import com.raiz.app.ui.pocket.MidText
import com.raiz.app.ui.pocket.Notice
import com.raiz.app.ui.pocket.PageTitle
import com.raiz.app.ui.pocket.PocketCard
import com.raiz.app.ui.pocket.PocketPage
import com.raiz.app.ui.pocket.SideButton
import com.raiz.app.ui.pocket.SoftGreen
import com.raiz.app.ui.pocket.SoftPurple
import com.raiz.app.ui.pocket.SoftRed
import com.raiz.app.ui.pocket.SoftText
import com.raiz.app.ui.pocket.SoftYellow
import com.raiz.app.ui.pocket.Tag
import com.raiz.app.ui.pocket.label
import com.raiz.app.ui.pocket.note
import com.raiz.app.ui.pocket.paragraph
import com.raiz.app.ui.theme.RaizBlack
import com.raiz.app.ui.theme.RaizGreen
import com.raiz.app.ui.theme.RaizWhite
import com.raiz.app.ui.theme.RaizYellow
import com.raiz.app.ui.util.StellarExpert

/** Un pago aceptado sin señal, hasta que se cobra. */
@Composable
fun PromiseScreen(onDone: () -> Unit, role: UserRole = UserRole.MERCHANT, viewModel: PromiseViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsState()
    val context = LocalContext.current

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) { lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { viewModel.watch() } }

    HoldStill(showing = state.view == PromiseView.WAITING)
    PromiseContent(
        state = state,
        actions = PromiseActions(viewModel::collect, onDone) { StellarExpert.open(context, StellarExpert.txUrl(it)) },
        backText = stringResource(if (role == UserRole.MERCHANT) R.string.collect_back else R.string.pocket_back_home),
    )
}

/** Lo que hacen los botones de la pantalla. */
internal class PromiseActions(
    val onCollect: () -> Unit = {},
    val onDone: () -> Unit = {},
    val onTransaction: (txHash: String) -> Unit = {},
)

/** La pantalla sin ViewModel: lo que muestra sale de [state]. */
@Composable
internal fun PromiseContent(state: PromiseUiState, actions: PromiseActions, backText: String = stringResource(R.string.collect_back)) {
    val promise = state.promise
    val collected = promise?.settlement as? Settlement.Collected
    when (state.view) {
        PromiseView.LOADING -> Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = RaizGreen)
        }
        PromiseView.MISSING -> PocketPage(actions = { MainButton(backText, actions.onDone) }) {
            PageTitle(stringResource(R.string.collect_read_title))
            Notice(state.blocked?.resolve() ?: stringResource(R.string.pocket_detail_missing))
        }
        PromiseView.WAITING -> if (promise != null) WaitingPage(promise, state, actions, backText)
        PromiseView.COLLECTED -> if (promise != null && collected != null) CollectedPage(promise, collected, state, actions, backText)
        PromiseView.CLOSED -> if (promise != null) ClosedPage(promise, state, actions, backText)
    }
}

/** Cómo va. Solo «Cobrado» va en verde: lo demás no es dinero confirmado. */
@Composable
internal fun PromiseTag(state: PromiseState, modifier: Modifier = Modifier) {
    val text = stringResource(state.label)
    when (state) {
        PromiseState.WAITING -> Tag(text, background = RaizYellow, color = RaizBlack, modifier = modifier)
        PromiseState.SENDING -> Tag(text, background = RaizWhite, color = RaizBlack, modifier = modifier, border = RaizBlack)
        PromiseState.UNANSWERED -> Tag(text, background = SoftPurple, color = DarkPurple, modifier = modifier)
        PromiseState.COLLECTED -> Tag(text, background = RaizGreen, color = RaizWhite, modifier = modifier)
        PromiseState.PAID -> Tag(text, background = SoftGreen, color = RaizGreen, modifier = modifier)
        PromiseState.FAILED -> Tag(text, background = SoftRed, color = DarkRed, modifier = modifier)
    }
}

/** Cambia con la pantalla a la vista: un lector de pantalla lo dice. */
private fun Modifier.announced(): Modifier = semantics { liveRegion = LiveRegionMode.Polite }

@Composable
private fun WaitingPage(promise: ReceivedEnvelope, state: PromiseUiState, actions: PromiseActions, backText: String) {
    val how = promise.state(state.nowMillis)
    val stuck = promise.isStuck(state.nowMillis)
    // Lo que no es solo esperar la señal lleva su explicación. Y entonces no se dice que se cobra solo.
    val explained = how != PromiseState.WAITING || promise.problem != null || promise.isLate(state.nowMillis)
    PocketPage(
        actions = {
            state.problem?.let { Notice(it.resolve()) }
            SideButton(
                text = stringResource(R.string.collect_now),
                onClick = actions.onCollect,
                enabled = !state.working && how != PromiseState.SENDING,
                outlined = true,
                icon = Icons.Outlined.Refresh,
            )
            SideButton(backText, actions.onDone)
        },
    ) {
        PageTitle(exactUsdcText(promise.container.envelope.amount)) { PromiseTag(how, Modifier.announced()) }
        Text(
            text = stringResource(if (explained) R.string.collect_promise_title else R.string.collect_promise_intro),
            style = paragraph,
            color = MidText,
        )
        if (explained) {
            PocketCard(background = SoftYellow) {
                Text(
                    text = promise.stateText(state.nowMillis),
                    style = MaterialTheme.typography.bodyMedium,
                    color = RaizBlack,
                    modifier = Modifier.announced(),
                )
            }
        }
        PocketCard {
            DetailRow(stringResource(R.string.collect_row_received), whenText(promise.acceptedAtMillis, state.nowMillis))
            promise.collectByMillis?.let {
                DetailRow(
                    label = stringResource(R.string.collect_row_until),
                    value = stringResource(R.string.collect_row_about, deadlineText(it, state.nowMillis)),
                )
            }
            promise.level?.let { DetailRow(stringResource(R.string.collect_row_phone), stringResource(it.label)) }
        }
        if (stuck) ShareCard(stuck = true)
        EnvelopeQr(promise.container.encode(), description = stringResource(R.string.collect_qr_description))
        if (!stuck && !promise.failsAnywhere) ShareCard(stuck = false)
    }
}

/** Que lo cobre otro teléfono. Si este no lo está consiguiendo, va antes del QR. */
@Composable
private fun ShareCard(stuck: Boolean) = PocketCard(background = SoftGreen, spacing = 4.dp) {
    Text(
        text = stringResource(if (stuck) R.string.collect_share_stuck else R.string.collect_share_title),
        style = paragraph.copy(fontWeight = FontWeight.SemiBold),
        color = RaizBlack,
    )
    Text(stringResource(R.string.collect_share_text), style = MaterialTheme.typography.bodyMedium, color = MidText)
}

@Composable
private fun CollectedPage(
    promise: ReceivedEnvelope,
    collected: Settlement.Collected,
    state: PromiseUiState,
    actions: PromiseActions,
    backText: String,
) = PocketPage(actions = { MainButton(backText, actions.onDone) }) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 24.dp)
            // Aparece con la pantalla a la vista: un lector de pantalla lo dice.
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Badge(size = 72, icon = 40)
        Text(
            text = stringResource(PromiseState.COLLECTED.label),
            style = MaterialTheme.typography.headlineMedium.copy(fontSize = 26.sp, lineHeight = 34.sp),
            color = RaizBlack,
            modifier = Modifier.semantics { heading() },
        )
        BigAmount(exactUsdcText(promise.container.envelope.amount))
        Text(stringResource(R.string.collect_collected_text), style = paragraph.copy(textAlign = TextAlign.Center), color = MidText)
    }
    PocketCard(spacing = 14.dp) {
        Step(stringResource(R.string.collect_step_received), whenText(promise.acceptedAtMillis, state.nowMillis))
        promise.sending?.let { Step(stringResource(R.string.collect_step_sent), whenText(it.atMillis, state.nowMillis)) }
        Step(stringResource(R.string.collect_step_confirmed, collected.ledger))
    }
    SideButton(
        text = stringResource(R.string.pocket_detail_view_tx),
        onClick = { actions.onTransaction(collected.txHash) },
        outlined = true,
        icon = Icons.AutoMirrored.Outlined.OpenInNew,
    )
    Text(
        text = stringResource(R.string.collect_collected_note),
        style = note.copy(textAlign = TextAlign.Center),
        color = SoftText,
        modifier = Modifier.fillMaxWidth(),
    )
}

/** Un visto en un círculo verde. */
@Composable
private fun Badge(size: Int, icon: Int) {
    Box(
        modifier = Modifier
            .size(size.dp)
            .clip(CircleShape)
            .background(RaizGreen),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Outlined.Check, contentDescription = null, tint = RaizWhite, modifier = Modifier.size(icon.dp))
    }
}

@Composable
private fun Step(text: String, time: String? = null) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Badge(size = 26, icon = 16)
        Text(text, style = paragraph, color = RaizBlack, modifier = Modifier.weight(1f))
        if (time != null) Text(time, style = note, color = SoftText)
    }
}

@Composable
private fun ClosedPage(promise: ReceivedEnvelope, state: PromiseUiState, actions: PromiseActions, backText: String) = PocketPage(
    actions = { MainButton(backText, actions.onDone) },
) {
    PageTitle(exactUsdcText(promise.container.envelope.amount)) { PromiseTag(promise.state(state.nowMillis)) }
    Text(promise.stateText(state.nowMillis), style = paragraph, color = MidText, modifier = Modifier.announced())
    PocketCard { DetailRow(stringResource(R.string.collect_row_received), whenText(promise.acceptedAtMillis, state.nowMillis)) }
}
