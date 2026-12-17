package com.raiz.app.ui.welcome

import android.app.Activity
import android.util.Log
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext

/**
 * Mientras la pantalla que lo llama está puesta, la ventana sale en negro en las capturas, en las
 * grabaciones y en la lista de apps recientes. Lo llevan las pantallas que enseñan o piden la frase
 * semilla: en el SOW 1, una grabación publicada dejó ver una (D-50).
 */
@Composable
internal fun SecureWindow() {
    val activity = LocalContext.current as? Activity
    DisposableEffect(activity) {
        if (activity == null) Log.e("RAIZ", "SecureWindow: contexto no es Activity; la frase semilla puede salir en una captura")
        activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
}
