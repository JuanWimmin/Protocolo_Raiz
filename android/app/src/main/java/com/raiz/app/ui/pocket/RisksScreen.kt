package com.raiz.app.ui.pocket

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.raiz.app.R
import com.raiz.app.ui.theme.RaizBlack
import com.raiz.app.ui.theme.RaizGreen
import com.raiz.app.ui.theme.RaizWhite

/**
 * Un riesgo o un límite del pago sin señal. Van en el orden de `strings_risks.xml`, de donde `scripts/sync_risks.py` copia los mismos
 * textos al README y a `docs/limits.md`.
 */
internal enum class Risk(@StringRes val title: Int, @StringRes val text: Int) {
    TEST(R.string.risk_test_title, R.string.risk_test_text),
    PUBLIC(R.string.risk_public_title, R.string.risk_public_text),
    LOCKED(R.string.risk_locked_title, R.string.risk_locked_text),
    FINAL(R.string.risk_final_title, R.string.risk_final_text),
    PHONE(R.string.risk_phone_title, R.string.risk_phone_text),
    PROMISE(R.string.risk_promise_title, R.string.risk_promise_text),
    REUSE(R.string.risk_reuse_title, R.string.risk_reuse_text),
    RECEIPT(R.string.risk_receipt_title, R.string.risk_receipt_text),
}

private val FOR_ALL = listOf(Risk.TEST, Risk.PUBLIC)
private val PAYING = R.string.risks_paying to listOf(Risk.LOCKED, Risk.FINAL, Risk.PHONE)
private val COLLECTING = R.string.risks_collecting to listOf(Risk.PROMISE, Risk.REUSE, Risk.RECEIPT)

private val YellowLine = Color(0xFFEAD9A2)

/** «Lo que conviene saber». A quien viene de Mis cobros, [collecting], lo de cobrar le sale antes que lo de pagar. */
@Composable
internal fun RisksScreen(onBack: () -> Unit, collecting: Boolean = false) = PocketPage(
    actions = { SideButton(stringResource(R.string.risks_back), onBack, outlined = true) },
) {
    PageTitle(stringResource(R.string.risks_title))
    Text(stringResource(R.string.risks_intro), style = paragraph, color = MidText)
    RisksCard(FOR_ALL, background = SoftYellow, line = YellowLine)
    for ((title, risks) in if (collecting) listOf(COLLECTING, PAYING) else listOf(PAYING, COLLECTING)) {
        Text(
            text = stringResource(title),
            style = MaterialTheme.typography.labelLarge,
            color = RaizBlack,
            modifier = Modifier
                .padding(top = 6.dp)
                .semantics { heading() },
        )
        RisksCard(risks)
    }
}

@Composable
private fun RisksCard(risks: List<Risk>, background: Color = RaizWhite, line: Color = Line) = PocketCard(
    background = background,
    spacing = 0.dp,
    padding = PaddingValues(horizontal = 18.dp, vertical = 4.dp),
) {
    risks.forEachIndexed { index, risk ->
        if (index > 0) HorizontalDivider(color = line)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) {}
                .padding(vertical = 13.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(stringResource(risk.title), style = MaterialTheme.typography.labelLarge, color = RaizBlack)
            Text(stringResource(risk.text), style = MaterialTheme.typography.bodyMedium, color = MidText)
        }
    }
}

/** La fila que abre «Lo que conviene saber». */
@Composable
internal fun RisksLink(onClick: () -> Unit, enabled: Boolean = true) {
    val color = if (enabled) RaizGreen else SoftText
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Info, contentDescription = null, tint = color, modifier = Modifier.size(22.dp))
        Text(
            text = stringResource(R.string.risks_title),
            style = paragraph.copy(fontWeight = FontWeight.SemiBold),
            color = color,
            modifier = Modifier.weight(1f),
        )
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = color, modifier = Modifier.size(22.dp))
    }
}

/** Un solo riesgo, para explicar lo que se acaba de tocar. */
@Composable
internal fun RiskDialog(risk: Risk, onClose: () -> Unit) = AlertDialog(
    onDismissRequest = onClose,
    shape = RoundedCornerShape(28.dp),
    containerColor = RaizWhite,
    title = { Text(stringResource(risk.title), style = MaterialTheme.typography.headlineMedium, color = RaizBlack) },
    text = {
        Text(
            text = stringResource(risk.text),
            style = paragraph,
            color = MidText,
            modifier = Modifier.verticalScroll(rememberScrollState()),
        )
    },
    confirmButton = {
        TextButton(onClick = onClose) {
            Text(stringResource(R.string.risks_got_it), style = MaterialTheme.typography.labelLarge, color = RaizGreen)
        }
    },
)
