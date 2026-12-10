package com.raiz.app.ui.governance

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import android.app.Activity
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.raiz.app.R
import com.raiz.app.data.model.RaizConstants
import com.raiz.app.ui.i18n.resolve
import com.raiz.app.ui.i18n.usdcNumber
import com.raiz.app.ui.theme.RaizBlack
import com.raiz.app.ui.theme.RaizGreen
import com.raiz.app.ui.theme.RaizPurple
import com.raiz.app.ui.theme.RaizWhite

/** El monto de ejemplo del placeholder ("Ej: 50.00"): 50 USDC, en stroops. */
private const val AMOUNT_PLACEHOLDER_STROOPS = 50 * RaizConstants.USDC_STROOPS_PER_UNIT

/** Límites de la duración de la votación en días (los del contrato y los del slider). */
private const val MIN_DURATION_DAYS = 3
private const val MAX_DURATION_DAYS = 14

/**
 * Formulario para crear una propuesta de gasto del fondo del barrio.
 *
 * Campos:
 *   - Descripción (texto libre, máx 200 chars)
 *   - Monto solicitado (USDC → se convierte a stroops ×10_000_000)
 *   - Beneficiario (Stellar address G... de 56 chars)
 *   - Duración (3-14 días, slider)
 *
 * Al confirmar: llama [SorobanClient.createProposal] y vuelve a
 * ProposalsScreen (onSuccess).
 */
