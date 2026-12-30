package com.raiz.app.ui.qr

import android.app.Activity
import androidx.compose.ui.res.stringResource
import com.google.zxing.client.android.Intents
import com.raiz.app.R
import com.raiz.app.a11y.AppLanguage
import com.raiz.app.a11y.ScreenRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.ParameterizedRobolectricTestRunner.Parameters
import org.robolectric.Shadows.shadowOf

/** Con qué se abre la cámara. Leer el QR es cosa de la biblioteca. */
@RunWith(ParameterizedRobolectricTestRunner::class)
class QrScannerTest(private val language: AppLanguage) {

    @get:Rule
    val screen = ScreenRule(language)

    /** [TM-PKT-238] Si no, la cámara se cierra sola y nadie sabe por qué. Quien cobra sin señal no tiene otra forma de leer el pago. */
    @Test
    fun `si no hay permiso para la camara, se dice como darlo`() {
        lateinit var scan: () -> Unit
        var title = ""
        screen.show {
            scan = rememberQrScanner("QR") {}
            title = stringResource(R.string.zxing_app_name)
        }
        screen.compose.runOnUiThread { scan() }
        val asked = shadowOf(screen.compose.activity).nextStartedActivity
        assertTrue(asked.getBooleanExtra(Intents.Scan.SHOW_MISSING_CAMERA_PERMISSION_DIALOG, false))
        val expected = when (language) {
            AppLanguage.SPANISH -> "RAÍZ necesita la cámara para leer el QR. Dale permiso en los ajustes del teléfono, en los permisos de la app."
            AppLanguage.ENGLISH -> "RAÍZ needs the camera to read the QR. Allow it in the phone's settings, under the app's permissions."
        }
        assertEquals(expected, asked.getStringExtra(Intents.Scan.MISSING_CAMERA_PERMISSION_DIALOG_MESSAGE))
        assertEquals("el título de ese aviso lo pone la biblioteca", "RAÍZ", title)
    }

    /** Con dos, al leer el QR aparecería la otra cámara, y habría que leerlo otra vez. */
    @Test
    fun `dos toques abren una sola camara, y cerrada se puede abrir otra vez`() {
        lateinit var scan: () -> Unit
        screen.show { scan = rememberQrScanner("QR") {} }
        val activity = shadowOf(screen.compose.activity)
        screen.compose.runOnUiThread { repeat(2) { scan() } }
        val camera = activity.nextStartedActivityForResult
        assertNotNull("se abre", camera)
        assertNull("una sola", activity.nextStartedActivityForResult)

        screen.compose.runOnUiThread { activity.receiveResult(camera.intent, Activity.RESULT_CANCELED, null) }
        screen.compose.runOnUiThread { scan() }
        assertNotNull("otra vez", activity.nextStartedActivityForResult)
    }

    companion object {
        @JvmStatic
        @Parameters(name = "{0}")
        fun languages(): List<Array<Any>> = AppLanguage.entries.map { arrayOf(it) }
    }
}
