package com.raiz.app.ui.theme

import android.content.res.Configuration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration

/**
 * MaterialTheme de RAÍZ.
 *
 * Mapeo paleta → Material 3 roles:
 *   - primary       = verde (CTA dominante, indicadores, bottom nav activo)
 *   - onPrimary     = blanco (texto sobre verde)
 *   - secondary     = púrpura (acentos)
 *   - tertiary      = amarillo (acento decorativo, sellos del passport,
 *                    chip de Turista — solo decorativo, no llamada a acción)
 *   - background    = #FAFAF7 (fondo de pantalla)
 *   - surface       = blanco (cards normales)
 *   - onSurface     = negro
 *
 * Para cards "negras" como la del Balance USDC, usar `RaizBlack` directamente
 * en lugar de un role del colorScheme — no choca con Material y es explícito.
 *
 * Solo light scheme. El diseño aprobado no contempla dark mode para el MVP.
 *
 * NOTA: el setup de edge-to-edge (status bar translúcida) se hace en
 * MainActivity.onCreate() vía [drawBehindSystemBars] ANTES de `setContent`,
 * que es el patrón canónico de Activity en Compose.
 */
private val RaizLightColorScheme = lightColorScheme(
    primary = RaizGreen,
    onPrimary = RaizWhite,
    secondary = RaizPurple,
    onSecondary = RaizWhite,
    tertiary = RaizYellow,
    onTertiary = RaizBlack,
    background = RaizBackground,
    onBackground = RaizBlack,
    surface = RaizWhite,
    onSurface = RaizBlack,
    error = RaizError,
    onError = RaizWhite,
    outline = RaizGrayLight,
)

@Composable
fun RaizTheme(content: @Composable () -> Unit) {
    // También para quien pregunte si el teléfono está en modo oscuro, como el panel del mapa, que pinta así las barras de su ventana.
    val phone = LocalConfiguration.current
    val light = remember(phone) {
        Configuration(phone).apply { uiMode = uiMode and Configuration.UI_MODE_NIGHT_MASK.inv() or Configuration.UI_MODE_NIGHT_NO }
    }
    CompositionLocalProvider(LocalConfiguration provides light) {
        MaterialTheme(
            colorScheme = RaizLightColorScheme,
            typography = RaizTypography,
            content = content,
        )
    }
}
