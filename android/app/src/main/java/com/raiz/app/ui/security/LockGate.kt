package com.raiz.app.ui.security

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.raiz.app.ui.theme.RaizBackground

/**
 * La app y, mientras esté bloqueada, la pantalla de bloqueo encima.
 *
 * Bloquear tapa la app, no la quita. Si se quitara, al volver del escáner, de la web del depósito o de otra app se perderían la
 * pantalla abierta y lo que traía: con el bloqueo activado, "Escanear y pagar" no llegaba nunca al pago. Solo en un arranque
 * bloqueado la app espera a que se desbloquee ([opened]) para empezar.
 *
 * La pantalla de bloqueo es una ventana propia, porque los diálogos y las hojas de la app también lo son y quedarían encima.
 *
 * @param onLeave El botón Atrás con la app bloqueada.
 */
@Composable
internal fun LockGate(
    opened: Boolean,
    locked: Boolean,
    onUnlock: () -> Unit,
    onLeave: () -> Unit,
    app: @Composable () -> Unit,
) {
    if (opened) app()
    if (!locked) return

    // Tapa la app desde el primer momento, mientras se abre la ventana.
    Box(modifier = Modifier.fillMaxSize().background(RaizBackground))
    Dialog(
        onDismissRequest = onLeave,
        properties = DialogProperties(
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect { window?.setDimAmount(0f) }
        LockScreen(onUnlock = onUnlock)
        LaunchedEffect(Unit) { onUnlock() }
    }
}
