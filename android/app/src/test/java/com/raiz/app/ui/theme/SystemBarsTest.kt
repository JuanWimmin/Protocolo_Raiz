package com.raiz.app.ui.theme

import android.content.res.Configuration
import android.content.res.Configuration.UI_MODE_NIGHT_NO
import android.content.res.Configuration.UI_MODE_NIGHT_YES
import android.content.res.Configuration.UI_MODE_TYPE_NORMAL
import android.os.Looper
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.core.view.WindowCompat
import java.io.File
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowDialog

/** La app solo tiene tema claro. En modo oscuro, Android pinta la hora, la batería y los botones en blanco, y sobre ese fondo no se ven. */
@RunWith(RobolectricTestRunner::class)
class SystemBarsTest {

    @Test
    fun `la hora y los botones del sistema van en oscuro`() = assertEquals(DARK_ICONS, iconsWith("+notnight"))

    @Test
    fun `también con el teléfono en modo oscuro`() = assertEquals(DARK_ICONS, iconsWith("+night"))

    @Test
    fun `si algo pasa por detrás de los botones, Android los separa con su velo`() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).create().get()
        activity.window.isNavigationBarContrastEnforced = false
        activity.drawBehindSystemBars()
        assertTrue(activity.window.isNavigationBarContrastEnforced)
    }

    /** El panel del mapa se abre en otra ventana, y sus barras las pinta la librería según el modo del teléfono. */
    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun `el panel que se abre desde abajo también las pone en oscuro`() {
        RuntimeEnvironment.setQualifiers("+night")
        Robolectric.buildActivity(ComponentActivity::class.java).setup().get().setContent {
            RaizTheme { ModalBottomSheet(onDismissRequest = {}) { Text("panel") } }
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(DARK_ICONS, icons(ShadowDialog.getLatestDialog().window!!))
    }

    @Test
    fun `del teléfono solo cambia el modo, y lo demás llega como venga`() {
        val dark = Configuration().apply { setToDefaults(); setLocale(Locale("es")); uiMode = UI_MODE_TYPE_NORMAL or UI_MODE_NIGHT_YES; screenWidthDp = 411 }
        var phone by mutableStateOf(Configuration(dark))
        lateinit var seen: Configuration
        Robolectric.buildActivity(ComponentActivity::class.java).setup().get().setContent {
            CompositionLocalProvider(LocalConfiguration provides phone) { RaizTheme { seen = LocalConfiguration.current } }
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(Configuration(dark).apply { uiMode = UI_MODE_TYPE_NORMAL or UI_MODE_NIGHT_NO }, seen)
        assertEquals("lo que dice el teléfono no se toca", dark, phone)

        phone = Configuration(dark).apply { screenWidthDp = 820 }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(820, seen.screenWidthDp)
    }

    @Test
    fun `la pantalla principal las pinta así`() {
        val onCreate = File("src/main/java/com/raiz/app/MainActivity.kt").readText().substringAfter("override fun onCreate(").substringBefore("setContent {")
        assertTrue("drawBehindSystemBars()" in onCreate)
        assertTrue("enableEdgeToEdge(" !in onCreate)
    }

    private fun iconsWith(phone: String): Pair<Boolean, Boolean> {
        RuntimeEnvironment.setQualifiers(phone)
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).create().get()
        activity.drawBehindSystemBars()
        return icons(activity.window)
    }

    private fun icons(window: Window) =
        WindowCompat.getInsetsController(window, window.decorView).run { isAppearanceLightStatusBars to isAppearanceLightNavigationBars }

    private companion object {
        /** Android lo dice al revés: barras claras son iconos oscuros. */
        val DARK_ICONS = true to true
    }
}
