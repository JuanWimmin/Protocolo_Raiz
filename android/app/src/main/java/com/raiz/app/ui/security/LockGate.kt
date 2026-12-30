package com.raiz.app.ui.security

import android.os.Build
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.raiz.app.ui.theme.RaizBackground

/**
 * La app y, mientras esté bloqueada, la pantalla de bloqueo encima.
 *
 * Bloquear tapa la app, no la quita. Si se quitara, al volver del escáner, de la web del depósito o de otra app se perderían la
 * pantalla abierta y lo que traía: con el bloqueo activado, "Escanear y pagar" no llegaba nunca al pago. Solo en un arranque
 * bloqueado la app espera a que se desbloquee ([LockState.opened]) para empezar.
 *
 * La pantalla de bloqueo es una ventana propia, porque los diálogos y las hojas de la app también lo son y quedarían encima.
 *
 * @param onUnlock Pide la huella. Se llama solo ([LockState.asks]) y con el botón.
 * @param onLeave El botón Atrás con la app bloqueada.
 * @param android La versión del teléfono. Solo la cambian los tests.
 */
@Composable
internal fun LockGate(
    lock: LockState,
    onUnlock: () -> Unit,
    onLeave: () -> Unit,
    android: Int = Build.VERSION.SDK_INT,
    app: @Composable () -> Unit,
) {
    if (lock.opened) app()
    if (!lock.locked) return

    // Mientras se abre la ventana, tapa la app y no deja tocarla. Los diálogos de la app no los tapa: están en otra ventana.
    Surface(modifier = Modifier.fillMaxSize(), color = RaizBackground) {}
    // La pantalla de bloqueo se abre al irse, y al volver ya está puesta. Hasta Android 9 solo está abierta mientras la app se ve: al irse, Android
    // retira las ventanas, y si una se está empezando a dibujar, se cierra la app entera. A cambio, al volver se puede ver un momento un diálogo.
    if (android < Build.VERSION_CODES.Q && !lock.visible) return
    Dialog(
        onDismissRequest = onLeave,
        properties = DialogProperties(
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect {
            window?.setDimAmount(0f)
            // La hora y los botones del sistema, en oscuro: el fondo es claro.
            window?.let { WindowCompat.getInsetsController(it, it.decorView) }?.run {
                isAppearanceLightStatusBars = true
                isAppearanceLightNavigationBars = true
            }
        }
        LockScreen(onUnlock = onUnlock)

        // Solo cuando ya se puede tocar. Se bloquea al irse, y Compose compone también entonces: pedida ahí, no saldría. Y pedida nada más
        // volver, Android puede no contar aún con que la app esté delante, y descartarla. El 11, además, sin decirlo: el botón no haría nada.
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        val asks = lock.asks && LocalWindowInfo.current.isWindowFocused
        LaunchedEffect(lifecycle, asks) { if (asks) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { onUnlock() } }
    }
}
