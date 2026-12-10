package com.raiz.app.ui.become_resident

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.HowToVote
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.raiz.app.R
import com.raiz.app.ui.theme.RaizBlack
import com.raiz.app.ui.theme.RaizPurple
import com.raiz.app.ui.theme.RaizWhite
import com.raiz.app.ui.theme.RaizYellow

/**
 * Pantalla "Soy residente" del onboarding: la persona entra con el rol de residente.
 *
 * Con v2 el territorio sale de la invitación, así que aquí ya no se elige: la pantalla cuenta que la
 * credencial se obtiene canjeando el código de invitación (en Propuestas, con la wallet ya creada) y
 * al confirmar el caller (MainActivity) guarda el rol RESIDENT y entra a la app. Nada se registra en
 * la cadena desde aquí.
 *
 * @param onBack    Vuelve a la selección de rol.
 * @param onConfirm Entra como residente: el caller persiste el rol y navega.
 */
@Composable
fun BecomeResidentScreen(
    onBack: () -> Unit,
    onConfirm: () -> Unit,
) {
    Scaffold(containerColor = MaterialTheme.colorScheme.background) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // ── Cabecera ───────────────────────────────────────────────────
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) {
                    Icon(Icons.Outlined.ArrowBack, contentDescription = stringResource(R.string.common_back), tint = RaizBlack)
                }
                Text(
                    stringResource(R.string.become_resident_form_title),
                    style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                    color = RaizBlack,
                )
            }

            Text(
                text = stringResource(R.string.become_resident_form_intro),
                style = MaterialTheme.typography.bodyMedium,
                color = RaizBlack.copy(alpha = 0.7f),
            )

            InviteNote()

            Spacer(modifier = Modifier.weight(1f))

            // ── Confirmar ──────────────────────────────────────────────────
            Button(
                onClick = onConfirm,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = RaizPurple,
                    contentColor = RaizWhite,
                ),
                shape = RoundedCornerShape(14.dp),
            ) {
                Icon(Icons.Outlined.HowToVote, contentDescription = null)
                Spacer(modifier = Modifier.size(8.dp))
                Text(
                    text = stringResource(R.string.become_resident_form_continue),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

/** Cómo se obtiene la credencial: con el código de invitación, en Propuestas. Mismo estilo que la nota de demo de antes. */
@Composable
private fun InviteNote() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(RaizYellow.copy(alpha = 0.18f))
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(R.string.become_resident_form_invite_note),
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
            color = RaizBlack.copy(alpha = 0.7f),
        )
    }
}
