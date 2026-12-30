package com.raiz.app.ui.theme

import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge

/** El velo que ya ponía Android detrás de los botones. Solo se ve en Android 8 y 9: después lo decide el sistema. */
private val NAVIGATION_VEIL = Color.argb(230, 255, 255, 255)

/**
 * La app se dibuja también detrás de las barras del sistema, y la hora, la batería y los botones van siempre en oscuro. Android los pone en blanco
 * si el teléfono está en modo oscuro, y la app solo tiene tema claro: no se verían. Con `auto`, y no con `light`, Android sigue poniendo su velo
 * detrás de los tres botones.
 */
internal fun ComponentActivity.drawBehindSystemBars() = enableEdgeToEdge(
    statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { false },
    navigationBarStyle = SystemBarStyle.auto(NAVIGATION_VEIL, NAVIGATION_VEIL) { false },
)
