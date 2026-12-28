package com.raiz.app.ui.pocket

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.SignalCellularOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.raiz.app.R
import com.raiz.app.ui.i18n.exactUsdcText
import com.raiz.app.ui.theme.RaizBlack
import com.raiz.app.ui.theme.RaizGreen
import com.raiz.app.ui.theme.RaizWhite

/** La fila de Inicio que lleva al pago sin señal, con lo que hay ahora. */
@Composable
internal fun OfflineHomeRow(line: HomeLine, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = RaizWhite,
        border = BorderStroke(2.dp, RaizGreen),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(SoftGreen),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Outlined.SignalCellularOff, contentDescription = null, tint = RaizGreen, modifier = Modifier.size(22.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.pocket_home_title), style = MaterialTheme.typography.labelLarge, color = RaizBlack)
                Text(text = line.text(), style = note, color = SoftText)
            }
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = RaizBlack)
        }
    }
}

@Composable
private fun HomeLine.text(): String = when (this) {
    HomeLine.None -> stringResource(R.string.pocket_home_none)
    is HomeLine.Ready ->
        if (mayBeLate) stringResource(R.string.pocket_home_may_be_late)
        else pluralStringResource(R.plurals.pocket_home_ready, count, count, exactUsdcText(cap))
    is HomeLine.Refund -> stringResource(R.string.pocket_home_refund, exactUsdcText(amount))
    HomeLine.Doubtful -> stringResource(R.string.pocket_home_doubtful)
    HomeLine.NoReceipts -> stringResource(R.string.pocket_home_no_receipts)
    HomeLine.Rejected -> stringResource(R.string.pocket_home_rejected)
    HomeLine.Late -> stringResource(R.string.pocket_home_late)
    HomeLine.Spent -> stringResource(R.string.pocket_home_spent)
}
