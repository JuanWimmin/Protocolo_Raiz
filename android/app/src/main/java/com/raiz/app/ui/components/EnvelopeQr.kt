package com.raiz.app.ui.components

import android.app.Activity
import android.content.pm.ActivityInfo
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.raiz.app.ui.qr.QrUtils
import com.raiz.app.ui.theme.RaizWhite
import kotlinx.coroutines.delay

/** El QR de un pago sin señal, tan grande como quepa. [description] es lo que dice un lector de pantalla en lugar de [content]. */
@Composable
fun EnvelopeQr(content: String, description: String, modifier: Modifier = Modifier) {
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(RaizWhite)
            .padding(14.dp),
        contentAlignment = Alignment.Center,
    ) {
        val density = LocalDensity.current
        val maxPx = with(density) { minOf(maxWidth, MAX_SIZE).roundToPx() }
        val bitmap = remember(content, maxPx) { QrUtils.crisp(content, maxPx) }
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = description,
            modifier = Modifier.size(with(density) { bitmap.width.toDp() }),
            filterQuality = FilterQuality.None,
        )
    }
}

/**
 * Al enseñar un QR que otro tiene que leer, la pantalla no se apaga en dos minutos. Siempre encendida se comería la batería, y la app
 * no se bloquearía. Tampoco se pone de lado, salvo en una tableta: en un teléfono tumbado el QR no cabe entero.
 */
@Composable
fun HoldStill(showing: Boolean) {
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(view, lifecycle, showing) {
        if (!showing) return@LaunchedEffect
        // Al volver a la pantalla se cuenta otra vez.
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            try {
                view.keepScreenOn = true
                delay(AWAKE_MILLIS)
            } finally {
                view.keepScreenOn = false
            }
        }
    }

    val activity = LocalContext.current as? Activity
    val upright = showing && LocalConfiguration.current.smallestScreenWidthDp < TABLET_DP
    DisposableEffect(activity, upright) {
        activity?.requestedOrientation =
            if (upright) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        onDispose {
            // Al enderezarse, Android cambia esta Activity por otra. Si se soltara aquí, la nueva se volvería a tumbar.
            if (activity?.isChangingConfigurations == false) activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
}

private val MAX_SIZE = 322.dp
private const val AWAKE_MILLIS = 2 * 60 * 1_000L

/** Desde aquí, el lado corto da para el QR y sus textos. */
private const val TABLET_DP = 600