@Composable
fun CreateProposalScreen(
    onBack: () -> Unit,
    onSuccess: () -> Unit,
    viewModel: CreateProposalViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsState()
    // El Activity es necesario para la rama passkey (Credential Manager WebAuthn).
    // Se ignora en la rama clásica/demo.
    val context = LocalContext.current

    Scaffold(containerColor = MaterialTheme.colorScheme.background) { padding ->
        if (state.success) {
            SuccessContent(
                proposalId = state.successProposalId,
                onDone = onSuccess,
            )
            return@Scaffold
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // ── Header con botón atrás ─────────────────────────────────
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) {
                    Icon(Icons.Outlined.ArrowBack, contentDescription = stringResource(R.string.common_back), tint = RaizBlack)
                }
                Text(
                    text = stringResource(R.string.governance_create_title),
                    style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                    color = RaizBlack,
                )
            }

            Text(
                text = stringResource(R.string.governance_create_intro),
                style = MaterialTheme.typography.bodyMedium,
                color = RaizBlack.copy(alpha = 0.7f),
            )

            // ── Descripción ────────────────────────────────────────────
            OutlinedTextField(
                value = state.description,
                onValueChange = viewModel::updateDescription,
                label = { Text(stringResource(R.string.governance_create_description_label)) },
                placeholder = { Text(stringResource(R.string.governance_create_description_placeholder)) },
                minLines = 3,
                maxLines = 5,
                modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                ),
                shape = RoundedCornerShape(12.dp),
                colors = fieldColors(),
                supportingText = {
                    Text(
                        "${state.description.length}/200",
                        style = MaterialTheme.typography.bodySmall,
                        color = RaizBlack.copy(alpha = 0.4f),
                    )
                },
            )

            // ── Monto en USDC ──────────────────────────────────────────
            OutlinedTextField(
                value = state.amountUsdc,
                onValueChange = viewModel::updateAmountUsdc,
                label = { Text(stringResource(R.string.governance_create_amount_label)) },
                placeholder = {
                    Text(
                        stringResource(
                            R.string.governance_create_amount_placeholder,
                            usdcNumber(AMOUNT_PLACEHOLDER_STROOPS, minDecimals = 2),
                        ),
                    )
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                shape = RoundedCornerShape(12.dp),
                colors = fieldColors(),
                isError = state.amountUsdc.isNotEmpty() && !state.amountValid,
                supportingText = {
                    if (state.amountUsdc.isNotEmpty() && !state.amountValid) {
                        Text(stringResource(R.string.governance_create_amount_error), color = Color(0xFFB00020))
                    } else if (state.amountValid) {
                        Text(
                            stringResource(R.string.governance_create_amount_stroops, state.amountStroops),
                            color = RaizBlack.copy(alpha = 0.4f),
                        )
                    }
                },
            )

            // ── Beneficiario ───────────────────────────────────────────
            OutlinedTextField(
                value = state.recipient,
                onValueChange = viewModel::updateRecipient,
                label = { Text(stringResource(R.string.governance_create_recipient_label)) },
                placeholder = { Text(stringResource(R.string.governance_create_recipient_placeholder)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Characters,
                ),
                shape = RoundedCornerShape(12.dp),
                colors = fieldColors(),
                isError = state.recipient.isNotEmpty() && !state.recipientValid,
                supportingText = {
                    if (state.recipient.isNotEmpty() && !state.recipientValid) {
                        Text(
                            stringResource(R.string.governance_create_recipient_error),
                            color = Color(0xFFB00020),
                        )
                    }
                },
            )

            // ── Duración (slider 3-14 días) ────────────────────────────
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = pluralStringResource(
                        R.plurals.governance_create_duration,
                        state.durationDays,
                        state.durationDays,
                    ),
                    style = MaterialTheme.typography.labelLarge,
                    color = RaizBlack,
                )
                Slider(
                    value = state.durationDays.toFloat(),
                    onValueChange = { viewModel.updateDuration(it.toInt()) },
                    valueRange = MIN_DURATION_DAYS.toFloat()..MAX_DURATION_DAYS.toFloat(),
                    steps = 10, // 3,4,5,6,7,8,9,10,11,12,13,14 = 12 valores, 10 pasos
                    modifier = Modifier.fillMaxWidth(),
                    colors = SliderDefaults.colors(
                        thumbColor = RaizPurple,
                        activeTrackColor = RaizPurple,
                        inactiveTrackColor = RaizBlack.copy(alpha = 0.15f),
                    ),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        pluralStringResource(R.plurals.governance_create_days, MIN_DURATION_DAYS, MIN_DURATION_DAYS),
                        style = MaterialTheme.typography.bodySmall,
                        color = RaizBlack.copy(alpha = 0.4f),
                    )
                    Text(
                        pluralStringResource(R.plurals.governance_create_days, MAX_DURATION_DAYS, MAX_DURATION_DAYS),
                        style = MaterialTheme.typography.bodySmall,
                        color = RaizBlack.copy(alpha = 0.4f),
                    )
                }
            }

            // ── Error global ───────────────────────────────────────────
            val error = state.error
            if (error != null) {
                Text(
                    text = error.resolve(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color(0xFFB00020),
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            // ── CTA ────────────────────────────────────────────────────
            Button(
                // Pasamos el Activity al ViewModel para la rama passkey (WebAuthn).
                // En demo/clásico el parámetro se ignora.
                onClick = { viewModel.submit(context as? Activity) },
                enabled = state.canSubmit,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = RaizPurple,
                    contentColor = RaizWhite,
                    disabledContainerColor = RaizPurple.copy(alpha = 0.4f),
                    disabledContentColor = RaizWhite.copy(alpha = 0.7f),
                ),
                shape = RoundedCornerShape(14.dp),
            ) {
                if (state.submitting) {
                    CircularProgressIndicator(color = RaizWhite, strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
                } else {
                    Icon(Icons.Outlined.CheckCircle, contentDescription = null)
                    Spacer(modifier = Modifier.size(8.dp))
                    Text(stringResource(R.string.governance_create_submit), style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

@Composable
private fun SuccessContent(proposalId: Long?, onDone: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(96.dp)
                .clip(CircleShape)
                .background(RaizPurple.copy(alpha = 0.15f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Outlined.CheckCircle,
                contentDescription = null,
                tint = RaizPurple,
                modifier = Modifier.size(56.dp),
            )
        }
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = stringResource(R.string.governance_create_success_title),
            style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
            color = RaizBlack,
        )
        if (proposalId != null) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.governance_create_success_id, proposalId),
                style = MaterialTheme.typography.bodyMedium,
                color = RaizBlack.copy(alpha = 0.5f),
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.governance_create_success_body),
            style = MaterialTheme.typography.bodyMedium,
            color = RaizBlack.copy(alpha = 0.7f),
        )
        Spacer(modifier = Modifier.height(32.dp))
        Button(
            onClick = onDone,
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = RaizPurple,
                contentColor = RaizWhite,
            ),
            shape = RoundedCornerShape(14.dp),
        ) {
            Text(stringResource(R.string.governance_create_success_done), style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = RaizPurple,
    cursorColor = RaizPurple,
    focusedLabelColor = RaizPurple,
)
