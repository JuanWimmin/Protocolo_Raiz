package com.raiz.app.data.security

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Hasta Android 10, la huella, el rostro o el PIN los pide la pantalla del PIN del teléfono, y vale lo que valga en ella: el aviso de Android
 * no admite en la 9 y la 10 un biométrico fuerte junto al PIN. Desde Android 11, el aviso.
 */
internal fun usesPinScreen(android: Int): Boolean = android <= Build.VERSION_CODES.Q

/** Esa pantalla, para abrirla y esperar su respuesta. Si el teléfono no tiene PIN, no hay ninguna. */
@Suppress("DEPRECATION") // La sustituye el aviso de Android, desde la versión 11.
internal fun pinScreenIntent(context: Context, title: String, subtitle: String): Intent? =
    context.getSystemService(KeyguardManager::class.java).createConfirmDeviceCredentialIntent(title, subtitle)

/** Lo que vale en el aviso: un biométrico fuerte o el PIN del teléfono. */
internal const val ACCEPTED_UNLOCKS = BIOMETRIC_STRONG or DEVICE_CREDENTIAL

/**
 * Bloqueo de la app con **biométrico + credencial del dispositivo** (PIN/patrón).
 *
 * Usa el subsistema del SO (`biometricConfirm`, que necesita un
 * LockActivity). Aquí solo guardamos la preferencia y exponemos si el
 * dispositivo puede autenticar. NO guardamos un PIN propio:
 * el factor de respaldo es el del sistema (lo más seguro y lo que pide
 * "ambos por capas").
 *
 * Es **opt-in** (default OFF) para no estorbar el demo ni la automatización;
 * en un build de producción debería venir ON. El toggle vive en Perfil, y para
 * apagarlo hay que identificarse.
 */
@Singleton
class AppLock @Inject constructor(
    @ApplicationContext private val appContext: Context,
) {
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * ¿El dispositivo puede autenticar (huella/rostro o PIN/patrón/contraseña)? Mira lo mismo que después se pide: si no, el bloqueo se
     * podría encender sin tener con qué abrir la app.
     *
     * @param android La versión del teléfono. Solo la cambian los tests.
     */
    fun canAuthenticate(android: Int = Build.VERSION.SDK_INT): Boolean =
        if (usesPinScreen(android)) appContext.getSystemService(KeyguardManager::class.java).isDeviceSecure
        else BiometricManager.from(appContext).canAuthenticate(ACCEPTED_UNLOCKS) == BiometricManager.BIOMETRIC_SUCCESS

    /** ¿El usuario activó el bloqueo? */
    var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_ENABLED, value).apply()

    /** El bloqueo aplica solo si está activado Y el dispositivo puede autenticar. */
    fun isActive(): Boolean = enabled && canAuthenticate()

    private companion object {
        const val PREFS = "raiz_app_lock"
        const val KEY_ENABLED = "enabled"
    }
}
