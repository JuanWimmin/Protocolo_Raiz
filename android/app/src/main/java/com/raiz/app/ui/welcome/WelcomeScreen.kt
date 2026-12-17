package com.raiz.app.ui.welcome

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Eco
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.raiz.app.R
import com.raiz.app.ui.theme.RaizBlack
import com.raiz.app.ui.theme.RaizGreen
import com.raiz.app.ui.theme.RaizWhite
import com.raiz.app.ui.theme.RaizYellow

/** Las marcas de esta pantalla para las pruebas automáticas; no se muestran. */
internal object WelcomeTags {
    /** La de la pantalla entera: `scripts/smoke_emulator.sh` la busca con este nombre. */
    const val SCREEN = "raiz-welcome"
}

/**
 * Pantalla de entrada cuando no hay wallet guardada en el dispositivo.
 *
 * Dos flujos principales:
 *   1. "Crear cuenta"   → [CrearCuentaScreen]: elige método de protección (passkey vs. seed).
 *   2. "Iniciar sesión" → [IniciarSesionScreen]: passkey existente o importar seed.
 *
 * Acceso secundario:
 *   - "Ver transparencia del barrio": Dashboard público accesible sin login.
 *
 * @param onSignIn          Usuario ya tiene cuenta → IniciarSesionScreen.
 * @param onCreateAccount   Usuario nuevo         → CrearCuentaScreen.
 * @param onSeeDashboard    Navega al Dashboard de transparencia pública.
 */
@OptIn(ExperimentalComposeUiApi::class) // testTagsAsResourceId
@Composable
fun WelcomeScreen(
    onSignIn: () -> Unit,
    onCreateAccount: () -> Unit,
    onSeeDashboard: () -> Unit = {},
) {
    // La marca de esta pantalla para la prueba de humo de verify-apk (plan del SOW 2, 9.2): el
    // emulador la encuentra como resource-id con uiautomator, sin depender del idioma ni de los
    // textos. No cambia nada de lo que se ve.
    Scaffold(
        modifier = Modifier.semantics { testTagsAsResourceId = true },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        Column(
            modifier = Modifier
                .testTag(WelcomeTags.SCREEN)
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 24.dp, vertical = 32.dp),
        ) {
            // Branding RAÍZ
            Header()

            Spacer(modifier = Modifier.height(12.dp))

            Text(
                text = stringResource(R.string.welcome_start_intro),
                style = MaterialTheme.typography.bodyMedium,
                color = RaizBlack.copy(alpha = 0.6f),
            )

            Spacer(modifier = Modifier.height(40.dp))

            // CTA principal: usuario nuevo crea su cuenta
            Button(
                onClick = onCreateAccount,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = RaizYellow,
                    contentColor = RaizBlack,
                ),
            ) {
                Text(
                    text = stringResource(R.string.welcome_start_create_account),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            // CTA secundario: usuario ya registrado vuelve a entrar
            OutlinedButton(
                onClick = onSignIn,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp),
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.5.dp, RaizBlack.copy(alpha = 0.25f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = RaizBlack),
            ) {
                Text(
                    text = stringResource(R.string.welcome_start_sign_in),
                    style = MaterialTheme.typography.labelLarge,
                )
            }

            Spacer(modifier = Modifier.weight(1f))

            // Rótulo de la versión (plan 10.4): a la vista antes de crear una wallet.
            Text(
                text = stringResource(R.string.welcome_start_testnet_notice),
                style = MaterialTheme.typography.labelLarge,
                color = RaizBlack,
            )

            Spacer(modifier = Modifier.height(12.dp))

            // Enlace público — no requiere wallet
            Text(
                text = stringResource(R.string.welcome_start_transparency),
                style = MaterialTheme.typography.labelLarge,
                color = RaizGreen,
                modifier = Modifier.pointerInput(Unit) {
                    detectTapGestures(onTap = { onSeeDashboard() })
                },
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = stringResource(R.string.welcome_start_seed_note),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 11.sp),
                color = RaizBlack.copy(alpha = 0.4f),
            )
        }
    }
}

// ── Branding header ────────────────────────────────────────────────────────────

@Composable
private fun Header() {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(CircleShape)
                .background(RaizGreen),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Outlined.Eco,
                contentDescription = null,
                tint = RaizWhite,
            )
        }
        Spacer(modifier = Modifier.size(14.dp))
        Column {
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.displayLarge.copy(
                    fontSize = 36.sp,
                    fontWeight = FontWeight.Bold,
                ),
                color = RaizBlack,
            )
            Text(
                text = stringResource(R.string.common_tagline),
                style = MaterialTheme.typography.bodyMedium,
                color = RaizBlack.copy(alpha = 0.7f),
            )
        }
    }
}
