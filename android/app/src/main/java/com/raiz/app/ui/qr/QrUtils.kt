package com.raiz.app.ui.qr

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder

/**
 * Genera un Bitmap con el código QR del contenido dado.
 *
 * Para RAÍZ, el contenido típico es una Stellar address (`G...` cuenta o
 * `C...` contrato). El escáner reconoce cualquier string; en la pantalla de
 * PayScreen filtramos: si comienza con G/C y mide 56 chars, lo aceptamos
 * como merchant destination.
 *
 * Pintamos blanco/negro estricto — el escáner tiene mejor detección con
 * alto contraste.
 */
object QrUtils {

    fun generate(content: String, sizePx: Int = 640): Bitmap {
        val hints = mapOf(
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            EncodeHintType.MARGIN to 1,
            EncodeHintType.CHARACTER_SET to Charsets.UTF_8.name(),
        )
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val bmp = Bitmap.createBitmap(matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
        for (x in 0 until matrix.width) {
            for (y in 0 until matrix.height) {
                bmp.setPixel(x, y, if (matrix.get(x, y)) Color.BLACK else Color.WHITE)
            }
        }
        return bmp
    }

    /**
     * Para un contenido largo, como el de un pago sin señal: cada cuadro ocupa el mismo número entero de píxeles, el mayor que
     * quepa en [maxPx]. Hay que pintarlo a su tamaño, sin estirarlo: con tantos cuadros, medio píxel de más en algunos basta
     * para que una cámara no lo lea.
     */
    fun crisp(content: String, maxPx: Int): Bitmap {
        val modules = Encoder.encode(content, ErrorCorrectionLevel.M).matrix
        val count = modules.width + 2 * QUIET_ZONE
        val scale = (maxPx / count).coerceAtLeast(1)
        val side = count * scale
        val pixels = IntArray(side * side) { i ->
            val x = i % side / scale - QUIET_ZONE
            val y = i / side / scale - QUIET_ZONE
            val dark = x in 0 until modules.width && y in 0 until modules.height && modules.get(x, y).toInt() == 1
            if (dark) Color.BLACK else Color.WHITE
        }
        return Bitmap.createBitmap(pixels, side, side, Bitmap.Config.ARGB_8888)
    }

    /** El borde blanco que pide la norma, en cuadros. */
    private const val QUIET_ZONE = 4
}
