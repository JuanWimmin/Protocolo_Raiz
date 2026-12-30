package com.raiz.app.ui.security

import androidx.biometric.BiometricPrompt
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.raiz.app.data.security.ACCEPTED_UNLOCKS
import com.raiz.app.data.security.pinScreenIntent
import com.raiz.app.data.security.usesPinScreen

/** Pide la huella, el rostro o el PIN del teléfono, y solo si se da hace lo que se le pasa. */
fun interface DeviceConfirm {
    operator fun invoke(title: String, subtitle: String, onSuccess: () -> Unit)
}

/** Con el aviso o la pantalla de Android ([biometricConfirm]), encima de la pantalla que la pide. */
@Composable
fun rememberDeviceConfirm(): DeviceConfirm {
    val activity = LocalContext.current as? LockActivity
    return remember(activity) { DeviceConfirm { title, subtitle, onSuccess -> biometricConfirm(activity, title, subtitle, onSuccess) } }
}

/**
 * Pide la huella, el rostro o el PIN del teléfono, para abrir la app o antes de
 * una acción sensible (p. ej. confirmar un pago). `onSuccess` solo se ejecuta si
 * la persona se identifica: sin `LockActivity` no hay dónde preguntar, y la
 * acción no sigue. El llamador decide CUÁNDO exigirlo: si el bloqueo está
 * activo, que ya mira si el teléfono puede pedirlo.
 *
 * Desde Android 11 es un aviso del sistema, encima de la app. Antes, la pantalla
 * del PIN del teléfono, que también acepta la huella ([usesPinScreen]).
 */
fun biometricConfirm(
    activity: LockActivity?,
    title: String,
    subtitle: String,
    onSuccess: () -> Unit,
) {
    // Con la app detrás no se pregunta: Android no enseñaría el aviso, o sacaría la pantalla del PIN encima de otra app.
    if (activity == null || activity.supportFragmentManager.isStateSaved || activity.lock.waiting) return
    activity.lock.ask(onSuccess)
    if (usesPinScreen(activity.android)) activity.openPinScreen(title, subtitle) else activity.showPrompt(title, subtitle)
}

private fun LockActivity.openPinScreen(title: String, subtitle: String) {
    val screen = pinScreenIntent(this, title, subtitle)
    if (screen == null) lock.refuse() else pinScreen.launch(screen)
}

private fun LockActivity.showPrompt(title: String, subtitle: String) {
    val info = BiometricPrompt.PromptInfo.Builder()
        .setTitle(title)
        .setSubtitle(subtitle)
        .setAllowedAuthenticators(ACCEPTED_UNLOCKS)
        .build()
    BiometricPrompt(this, ContextCompat.getMainExecutor(this), PromptAnswer(lock)).authenticate(info)
}

/** Lo que contesta el aviso de Android. Una huella que no vale no es una respuesta: el aviso sigue ahí. */
private class PromptAnswer(private val lock: LockState) : BiometricPrompt.AuthenticationCallback() {
    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = lock.unlock()

    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) = lock.refuse()
}
