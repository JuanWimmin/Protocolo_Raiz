package com.raiz.app.ui.pocket

import androidx.annotation.PluralsRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.raiz.app.R
import com.raiz.app.ui.i18n.exactUsdcText
import com.raiz.app.ui.theme.RaizBlack
import com.raiz.app.ui.theme.RaizGreen
import com.raiz.app.ui.theme.RaizWhite

/** Antes de cerrar la sesión con dinero sin terminar de mover. No lo impide: nada de eso se borra. */
@Composable
internal fun OfflineLogoutDialog(unfinished: Unfinished, onStay: () -> Unit, onLeave: () -> Unit) {
    AlertDialog(
        onDismissRequest = onStay,
        shape = RoundedCornerShape(28.dp),
        containerColor = RaizWhite,
        title = { Text(stringResource(R.string.pocket_logout_title), style = MaterialTheme.typography.headlineMedium, color = RaizBlack) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Money(R.plurals.pocket_logout_pockets, unfinished.pockets, unfinished.inPockets)
                if (unfinished.doubtful > 0) Money(stringResource(R.string.pocket_logout_doubtful, exactUsdcText(unfinished.doubtful)))
                Money(R.plurals.pocket_logout_sent, unfinished.sent, unfinished.promised)
                Money(R.plurals.pocket_logout_received, unfinished.received, unfinished.toCollect)
                Text(stringResource(R.string.pocket_logout_text), style = MaterialTheme.typography.bodyMedium, color = MidText)
                if (unfinished.received > 0) {
                    Text(
                        text = stringResource(R.string.pocket_logout_warning),
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = DarkRed,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onStay) {
                Text(stringResource(R.string.pocket_logout_stay), style = MaterialTheme.typography.labelLarge, color = RaizGreen)
            }
        },
        dismissButton = {
            TextButton(onClick = onLeave) {
                Text(stringResource(R.string.pocket_logout_leave), style = MaterialTheme.typography.labelLarge, color = RaizBlack)
            }
        },
    )
}

/** [count] cosas con [amount] entre todas, si hay alguna. */
@Composable
private fun Money(@PluralsRes text: Int, count: Int, amount: Long) {
    if (count > 0) Money(pluralStringResource(text, count, count, exactUsdcText(amount)))
}

@Composable
private fun Money(text: String) = Text(text, style = paragraph.copy(fontWeight = FontWeight.SemiBold), color = RaizBlack)
