package com.raiz.app.ui.deposit

import com.raiz.app.R
import com.raiz.app.data.anchor.AnchorDepositState
import com.raiz.app.ui.i18n.UiText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Lo que la pantalla de depósito muestra sin pasar por el idioma del código: los montos del anchor
 * en stroops, para los formateadores de `ui/i18n/`, y el texto de un depósito que el anchor cierra
 * sin pagar.
 */
class DepositTextsTest {

    @Test
    fun `un monto decimal del anchor pasa a stroops sin Double`() {
        assertEquals(45_000_000L, decimalUsdcToStroops("4.5"))
        // Con Double, 0.57 daba 5 699 999 stroops.
        assertEquals(5_700_000L, decimalUsdcToStroops("0.57"))
        assertEquals(10_000_000L, decimalUsdcToStroops("1.0000000"))
        // Lo que pasa de siete decimales se trunca, como en el resto de la app.
        assertEquals(1L, decimalUsdcToStroops("0.00000019"))
    }

    @Test
    fun `el monto tecleado con el punto colgando tambien vale`() {
        assertEquals(50_000_000L, decimalUsdcToStroops("5."))
        assertEquals(50_000_000L, decimalUsdcToStroops("5"))
    }

    @Test
    fun `lo que no es un numero no se convierte en un monto`() {
        assertNull(decimalUsdcToStroops(""))
        assertNull(decimalUsdcToStroops("."))
        assertNull(decimalUsdcToStroops("4,5"))
        assertNull(decimalUsdcToStroops("abc"))
    }

    @Test
    fun `los limites del anchor pasan a stroops exactos`() {
        assertEquals(10_000_000L, usdcLimitToStroops(1.0))
        assertEquals(15_000_000L, usdcLimitToStroops(1.5))
        assertEquals(5_700_000L, usdcLimitToStroops(0.57))
        assertEquals(100_000_000L, usdcLimitToStroops(10.0))
    }

    @Test
    fun `un limite que no es finito no rompe la pantalla`() {
        assertEquals(0L, usdcLimitToStroops(Double.NaN))
        assertEquals(0L, usdcLimitToStroops(Double.POSITIVE_INFINITY))
    }

    @Test
    fun `el fallo del anchor dice el nombre del estado y no su mensaje`() {
        fun failure(state: Int) = UiText.Resource(R.string.deposit_error_anchor_failed, listOf(UiText.Resource(state)))

        assertEquals(failure(R.string.deposit_anchor_state_refunded), anchorFailureText(AnchorDepositState.REFUNDED))
        assertEquals(failure(R.string.deposit_anchor_state_expired), anchorFailureText(AnchorDepositState.EXPIRED))
        // ERROR reúne error, no_market, too_small y too_large de SEP-24.
        assertEquals(failure(R.string.deposit_anchor_state_error), anchorFailureText(AnchorDepositState.ERROR))
    }
}
