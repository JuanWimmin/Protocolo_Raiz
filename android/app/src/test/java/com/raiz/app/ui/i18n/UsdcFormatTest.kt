package com.raiz.app.ui.i18n

import com.raiz.app.data.model.formatUsdc
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [UsdcFormat] formatea con los separadores de cada idioma: punto decimal y coma de miles en
 * inglés, coma decimal y punto de miles en el español de Colombia. Sin miles de cuatro cifras en
 * español: Android (ICU) escribe 1234,5 y la JVM 1.234,5.
 */
class UsdcFormatTest {

    private val english = Locale.forLanguageTag("en-US")
    private val spanish = Locale.forLanguageTag("es-CO")

    @Test
    fun `ingles con punto decimal y coma de miles`() {
        assertEquals("5", UsdcFormat.number(50_000_000L, english))
        assertEquals("4.543", UsdcFormat.number(45_429_362L, english))
        assertEquals("0", UsdcFormat.number(0L, english))
        assertEquals("856.643", UsdcFormat.number(8_566_429_362L, english))
        assertEquals("1,234,567.89", UsdcFormat.number(12_345_678_900_000L, english))
        assertEquals("-4.5", UsdcFormat.number(-45_000_000L, english))
    }

    @Test
    fun `espanol con coma decimal y punto de miles`() {
        assertEquals("5", UsdcFormat.number(50_000_000L, spanish))
        assertEquals("4,543", UsdcFormat.number(45_429_362L, spanish))
        assertEquals("0", UsdcFormat.number(0L, spanish))
        assertEquals("856,643", UsdcFormat.number(8_566_429_362L, spanish))
        assertEquals("1.234.567,89", UsdcFormat.number(12_345_678_900_000L, spanish))
        assertEquals("-4,5", UsdcFormat.number(-45_000_000L, spanish))
    }

    @Test
    fun `decimales minimos`() {
        assertEquals("0.100", UsdcFormat.number(1_000_000L, english, minDecimals = 3))
        assertEquals("0,100", UsdcFormat.number(1_000_000L, spanish, minDecimals = 3))
        assertEquals("5.000", UsdcFormat.number(50_000_000L, english, minDecimals = 3))
        assertEquals("4.543", UsdcFormat.number(45_429_362L, english, minDecimals = 9))
    }

    /** En el pago sin señal, la cifra que se enseña es la que se firma: no se redondea. */
    @Test
    fun `exacto, con los decimales que hagan falta`() {
        assertEquals("26.52", UsdcFormat.exact(265_200_000L, english))
        assertEquals("26,52", UsdcFormat.exact(265_200_000L, spanish))
        assertEquals("0,0000001", UsdcFormat.exact(1L, spanish))
        assertEquals("1.234.567,8900001", UsdcFormat.exact(12_345_678_900_001L, spanish))
        assertEquals("5", UsdcFormat.exact(50_000_000L, english))
        assertEquals("0", UsdcFormat.exact(0L, english))
    }

    @Test
    fun `redondea como formatUsdc`() {
        // 0,0005 y 0,0025 USDC: con el redondeo por defecto de NumberFormat (al par) darían 0 y 0.002.
        assertEquals("0.001", UsdcFormat.number(5_000L, english))
        assertEquals("0.003", UsdcFormat.number(25_000L, english))
        for (stroops in listOf(0L, 5_000L, 25_000L, 45_429_362L, 50_000_000L, 8_566_429_362L)) {
            assertEquals("$stroops stroops", stroops.formatUsdc(), UsdcFormat.number(stroops, english) + " USDC")
        }
    }
}
