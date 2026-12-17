package com.raiz.app.ui.invite

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.HowToVote
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.raiz.app.R
import com.raiz.app.ui.i18n.resolve
import com.raiz.app.ui.theme.RaizBlack
import com.raiz.app.ui.theme.RaizError
import com.raiz.app.ui.theme.RaizGreen
import com.raiz.app.ui.theme.RaizPurple
import com.raiz.app.ui.theme.RaizWhite
import com.raiz.app.ui.util.busyLabel

/**
 * El canje del código de invitación: la persona escribe el código que le dieron y recibe la
 * credencial de residente del territorio de la invitación. Se abre desde Propuestas.
 *
 * Con el canje hecho, volver (la flecha o el botón del sistema) es lo mismo que "Ver propuestas":
 * la pantalla de propuestas de antes todavía cree que la persona no es residente.
 *
 * @param onBack Vuelve a Propuestas sin canjear.
 * @param onDone Canje hecho: el caller abre Propuestas de nuevo, para que se vuelva a cargar.
 */
@Composable
fun RedeemInviteScreen(
    onBack: () -> Unit,
    onDone: () -> Unit,
    viewModel: RedeemInviteViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsState()
    val redeemed = state.phase is RedeemPhase.Redeemed
    BackHandler(enabled = redeemed, onBack = onDone)
    // Si se saliera mientras se canjea, el código se gastaría sin que la app guardara que ya es residente.
    BackHandler(enabled = state.phase == RedeemPhase.Redeeming) {}
    RedeemInviteContent(
        state = state,
        onTyped = viewModel::onTyped,
        onRedeem = { viewModel.redeem() },
        onBack = if (redeemed) onDone else onBack,
        onDone = onDone,
    )
}

/**
 * La pantalla sin ViewModel: lo que muestra sale de [state].
 *
 * El código se escribe en un campo cuyo valor vive solo en el estado del ViewModel (nada de
 * `rememberSaveable`: el código es un secreto al portador y no va al estado guardado). El teclado se
 * pide como de contraseña para que no aprenda ni sugiera el código; la app no lo copia nunca.
 */
@Composable
fun RedeemInviteContent(
    state: RedeemInviteUiState,
    onTyped: (String) -> Unit,
    onRedeem: () -> Unit,
    onBack: () -> Unit,
    onDone: () -> Unit,
) {
    Scaffold(containerColor = MaterialTheme.colorScheme.background) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 20.dp, vertical = 12.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // ── Cabecera ───────────────────────────────────────────────────
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack, enabled = state.phase != RedeemPhase.Redeeming) {
                    Icon(Icons.Outlined.ArrowBack, contentDescription = stringResource(R.string.common_back), tint = RaizBlack)
                }
                Text(
                    stringResource(R.string.invite_redeem_title),
                    style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                    color = RaizBlack,
                )
            }

            when (val phase = state.phase) {
                is RedeemPhase.Redeemed -> RedeemedContent(phase, onDone)
                else -> CodeForm(state, redeeming = phase == RedeemPhase.Redeeming, onTyped = onTyped, onRedeem = onRedeem)
            }
        }
    }
}

@Composable
private fun CodeForm(
    state: RedeemInviteUiState,
    redeeming: Boolean,
    onTyped: (String) -> Unit,
    onRedeem: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val submit = {
        focusManager.clearFocus()
        onRedeem()
    }

    Text(
        text = stringResource(R.string.invite_redeem_intro),
        style = MaterialTheme.typography.bodyMedium,
        color = RaizBlack.copy(alpha = 0.7f),
    )

    OutlinedTextField(
        value = state.typed,
        onValueChange = onTyped,
        label = { Text(stringResource(R.string.invite_redeem_code_label)) },
        placeholder = {
            Text(
                stringResource(R.string.invite_redeem_code_placeholder),
                style = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                color = RaizBlack.copy(alpha = 0.35f),
            )
        },
        singleLine = true,
        enabled = !redeeming,
        isError = state.error != null,
        textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.Characters,
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Password,
            imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(onDone = { submit() }),
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        // Como los campos de una propuesta nueva (CreateProposalScreen): el canje es de gobernanza.
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = RaizPurple,
            cursorColor = RaizPurple,
            focusedLabelColor = RaizPurple,
        ),
    )

    // Lo escrito, normalizado y en cuatro grupos de cinco: como lo leerá el relayer.
    val grouped = state.grouped
    if (!grouped.isNullOrEmpty()) {
        Text(
            text = stringResource(R.string.invite_redeem_code_preview, grouped),
            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
            color = RaizBlack,
        )
    }

    Text(
        text = stringResource(R.string.invite_redeem_secret_note),
        style = MaterialTheme.typography.bodySmall,
        color = RaizBlack.copy(alpha = 0.6f),
    )

    state.error?.let { error ->
        Text(
            text = error.resolve(),
            style = MaterialTheme.typography.bodyMedium,
            color = RaizError,
        )
    }

    // Relayer no configurado (local.properties incompleto): el botón no hace nada que valga.
    if (!state.relayerConfigured) {
        Text(
            text = stringResource(R.string.common_relayer_missing),
            style = MaterialTheme.typography.bodyMedium,
            color = RaizError,
        )
    }

    Button(
        onClick = submit,
        enabled = !redeeming && state.relayerConfigured,
        modifier = Modifier
            .fillMaxWidth()
            .height(54.dp)
            .busyLabel(redeeming, stringResource(R.string.invite_redeem_submit)),
        colors = ButtonDefaults.buttonColors(
            containerColor = RaizPurple,
            contentColor = RaizWhite,
            disabledContainerColor = RaizPurple.copy(alpha = 0.4f),
            disabledContentColor = RaizWhite.copy(alpha = 0.7f),
        ),
        shape = RoundedCornerShape(14.dp),
    ) {
        if (redeeming) {
            CircularProgressIndicator(color = RaizWhite, strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
        } else {
            Icon(Icons.Outlined.HowToVote, contentDescription = null)
            Spacer(modifier = Modifier.size(8.dp))
            Text(
                text = stringResource(
                    if (state.error != null && state.retryable) R.string.invite_redeem_retry else R.string.invite_redeem_submit,
                ),
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
    if (redeeming) {
        Text(
            text = stringResource(R.string.invite_redeem_sending),
            style = MaterialTheme.typography.bodySmall,
            color = RaizBlack.copy(alpha = 0.6f),
        )
    }
}

/** Canje hecho: la persona ya es residente. */
@Composable
private fun RedeemedContent(phase: RedeemPhase.Redeemed, onDone: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 24.dp),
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
            text = stringResource(R.string.invite_redeem_done_title),
            style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
            color = RaizBlack,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.invite_redeem_done_body),
            style = MaterialTheme.typography.bodyMedium,
            color = RaizBlack.copy(alpha = 0.7f),
        )
        val onChain = when (phase.onChain) {
            CredentialOnChain.CONFIRMED -> R.string.invite_redeem_done_confirmed
            CredentialOnChain.PENDING -> R.string.invite_redeem_done_pending
            CredentialOnChain.NOT_CHECKED -> null
        }
        if (onChain != null) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = stringResource(onChain),
                style = MaterialTheme.typography.bodySmall,
                color = if (phase.onChain == CredentialOnChain.CONFIRMED) RaizGreen else RaizBlack.copy(alpha = 0.6f),
            )
        }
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
            Text(stringResource(R.string.invite_redeem_done_proposals), style = MaterialTheme.typography.labelLarge)
        }
    }
}
