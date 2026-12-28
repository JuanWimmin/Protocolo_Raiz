package com.raiz.app.ui.i18n

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import com.raiz.app.R
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.NumberFormat
import java.util.Locale

/**
 * Montos en USDC para mostrar, con los separadores del idioma: 4.543 y 1,234,567.89 en inglés;
 * 4,543 y 1.234.567,89 en el español de Colombia.
 *
 * El monto llega en stroops (7 decimales, como en la red) y se muestra con hasta tres decimales,
 * redondeando la mitad hacia arriba, como `formatUsdc()`. Se formatea desde `BigDecimal`: el
 * monto no pasa por `Double`.
 */
object UsdcFormat {
    private const val STROOP_DECIMALS = 7
    const val MAX_DECIMALS = 3

    /**
     * Solo el número. [minDecimals] es el mínimo de decimales que se muestran: con 0 se recortan
     * los ceros (5 y 4.5), con 3 se dejan (0.100).
     */
    fun number(stroops: Long, locale: Locale, minDecimals: Int = 0): String =
        format(stroops, locale, minDecimals.coerceIn(0, MAX_DECIMALS), MAX_DECIMALS)

    /** Con todos sus decimales, sin redondear. Es para el pago sin señal: lo que se firma se tiene que ver tal cual. */
    fun exact(stroops: Long, locale: Locale): String = format(stroops, locale, 0, STROOP_DECIMALS)

    private fun format(stroops: Long, locale: Locale, minDecimals: Int, maxDecimals: Int): String {
        val format = NumberFormat.getNumberInstance(locale).apply {
            minimumFractionDigits = minDecimals
            maximumFractionDigits = maxDecimals
            roundingMode = RoundingMode.HALF_UP
        }
        return format.format(BigDecimal.valueOf(stroops, STROOP_DECIMALS))
    }
}

/** Lo que se enseña en el sitio de un dato que aún no se conoce. No es un cero. */
const val NO_VALUE = "—"

/** Solo el número, en el idioma de la pantalla. */
@Composable
fun usdcNumber(stroops: Long, minDecimals: Int = 0): String =
    UsdcFormat.number(stroops, LocalConfiguration.current.locales[0], minDecimals)

/** El monto con su unidad, en el idioma de la pantalla (recurso `common_amount_usdc`). */
@Composable
fun usdcText(stroops: Long, minDecimals: Int = 0): String =
    stringResource(R.string.common_amount_usdc, usdcNumber(stroops, minDecimals))

/** Como [usdcNumber], con todos los decimales ([UsdcFormat.exact]). */
@Composable
fun exactUsdcNumber(stroops: Long): String = UsdcFormat.exact(stroops, LocalConfiguration.current.locales[0])

/** Como [usdcText], con todos los decimales ([UsdcFormat.exact]). */
@Composable
fun exactUsdcText(stroops: Long): String = stringResource(R.string.common_amount_usdc, exactUsdcNumber(stroops))
