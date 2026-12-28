package com.raiz.app.ui.components

import android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
import android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.lifecycle.Lifecycle
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.raiz.app.a11y.AppLanguage
import com.raiz.app.a11y.ScreenRule
import com.raiz.app.data.pocket.EnvelopeContainer
import com.raiz.app.data.pocket.Envelopes
import com.raiz.app.ui.qr.QrUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** El QR más denso de la app: 445 caracteres en 81 cuadros de lado. */
@RunWith(RobolectricTestRunner::class)
class EnvelopeQrTest {

    @get:Rule
    val screen = ScreenRule(AppLanguage.SPANISH)

    private val text = Envelopes.first.encode()

    /** [TM-PKT-130] */
    @Test
    fun `cada cuadro del QR ocupa los mismos pixeles, y se vuelve a leer`() {
        assertEquals(445, text.length)
        // El ancho de la tarjeta en un teléfono pequeño, en el moto g04 y en uno grande.
        for (width in listOf(480, 644, 966, 1_288)) {
            val qr = QrUtils.crisp(text, width)
            val side = 81 + 2 * 4
            assertEquals("$width: 81 cuadros y su borde", 0, qr.width % side)
            assertTrue("$width: lo mayor que quepa", qr.width <= width && qr.width + side > width)

            val pixels = IntArray(qr.width * qr.height).also { qr.getPixels(it, 0, qr.width, 0, 0, qr.width, qr.height) }
            val image = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(qr.width, qr.height, pixels)))
            val read = QRCodeReader().decode(image, mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE)))
            assertEquals("$width", text, read.text)
            assertEquals(Envelopes.first, EnvelopeContainer.decode(read.text))
        }
    }

    @Test
    fun `en un sitio donde no cabe, no se rompe`() {
        assertEquals(89, QrUtils.crisp(text, 10).width)
    }

    /** Si la pantalla se queda encendida, y cómo se le pide al teléfono que la ponga. */
    private fun held(view: View): Pair<Boolean, Int> = screen.compose.runOnIdle { view.keepScreenOn to screen.compose.activity.requestedOrientation }

    /** [TM-PKT-177] De lado, el QR no cabe entero en un teléfono y nadie lo puede leer. */
    @Test
    @Config(qualifiers = "w390dp-h844dp")
    fun `al enseñarse, el telefono ni se apaga ni se pone de lado`() {
        lateinit var view: View
        var showing by mutableStateOf(false)
        screen.show {
            view = LocalView.current
            HoldStill(showing)
        }
        assertEquals(false to SCREEN_ORIENTATION_UNSPECIFIED, held(view))
        showing = true
        assertEquals(true to SCREEN_ORIENTATION_PORTRAIT, held(view))
        showing = false
        assertEquals("al acabar se suelta", false to SCREEN_ORIENTATION_UNSPECIFIED, held(view))

        showing = true
        val activity = screen.compose.runOnIdle { screen.compose.activity }
        screen.compose.activityRule.scenario.recreate()
        assertEquals("al enderezarse, Android la cambia por otra: esta no la suelta", SCREEN_ORIENTATION_PORTRAIT, activity.requestedOrientation)
    }

    /** [TM-PKT-234] En un mostrador, encendida se come la batería. Y la app no se bloquea hasta que se apaga la pantalla. */
    @Test
    fun `la pantalla no se queda encendida para siempre`() {
        lateinit var view: View
        screen.show {
            view = LocalView.current
            HoldStill(showing = true)
        }
        fun after(millis: Long): Boolean {
            screen.compose.mainClock.advanceTimeBy(millis)
            return held(view).first
        }
        assertEquals("da tiempo a leer el QR", true, after(119_000))
        assertEquals(false, after(2_000))

        screen.compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED).moveToState(Lifecycle.State.RESUMED)
        assertEquals("al volver a mirarlo se cuenta otra vez", listOf(true, false), listOf(after(119_000), after(2_000)))
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp")
    fun `en una tableta cabe de lado, y no se toca`() {
        lateinit var view: View
        screen.show {
            view = LocalView.current
            HoldStill(showing = true)
        }
        assertEquals(true to SCREEN_ORIENTATION_UNSPECIFIED, held(view))
    }

    /** [TM-PKT-131] */
    @Test
    fun `TalkBack no lee los 445 caracteres`() {
        screen.show { EnvelopeQr(text, description = "Código QR de tu pago") }
        screen.compose.onNodeWithContentDescription("Código QR de tu pago").assertExists()
        val node = screen.compose.onNodeWithContentDescription("Código QR de tu pago").fetchSemanticsNode()
        assertTrue("el contenido no está en la descripción", text !in node.config.toString())
    }
}
