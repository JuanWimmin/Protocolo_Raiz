package com.raiz.app.ui.pocket

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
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
import com.raiz.app.data.pocket.PocketStage
import com.raiz.app.data.pocket.SentEnvelope
import com.raiz.app.data.pocket.Settlement
import com.raiz.app.data.pocket.estimatedContribution
import com.raiz.app.ui.components.EnvelopeQr
import com.raiz.app.ui.components.HoldStill
import com.raiz.app.ui.i18n.exactUsdcText
import com.raiz.app.ui.i18n.resolve
import com.raiz.app.ui.theme.RaizBlack
import com.raiz.app.ui.theme.RaizGreen
import com.raiz.app.ui.util.StellarExpert

/** El QR de un pago firmado sin señal. Cuando el comercio lo cobra, lo que se movió de verdad. */
@Composable
fun EnvelopeQrScreen(onDone: () -> Unit, viewModel: EnvelopeViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsState()
    val context = LocalContext.current

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) { lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { viewModel.watch() } }

    HoldStill(showing = state.view == EnvelopeView.QR)
    EnvelopeContent(state, onDone) { StellarExpert.open(context, StellarExpert.txUrl(it)) }
}

/** La pantalla sin ViewModel: lo que muestra sale de [state]. */
@Composable
internal fun EnvelopeContent(state: EnvelopeUiState, onDone: () -> Unit, onTransaction: (txHash: String) -> Unit) {
    val payment = state.payment
    val collected = payment?.settlement as? Settlement.Collected
    when (state.view) {
        EnvelopeView.LOADING -> Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = RaizGreen)
        }
        EnvelopeView.MISSING -> PocketPage(actions = { MainButton(stringResource(R.string.pocket_pay_none_open), onDone) }) {
            PageTitle(stringResource(R.string.pocket_detail_other_title))
            Notice(state.blocked?.resolve() ?: stringResource(R.string.pocket_detail_missing))
        }
        EnvelopeView.QR -> if (payment != null && state.content != null) QrPage(payment, state.content, state, onDone)
        EnvelopeView.COLLECTED -> if (payment != null && collected != null) CollectedPage(payment, collected, state, onDone, onTransaction)
        EnvelopeView.CLOSED -> if (payment != null) ClosedPage(payment, state, onDone)
    }
}

@Composable
private fun QrPage(payment: SentEnvelope, content: String, state: EnvelopeUiState, onDone: () -> Unit) = PocketPage(
    actions = {
        Text(
            text = stringResource(R.string.pocket_qr_saved),
            style = note.copy(textAlign = TextAlign.Center),
            color = SoftText,
            modifier = Modifier.fillMaxWidth(),
        )
        MainButton(stringResource(R.string.pocket_qr_done), onDone)
    },
) {
    PageTitle(stringResource(R.string.pocket_qr_title))
    state.pocket?.let { pocket ->
        when {
            !state.late && !state.now.mayBeLate(pocket) -> Unit
            // Esa hora se cuenta con la red más rápida: puede pasar antes que el plazo.
            state.now.millis >= pocket.times.redeemUntil -> Notice(stringResource(R.string.pocket_qr_maybe_over))
            state.late -> Notice(stringResource(R.string.pocket_qr_late, dateTimeText(pocket.times.redeemUntil)))
            else -> Notice(stringResource(R.string.pocket_qr_no_clock))
        }
    }
    EnvelopeQr(content, description = stringResource(R.string.pocket_qr_description))
    val centered = Modifier.fillMaxWidth()
    Column(
        modifier = Modifier.semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = exactUsdcText(payment.envelope.amount),
            style = MaterialTheme.typography.headlineMedium.copy(
                fontSize = 28.sp,
                lineHeight = 40.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            ),
            color = RaizBlack,
            modifier = centered,
        )
        Text(
            text = stringResource(R.string.pocket_qr_to, payment.merchantText),
            style = paragraph.copy(textAlign = TextAlign.Center),
            color = MidText,
            modifier = centered,
        )
        if (payment.envelope.contribute) {
            Text(
                text = stringResource(R.string.pocket_qr_contribution, exactUsdcText(payment.envelope.estimatedContribution)),
                style = note.copy(textAlign = TextAlign.Center),
                color = SoftText,
                modifier = centered,
            )
        }
    }
    PocketCard(background = SoftYellow, spacing = 4.dp) {
        Text(
            text = stringResource(R.string.pocket_qr_promise_title),
            style = paragraph.copy(fontWeight = FontWeight.SemiBold),
            color = RaizBlack,
        )
        Text(stringResource(R.string.pocket_qr_promise_text), style = MaterialTheme.typography.bodyMedium, color = MidText)
    }
}

