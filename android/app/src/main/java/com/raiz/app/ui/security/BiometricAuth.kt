package com.raiz.app.ui.security

import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

/** Pide la huella, el rostro o el PIN del teléfono, y solo si se da hace lo que se le pasa. */
fun interface DeviceConfirm {
    operator fun invoke(title: String, subtitle: String, onSuccess: () -> Unit)
}

/** Con el aviso de Android ([biometricConfirm]), encima de la pantalla que la pide. */
@Composable
fun rememberDeviceConfirm(): DeviceConfirm {
    val activity = LocalContext.current as? FragmentActivity
    return remember(activity) { DeviceConfirm { title, subtitle, onSuccess -> biometricConfirm(activity, title, subtitle, onSuccess) } }
}

/**
 * Pide autenticación biométrica/PIN del dispositivo antes de una acción
 * sensible (p. ej. confirmar un pago / firmar una tx).
 *
 * Usa el subsistema del SO (`BiometricPrompt` con huella/rostro o credencial
 * del dispositivo). `onSuccess` solo se ejecuta si la persona se identifica: sin
 * `FragmentActivity` no hay dónde preguntar, y la acción no sigue. El llamador
 * decide CUÁNDO exigirlo: si el lock está activo, que ya mira si el dispositivo
 * puede autenticar.
 */
fun biometricConfirm(
    activity: FragmentActivity?,
    title: String,
    subtitle: String,
    onSuccess: () -> Unit,
) {
    if (activity == null) return
    val executor = ContextCompat.getMainExecutor(activity)
    val prompt = BiometricPrompt(
        activity,
        executor,
        object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                onSuccess()
            }
            // En error/cancelación no se ejecuta onSuccess: la acción no procede.
        },
    )
    val info = BiometricPrompt.PromptInfo.Builder()
        .setTitle(title)
        .setSubtitle(subtitle)
        .setAllowedAuthenticators(BIOMETRIC_STRONG or DEVICE_CREDENTIAL)
        .build()
    prompt.authenticate(info)
}
