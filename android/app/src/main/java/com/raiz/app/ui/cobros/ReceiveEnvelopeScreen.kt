package com.raiz.app.ui.cobros

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
import com.raiz.app.R
import com.raiz.app.data.pocket.EnvelopeContainer
import com.raiz.app.data.pocket.IncomingEnvelope
import com.raiz.app.data.pocket.Reading
import com.raiz.app.data.pocket.ReceivedEnvelope
import com.raiz.app.data.pocket.Refusal
import com.raiz.app.data.pocket.Settlement
import com.raiz.app.ui.i18n.exactUsdcText
import com.raiz.app.ui.i18n.resolve
import com.raiz.app.ui.pocket.DetailRow
import com.raiz.app.ui.pocket.MainButton
import com.raiz.app.ui.pocket.MidText
import com.raiz.app.ui.pocket.Notice
import com.raiz.app.ui.pocket.PageTitle
import com.raiz.app.ui.pocket.PocketCard
import com.raiz.app.ui.pocket.PocketPage
import com.raiz.app.ui.pocket.Progress
import com.raiz.app.ui.pocket.Risk
import com.raiz.app.ui.pocket.RiskDialog
import com.raiz.app.ui.pocket.SideButton
import com.raiz.app.ui.pocket.SoftText
import com.raiz.app.ui.pocket.SoftYellow
import com.raiz.app.ui.pocket.Tag
import com.raiz.app.ui.pocket.label
import com.raiz.app.ui.pocket.note
import com.raiz.app.ui.pocket.paragraph
import com.raiz.app.ui.pocket.sinceText
import com.raiz.app.ui.qr.rememberQrScanner
import com.raiz.app.ui.theme.RaizBlack
import com.raiz.app.ui.theme.RaizGreen
import com.raiz.app.ui.theme.RaizWhite
import com.raiz.app.ui.util.StellarExpert

/** Un pago sin señal recién escaneado: si se puede cobrar, y para quién. Al aceptarlo se pasa a ver cómo va ([onPromise]). */
@Composable
fun ReceiveEnvelopeScreen(
    onPromise: (ReceivedEnvelope) -> Unit,
    onClose: () -> Unit,
    viewModel: ReceiveEnvelopeViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsState()
    val context = LocalContext.current
    val scan = rememberQrScanner(stringResource(R.string.collect_scan_prompt), viewModel::scanned)

    val accepted = state.accepted
    LaunchedEffect(accepted) { if (accepted != null) onPromise(accepted) }

    ReceiveContent(
        state = state,
        actions = ReceiveActions(
            onAccept = viewModel::accept,
            onHelp = viewModel::help,
            onPromise = onPromise,
            onScan = scan,
            onCheck = viewModel::check,
            onClose = onClose,
            onTransaction = { StellarExpert.open(context, StellarExpert.txUrl(it)) },
        ),
    )
}

/** Lo que hacen los botones de la pantalla. */
internal class ReceiveActions(
    val onAccept: (IncomingEnvelope) -> Unit = {},
    val onHelp: (IncomingEnvelope) -> Unit = {},
    val onPromise: (ReceivedEnvelope) -> Unit = {},
    val onScan: () -> Unit = {},
    val onCheck: () -> Unit = {},
    val onClose: () -> Unit = {},
    val onTransaction: (txHash: String) -> Unit = {},
)

/** La pantalla sin ViewModel: lo que muestra sale de [state]. */
@Composable
internal fun ReceiveContent(state: ReceiveState, actions: ReceiveActions) {
    val reading = state.reading
    when (state.view) {
        ReceiveView.READING -> ReadingPage()
        ReceiveView.BLOCKED -> BlockedPage(state, actions)
        ReceiveView.MINE -> if (reading is Reading.Mine) MinePage(reading.envelope, state, actions)
        ReceiveView.ANOTHER -> if (reading is Reading.Another) AnotherPage(reading.envelope, state, actions)
        ReceiveView.HELPED -> if (reading is Reading.Another) HelpedPage(reading.envelope, state, actions)
        ReceiveView.KNOWN -> if (reading is Reading.Known) KnownPage(reading.envelope, state, actions)
        ReceiveView.PAID -> if (reading is Reading.Paid) PaidPage(reading.container, state, actions)
        ReceiveView.REFUSED -> if (reading is Reading.Refused) RefusedPage(reading.reason, actions)
    }
}

@Composable
private fun ReadingPage() = Column(
    modifier = Modifier.fillMaxSize(),
    verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
    horizontalAlignment = Alignment.CenterHorizontally,
) {
    CircularProgressIndicator(color = RaizGreen)
    Progress(stringResource(R.string.collect_reading))
}