/** Desde que se cobra, las cifras son las del contrato. La que calculó el teléfono solo se dice si era otra. */
@Composable
private fun CollectedPage(
    payment: SentEnvelope,
    collected: Settlement.Collected,
    state: EnvelopeUiState,
    onDone: () -> Unit,
    onTransaction: (String) -> Unit,
) = PocketPage(
    actions = {
        MainButton(stringResource(R.string.pocket_pay_none_open), onDone)
        SideButton(stringResource(R.string.pocket_detail_view_tx), { onTransaction(collected.txHash) }, outlined = true)
    },
) {
    PageTitle(
        text = stringResource(R.string.pocket_detail_title),
        // Puede cambiar con la pantalla a la vista: un lector de pantalla lo dice.
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    ) { StateTag(SentState.COLLECTED) }
    PaymentHeader(payment, state.now.millis)
    PocketCard {
        DetailRow(stringResource(R.string.pocket_pay_to_merchant), exactUsdcText(payment.envelope.amount))
        DetailRow(stringResource(R.string.pocket_detail_contribution), exactUsdcText(collected.contribution), valueColor = RaizGreen)
        DetailRow(
            label = stringResource(R.string.pocket_detail_total),
            value = exactUsdcText(payment.envelope.amount + collected.contribution),
            strong = true,
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(Line),
        )
        Text(stringResource(R.string.pocket_detail_source), style = note, color = SoftText)
        state.otherContribution?.let {
            Text(
                text = stringResource(R.string.pocket_detail_differs, exactUsdcText(it)),
                style = note.copy(fontWeight = FontWeight.SemiBold),
                color = RaizBlack,
            )
        }
    }
    LeftoverCard(state)
}

@Composable
private fun ClosedPage(payment: SentEnvelope, state: EnvelopeUiState, onDone: () -> Unit) = PocketPage(
    actions = { MainButton(stringResource(R.string.pocket_pay_none_open), onDone) },
) {
    PageTitle(stringResource(R.string.pocket_detail_other_title)) { state.how?.let { StateTag(it) } }
    PaymentHeader(payment, state.now.millis)
    PocketCard { DetailRow(stringResource(R.string.pocket_pay_to_merchant), exactUsdcText(payment.envelope.amount)) }
    state.how?.let { Text(stringResource(it.text), style = paragraph, color = MidText) }
    LeftoverCard(state)
}

@Composable
private fun PaymentHeader(payment: SentEnvelope, nowMillis: Long) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = payment.merchantText,
            style = MaterialTheme.typography.headlineMedium.copy(fontSize = 20.sp, lineHeight = 26.sp),
            color = RaizBlack,
        )
        if (payment.signature != null) {
            Text(
                text = stringResource(R.string.pocket_detail_signed, sinceText(payment.createdAtMillis, nowMillis)),
                style = note,
                color = SoftText,
            )
        }
    }
}

/** Lo que sobra en el bolsillo de este pago, y desde cuándo se recupera. */
@Composable
private fun LeftoverCard(state: EnvelopeUiState) {
    val pocket = state.pocket?.takeIf { it.stage != PocketStage.REFUNDED && state.leftover > 0 } ?: return
    PocketCard(background = SoftYellow) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = if (state.now.canRefund(pocket)) {
                    stringResource(R.string.pocket_refund_now)
                } else {
                    stringResource(R.string.pocket_detail_leftover, dateText(pocket.times.refundFrom))
                },
                style = MaterialTheme.typography.bodyMedium,
                color = RaizBlack,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = exactUsdcText(state.leftover),
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = RaizBlack,
            )
        }
    }
}
