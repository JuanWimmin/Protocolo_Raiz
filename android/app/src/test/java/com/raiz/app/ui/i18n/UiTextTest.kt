package com.raiz.app.ui.i18n

import com.raiz.app.R
import org.junit.Assert.assertEquals
import org.junit.Test

/** Lo de [UiText] que no necesita una pantalla: la cantidad de un plural y sus argumentos. */
class UiTextTest {

    private val pointsPlural = R.plurals.pay_success_points

    @Test
    fun `la cantidad de un plural cabe en un Int`() {
        assertEquals(0, 0L.toQuantity())
        assertEquals(1, 1L.toQuantity())
        assertEquals(1_000_000, 1_000_000L.toQuantity())
        assertEquals(Int.MAX_VALUE, Long.MAX_VALUE.toQuantity())
        assertEquals(0, (-3L).toQuantity())
    }

    @Test
    fun `un plural sin argumentos muestra la cantidad`() {
        // Sin argumentos, "+%1$d puntos" salía tal cual: con el marcador y sin el número.
        assertEquals(listOf<Any>(3), UiText.Plural(pointsPlural, 3).formatArgs)
        assertEquals(listOf<Any>(3), UiText.Plural(pointsPlural, 3, emptyList()).formatArgs)
    }

    @Test
    fun `un plural con argumentos usa los suyos`() {
        // La forma completa con puntos Long: la cantidad elige la forma y el número va entero.
        val n = 3_000_000_000L
        val plural = UiText.Plural(pointsPlural, n.toQuantity(), listOf(n))
        assertEquals(listOf<Any>(n), plural.formatArgs)
        assertEquals(Int.MAX_VALUE, plural.quantity)
    }
}