/** No se pudo comprobar. A veces basta con repetirlo: el bolsillo se acaba de abrir, y la red aún no lo enseña. */
@Composable
private fun BlockedPage(state: ReceiveState, actions: ReceiveActions) = PocketPage(
    actions = {
        MainButton(stringResource(R.string.collect_online_again), actions.onCheck)
        SideButton(stringResource(R.string.collect_close), actions.onClose)
    },
) {
    PageTitle(stringResource(R.string.collect_read_title))
    Notice(state.blocked?.resolve().orEmpty())
}

/** El título de algo que aparece con la pantalla a la vista: un lector de pantalla lo dice. */
@Composable
private fun NewTitle(text: String, tag: @Composable () -> Unit = {}) =
    PageTitle(text, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }, tag = tag)

/** Una página de la que solo se puede volver, o escanear otra cosa. */
@Composable
private fun ClosingPage(title: String, actions: ReceiveActions, content: @Composable ColumnScope.() -> Unit) = PocketPage(
    actions = {
        MainButton(stringResource(R.string.collect_close), actions.onClose)
        SideButton(stringResource(R.string.collect_scan_again), actions.onScan)
    },
) {
    PageTitle(title)
    content()
}

// ── Para este comercio ──────────────────────────────────────────────────────────────────────

@Composable
private fun MinePage(envelope: IncomingEnvelope, state: ReceiveState, actions: ReceiveActions) {
    val amount = exactUsdcText(envelope.container.envelope.amount)
    var explainsLevel by rememberSaveable { mutableStateOf(false) }
    if (explainsLevel) RiskDialog(Risk.REUSE, onClose = { explainsLevel = false })
    PocketPage(
        actions = {
            state.problem?.let { Notice(it.resolve()) }
            MainButton(stringResource(R.string.collect_accept, amount), { actions.onAccept(envelope) }, busy = state.working)
            SideButton(stringResource(R.string.collect_not_that_amount), actions.onClose, enabled = !state.working)
        },
    ) {
        NewTitle(stringResource(R.string.collect_read_title)) {
            if (!envelope.online) Tag(stringResource(R.string.pocket_pay_tag), background = RaizBlack, color = RaizWhite)
        }
        PocketCard(spacing = 6.dp) {
            Text(
                text = stringResource(if (envelope.online) R.string.collect_checked_network else R.string.collect_checked_phone),
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = RaizGreen,
            )
            Checked(stringResource(if (envelope.online) R.string.collect_check_payable else R.string.collect_check_signed))
            Checked(stringResource(R.string.collect_check_yours))
            Checked(stringResource(R.string.collect_check_new))
        }
        PocketCard(modifier = Modifier.semantics(mergeDescendants = true) {}, spacing = 2.dp) {
            Centered(stringResource(R.string.collect_ask_amount), color = MidText)
            BigAmount(amount)
            Text(
                text = stringResource(R.string.collect_ask_contribution),
                style = note.copy(textAlign = TextAlign.Center),
                color = SoftText,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        state.otherAmount?.let { Notice(stringResource(R.string.collect_other_amount, exactUsdcText(it), amount)) }
        PocketCard(spacing = 8.dp) {
            DetailRow(stringResource(R.string.collect_row_until), deadlineText(envelope.collectByMillis, state.nowMillis))
            envelope.level?.let {
                DetailRow(stringResource(R.string.collect_row_phone), stringResource(it.label), onExplain = { explainsLevel = true })
            }
            Text(stringResource(R.string.collect_estimate), style = note, color = SoftText)
        }
        PocketCard(background = SoftYellow, spacing = 4.dp) {
            Text(
                text = stringResource(R.string.collect_promise_title),
                style = paragraph.copy(fontWeight = FontWeight.SemiBold),
                color = RaizBlack,
            )
            Text(
                text = stringResource(if (envelope.online) R.string.collect_promise_online else R.string.collect_promise_offline),
                style = MaterialTheme.typography.bodyMedium,
                color = MidText,
            )
        }
    }
}

/** Algo comprobado, o que se puede dar por hecho. */
@Composable
private fun Checked(text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Outlined.Check, contentDescription = null, tint = RaizGreen, modifier = Modifier.size(18.dp))
        Text(text = text, style = MaterialTheme.typography.bodyMedium, color = RaizBlack, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun Centered(text: String, color: Color) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium.copy(textAlign = TextAlign.Center),
        color = color,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
internal fun BigAmount(amount: String) {
    Text(
        text = amount,
        style = MaterialTheme.typography.headlineMedium.copy(
            fontSize = 36.sp,
            lineHeight = 46.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
        ),
        color = RaizBlack,
        modifier = Modifier.fillMaxWidth(),
    )
}

// ── Para otro comercio ──────────────────────────────────────────────────────────────────────

@Composable
private fun AnotherPage(envelope: IncomingEnvelope, state: ReceiveState, actions: ReceiveActions) = PocketPage(
    actions = {
        state.problem?.let { Notice(it.resolve()) }
        MainButton(stringResource(R.string.collect_help_do, state.merchantText), { actions.onHelp(envelope) }, busy = state.working)
        SideButton(stringResource(R.string.collect_help_no), actions.onClose, enabled = !state.working)
    },
) {
    NewTitle(stringResource(R.string.collect_help_title))
    AnotherAmount(envelope, state)
    Text(stringResource(R.string.collect_help_text), style = paragraph, color = MidText)
    PocketCard {
        Checked(stringResource(R.string.collect_help_money))
        Checked(stringResource(R.string.collect_help_free))
        Checked(stringResource(R.string.collect_help_not_saved))
    }
}

@Composable
private fun AnotherAmount(envelope: IncomingEnvelope, state: ReceiveState) = PocketCard(
    modifier = Modifier.semantics(mergeDescendants = true) {},
    spacing = 2.dp,
    padding = PaddingValues(horizontal = 18.dp, vertical = 20.dp),
) {
    BigAmount(exactUsdcText(envelope.container.envelope.amount))
    Text(
        text = stringResource(R.string.collect_help_to, state.merchantText),
        style = paragraph.copy(textAlign = TextAlign.Center),
        color = MidText,
        modifier = Modifier.fillMaxWidth(),
    )
}

/** Cómo acabó. Solo se dice «cobrado» con su transacción a la vista. */
@Composable
private fun HelpedPage(envelope: IncomingEnvelope, state: ReceiveState, actions: ReceiveActions) {
    val outcome = state.outcome
    PocketPage(
        actions = {
            state.problem?.let { Notice(it.resolve()) }
            if (outcome == null) MainButton(stringResource(R.string.collect_help_look), { actions.onHelp(envelope) }, busy = state.working)
            if (outcome is Settlement.Collected) {
                SideButton(stringResource(R.string.pocket_detail_view_tx), { actions.onTransaction(outcome.txHash) }, outlined = true)
            }
            if (outcome == null) {
                SideButton(stringResource(R.string.collect_close), actions.onClose, enabled = !state.working)
            } else {
                MainButton(stringResource(R.string.collect_close), actions.onClose)
            }
        },
    ) {
        NewTitle(
            when (outcome) {
                is Settlement.Collected -> stringResource(R.string.collect_help_done, state.merchantText)
                is Settlement.Paid -> stringResource(R.string.collect_paid_title)
                is Settlement.Void -> stringResource(R.string.collect_state_failed)
                null -> stringResource(R.string.collect_help_unseen)
            },
        )
        AnotherAmount(envelope, state)
        Text(
            text = stringResource(
                when (outcome) {
                    is Settlement.Collected -> R.string.collect_help_done_text
                    is Settlement.Paid -> R.string.collect_paid_another
                    is Settlement.Void -> outcome.text
                    null -> R.string.collect_help_unseen_text
                },
            ),
            style = paragraph,
            color = MidText,
        )
    }
}

// ── Lo que no se acepta ─────────────────────────────────────────────────────────────────────

@Composable
private fun KnownPage(envelope: ReceivedEnvelope, state: ReceiveState, actions: ReceiveActions) = PocketPage(
    actions = {
        MainButton(stringResource(R.string.collect_known_see), { actions.onPromise(envelope) })
        SideButton(stringResource(R.string.collect_close), actions.onClose)
    },
) {
    PageTitle(stringResource(R.string.collect_known_title)) { PromiseTag(envelope.state(state.nowMillis)) }
    Notice(stringResource(R.string.collect_known_text, sinceText(envelope.acceptedAtMillis, state.nowMillis)))
    PocketCard { BigAmount(exactUsdcText(envelope.container.envelope.amount)) }
}

@Composable
private fun PaidPage(container: EnvelopeContainer, state: ReceiveState, actions: ReceiveActions) {
    val yours = container.envelope.merchant == state.address
    ClosingPage(stringResource(R.string.collect_paid_title), actions) {
        Notice(stringResource(if (yours) R.string.collect_paid_yours else R.string.collect_paid_another))
        PocketCard { BigAmount(exactUsdcText(container.envelope.amount)) }
    }
}

@Composable
private fun RefusedPage(reason: Refusal, actions: ReceiveActions) {
    val advice = reason.advice
    PocketPage(
        actions = {
            if (advice.checksAgain) {
                MainButton(stringResource(R.string.collect_online_again), actions.onCheck)
            } else {
                MainButton(stringResource(R.string.collect_scan_again), actions.onScan)
            }
            SideButton(stringResource(R.string.collect_close), actions.onClose)
        },
    ) {
        PageTitle(stringResource(advice.title))
        Notice(stringResource(reason.text))
        advice.text?.let { Text(stringResource(it), style = paragraph, color = MidText) }
    }
}
