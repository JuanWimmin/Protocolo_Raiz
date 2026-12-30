package com.raiz.app.ui.pocket

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.raiz.app.R
import com.raiz.app.ui.i18n.NO_VALUE
import com.raiz.app.ui.i18n.exactUsdcNumber
import com.raiz.app.ui.i18n.exactUsdcText
import com.raiz.app.ui.i18n.resolve
import com.raiz.app.ui.theme.RaizBlack
import com.raiz.app.ui.theme.RaizGreen
import com.raiz.app.ui.theme.RaizWhite

/** Separar dinero, con señal. La cifra la da el contrato: sin ella no se puede separar nada. */
@Composable
internal fun OpenPocketPage(state: PocketUiState, actions: PocketActions) {
    val form = state.form
    val ready = form.ready
    PocketPage(
        actions = {
            Outcome(state)
            if (state.work == PocketWork.OPENING) Progress(stringResource(R.string.pocket_open_sending))
            MainButton(
                text = ready?.let { stringResource(R.string.pocket_open_confirm, exactUsdcText(it)) }
                    ?: stringResource(R.string.pocket_open_confirm_blank),
                onClick = actions.onOpen,
                enabled = ready != null && state.work == null,
                busy = state.work == PocketWork.OPENING,
                icon = Icons.Outlined.Fingerprint,
            )
        },
    ) {
        PageTitle(stringResource(R.string.pocket_open_title))
        Text(stringResource(R.string.pocket_open_intro), style = paragraph, color = MidText)
        RisksLink(actions.onRisks, enabled = state.work == null)
        AmountField(stringResource(R.string.pocket_open_cap), form.capInput, actions.onCap, enabled = state.work == null)
        CountCard(form.count, actions.onCount, enabled = state.work == null)
        CostCard(form)
        form.problem?.let { problem ->
            Notice(problem.resolve())
            if (form.canRetry) SideButton(stringResource(R.string.pocket_open_retry), actions.onRetry, state.work == null, outlined = true)
        }
        TimesCard(PocketTimes.from(state.now.millis))
        Text(stringResource(R.string.pocket_open_note), style = note, color = SoftText)
        MoreMoney(state, actions)
    }
}

@Composable
private fun CountCard(count: Int, onChange: (Int) -> Unit, enabled: Boolean) = PocketCard {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.pocket_open_count),
            style = paragraph.copy(fontWeight = FontWeight.Medium),
            color = RaizBlack,
            modifier = Modifier.weight(1f),
        )
        StepButton(Icons.Outlined.Remove, stringResource(R.string.pocket_open_less), enabled && count > 1) { onChange(count - 1) }
        Text(
            text = count.toString(),
            style = MaterialTheme.typography.labelLarge.copy(fontSize = 20.sp, lineHeight = 28.sp),
            color = RaizBlack,
            // Un lector de pantalla dice el número nuevo tras cada toque.
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        StepButton(Icons.Outlined.Add, stringResource(R.string.pocket_open_more), enabled && count < MAX_COUNT) { onChange(count + 1) }
    }
}

@Composable
private fun StepButton(icon: ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) = OutlinedIconButton(
    onClick = onClick,
    enabled = enabled,
    modifier = Modifier.size(44.dp),
    shape = CircleShape,
    border = BorderStroke(1.5.dp, if (enabled) RaizGreen else Line),
    colors = IconButtonDefaults.outlinedIconButtonColors(containerColor = RaizWhite, contentColor = RaizGreen, disabledContainerColor = RaizWhite),
) {
    Icon(imageVector = icon, contentDescription = label, modifier = Modifier.size(20.dp))
}

@Composable
private fun CostCard(form: OpenForm) {
    val quote = (form.cost as? Cost.Known)?.quote
    PocketCard(background = SoftGreen, spacing = 4.dp) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) {},
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            val style = MaterialTheme.typography.labelLarge.copy(fontSize = 17.sp, lineHeight = 24.sp)
            Text(
                text = stringResource(R.string.pocket_open_cost),
                style = style.copy(fontWeight = FontWeight.Normal),
                color = RaizBlack,
                modifier = Modifier
                    .weight(1f)
                    .alignByBaseline(),
            )
            Text(
                text = quote?.let { exactUsdcText(it.locked) } ?: NO_VALUE,
                style = style.copy(fontWeight = FontWeight.Bold),
                color = RaizGreen,
                modifier = Modifier.alignByBaseline(),
            )
        }
        val payments = form.cap * form.count
        val text = when {
            form.cost is Cost.NoCap -> stringResource(R.string.pocket_open_no_cap)
            form.cost is Cost.Asking || form.checking -> stringResource(R.string.pocket_open_asking)
            quote != null -> pluralStringResource(
                R.plurals.pocket_open_cost_note,
                form.count,
                exactUsdcNumber(payments),
                exactUsdcNumber(quote.locked - payments),
            )
            else -> null
        }
        if (text != null) Text(text, style = note, color = Color(0xFF4F5B56))
    }
}

/** Las llaves que admite el contrato en un bolsillo. */
internal const val MAX_COUNT = 16
