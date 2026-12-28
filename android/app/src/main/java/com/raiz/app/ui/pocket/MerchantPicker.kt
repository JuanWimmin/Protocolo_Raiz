package com.raiz.app.ui.pocket

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.raiz.app.R
import com.raiz.app.data.model.abbreviated
import com.raiz.app.ui.i18n.resolve
import com.raiz.app.ui.i18n.textRes
import com.raiz.app.ui.theme.RaizBlack
import com.raiz.app.ui.theme.RaizGreen

/** ¿A quién se le paga? Sin señal: el QR del comercio, o las listas que ya leyó este teléfono. */
@Composable
internal fun MerchantPicker(state: OfflinePayState, actions: OfflinePayActions) = PocketPage(
    actions = {
        state.problem?.let { Notice(it.resolve()) }
        MainButton(stringResource(R.string.pocket_pay_scan), actions.onScan, icon = Icons.Outlined.QrCodeScanner)
    },
) {
    PageTitle(stringResource(R.string.pocket_pay_who)) { OfflineTag() }
    if (state.merchants.isEmpty()) {
        Text(stringResource(R.string.pocket_pay_no_list), style = paragraph, color = MidText)
    } else {
        Text(
            text = stringResource(R.string.pocket_pay_list),
            style = MaterialTheme.typography.labelLarge,
            color = RaizBlack,
            modifier = Modifier.semantics { heading() },
        )
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            state.merchants.forEach { payee ->
                PocketCard(
                    modifier = Modifier.clickable(role = Role.Button) { actions.onChoose(payee) },
                    spacing = 2.dp,
                    padding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    Text(payee.title, style = MaterialTheme.typography.labelLarge, color = RaizBlack)
                    ListedLine(payee, state.now.millis)
                }
            }
        }
    }
}

/** A quién se le va a pagar. Si no está en la lista de este teléfono, hay que decir que sí. */
@Composable
internal fun PayeeCard(payee: Payee, state: OfflinePayState, actions: OfflinePayActions) {
    PocketCard(spacing = 2.dp) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = payee.title,
                    style = MaterialTheme.typography.headlineMedium.copy(fontSize = 20.sp, lineHeight = 26.sp),
                    color = RaizBlack,
                )
                // Sin nombre, el título ya es la dirección.
                if (payee.title != payee.address.abbreviated()) ListedLine(payee, state.now.millis)
            }
            if (state.editable) {
                TextButton(onClick = { actions.onChoose(null) }) {
                    Text(
                        text = stringResource(R.string.pocket_pay_change),
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = RaizGreen,
                    )
                }
            }
        }
    }
    if (payee.listedAtMillis == null) {
        PocketCard(background = SoftYellow, spacing = 4.dp) {
            Text(
                text = stringResource(R.string.pocket_pay_unknown_title),
                style = paragraph.copy(fontWeight = FontWeight.SemiBold),
                color = RaizBlack,
            )
            Text(stringResource(R.string.pocket_pay_unknown_text), style = MaterialTheme.typography.bodyMedium, color = MidText)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .toggleable(
                        value = state.acceptsUnknown,
                        enabled = state.editable,
                        role = Role.Checkbox,
                        onValueChange = actions.onAcceptUnknown,
                    ),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Se toca la fila entera, y un lector de pantalla la dice como una sola cosa.
                Checkbox(
                    checked = state.acceptsUnknown,
                    onCheckedChange = null,
                    enabled = state.editable,
                    colors = CheckboxDefaults.colors(checkedColor = RaizGreen, uncheckedColor = RaizBlack),
                )
                Text(stringResource(R.string.pocket_pay_unknown_accept), style = MaterialTheme.typography.bodyMedium, color = RaizBlack)
            }
        }
    }
}

/** «Café · de la lista guardada hoy a las 9:40», o su dirección si no está en ninguna. */
@Composable
private fun ListedLine(payee: Payee, nowMillis: Long) {
    val category = payee.category
    val text = if (category != null && payee.listedAtMillis != null) {
        stringResource(R.string.pocket_pay_listed, stringResource(category.textRes()), sinceText(payee.listedAtMillis, nowMillis))
    } else {
        payee.address.abbreviated()
    }
    Text(text, style = note, color = SoftText)
}
