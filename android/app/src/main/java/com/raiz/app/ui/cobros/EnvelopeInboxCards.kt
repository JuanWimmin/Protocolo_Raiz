package com.raiz.app.ui.cobros

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.raiz.app.R
import com.raiz.app.data.pocket.MerchantStanding
import com.raiz.app.data.pocket.ReceivedEnvelope
import com.raiz.app.ui.i18n.exactUsdcText
import com.raiz.app.ui.pocket.MidText
import com.raiz.app.ui.pocket.PocketCard
import com.raiz.app.ui.pocket.SideButton
import com.raiz.app.ui.pocket.SoftGreen
import com.raiz.app.ui.pocket.SoftRed
import com.raiz.app.ui.pocket.SoftText
import com.raiz.app.ui.pocket.SoftYellow
import com.raiz.app.ui.pocket.note
import com.raiz.app.ui.theme.RaizBlack

/** Escanear un pago sin señal, y si este teléfono puede comprobarlo él solo: conviene saberlo antes de quedarse sin señal. */
@Composable
internal fun ScanCard(state: InboxState, onScan: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SideButton(stringResource(R.string.collect_scan), onScan, outlined = true, icon = Icons.Outlined.QrCodeScanner)
        Text(
            text = when (state.standing) {
                MerchantStanding.NOT_A_MERCHANT -> stringResource(R.string.collect_checks_not_merchant)
                MerchantStanding.CANNOT_RECEIVE -> stringResource(R.string.collect_checks_no_usdc)
                else -> state.checksUntil?.let { stringResource(R.string.collect_checks_until, untilText(it, state.nowMillis)) }
                    ?: stringResource(R.string.collect_checks_online)
            },
            style = note.copy(textAlign = TextAlign.Center),
            color = SoftText,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** Unos pagos sin señal y lo que suman. Va aparte de las ventas, y nunca se suma a ellas. */
@Composable
internal fun InboxCard(block: InboxBlock, nowMillis: Long, onClick: () -> Unit) {
    val count = block.envelopes.size
    val troubled = block.envelopes.any { it.isTroubled(nowMillis) || it.isLate(nowMillis) }
    PocketCard(
        modifier = Modifier.clickable(role = Role.Button, onClick = onClick),
        background = when (block.kind) {
            InboxBlock.Kind.WAITING -> SoftYellow
            InboxBlock.Kind.PAID -> SoftGreen
            InboxBlock.Kind.FAILED -> SoftRed
        },
        padding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = when (block.kind) {
                        InboxBlock.Kind.WAITING -> pluralStringResource(R.plurals.collect_block_waiting, count, count)
                        InboxBlock.Kind.PAID -> pluralStringResource(R.plurals.collect_block_paid, count, count)
                        InboxBlock.Kind.FAILED -> pluralStringResource(R.plurals.collect_block_failed, count, count)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = RaizBlack,
                )
                Text(
                    text = exactUsdcText(block.total),
                    style = MaterialTheme.typography.headlineMedium.copy(fontSize = 24.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold),
                    color = RaizBlack,
                )
                Text(
                    text = when (block.kind) {
                        InboxBlock.Kind.WAITING ->
                            pluralStringResource(if (troubled) R.plurals.collect_block_trouble_text else R.plurals.collect_block_waiting_text, count)
                        InboxBlock.Kind.PAID -> pluralStringResource(R.plurals.collect_block_paid_text, count)
                        InboxBlock.Kind.FAILED -> stringResource(R.string.collect_block_failed_text)
                    },
                    style = note,
                    color = MidText,
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                contentDescription = null,
                tint = RaizBlack,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

/** Uno de los pagos de la lista. */
@Composable
internal fun PromiseCard(envelope: ReceivedEnvelope, nowMillis: Long, onClick: () -> Unit) {
    PocketCard(
        modifier = Modifier.clickable(role = Role.Button, onClick = onClick),
        spacing = 6.dp,
        padding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(modifier = Modifier.weight(1f)) {
                Text(exactUsdcText(envelope.container.envelope.amount), style = MaterialTheme.typography.labelLarge, color = RaizBlack)
                Text(whenText(envelope.acceptedAtMillis, nowMillis), style = note, color = SoftText)
            }
            PromiseTag(envelope.state(nowMillis))
        }
        Text(envelope.stateText(nowMillis), style = note, color = MidText)
    }
}
