package com.raiz.app.ui.cobros

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * El monto que teclea el comerciante en cobros. Un separador, coma o punto, es el decimal, como en
 * depósito: con `KeyboardType.Decimal`, los teclados en español (Gboard, Samsung) dan coma, y "4,5"
 * tiene que pedir 4,5 USDC, no 45. Con dos separadores o más no se adivina cuál es el decimal: el
 * campo se queda con el monto anterior.
 */
class CobrosAmountInputTest {

    @Test
    fun `acepta el punto decimal`() {
        assertEquals("4.5", sanitizeAmountInput("4.5", anterior = "4"))
        assertEquals(45_000_000L, amountInputToStroops(sanitizeAmountInput("4.5", anterior = "4")))
    }

    @Test
    fun `acepta la coma decimal`() {
        assertEquals("4.5", sanitizeAmountInput("4,5", anterior = "4"))
        assertEquals(45_000_000L, amountInputToStroops(sanitizeAmountInput("4,5", anterior = "4")))
        assertEquals(1_000_000L, amountInputToStroops(sanitizeAmountInput("0,1", anterior = "0")))
    }

    @Test
    fun `el separador vale al principio y al final`() {
        assertEquals(".5", sanitizeAmountInput(",5", anterior = ""))
        assertEquals(5_000_000L, amountInputToStroops(sanitizeAmountInput(",5", anterior = "")))
        assertEquals("5.", sanitizeAmountInput("5,", anterior = "5"))
        assertEquals(50_000_000L, amountInputToStroops(sanitizeAmountInput("5,", anterior = "5")))
    }

    @Test
    fun `en ingles una coma de miles se lee como decimal`() {
        // "1,000" pide 1 USDC, no 1000: la pantalla enseña el monto ya formateado antes de cobrar.
        val monto = sanitizeAmountInput("1,000", anterior = "1.00")
        assertEquals("1.000", monto)
        assertEquals(10_000_000L, amountInputToStroops(monto))
    }

    @Test
    fun `coma de miles y punto decimal no se funden`() {
        // Fundidos, "1,234.5" pedía 1,2345 USDC.
        assertEquals("1.234", sanitizeAmountInput("1,234.5", anterior = "1.234"))
        assertEquals("", sanitizeAmountInput("1,234.5", anterior = ""))
    }

    @Test
    fun `punto de miles y coma decimal no se funden`() {
        // Fundidos, "1.234,5" pedía 1,2345 USDC.
        assertEquals("1.234", sanitizeAmountInput("1.234,5", anterior = "1.234"))
        assertEquals("", sanitizeAmountInput("1.234,5", anterior = ""))
    }

    @Test
    fun `un segundo separador se ignora`() {
        assertEquals("1.2", sanitizeAmountInput("1.2.", anterior = "1.2"))
        assertEquals("1.2", sanitizeAmountInput("1.2,", anterior = "1.2"))
        assertEquals("7", sanitizeAmountInput("1.2.3", anterior = "7"))
    }

    @Test
    fun `solo cuentan los digitos y el separador`() {
        assertEquals("12", sanitizeAmountInput("1a2 USDC", anterior = "1"))
        assertEquals("1234.5", sanitizeAmountInput("1 234,5", anterior = ""))
    }

    @Test
    fun `los stroops son exactos`() {
        // Pasando por Double, 0.57 daba 5 699 999 stroops y 1.13, 11 299 999.
        assertEquals(5_700_000L, amountInputToStroops("0.57"))
        assertEquals(11_300_000L, amountInputToStroops("1.13"))
        assertEquals(1L, amountInputToStroops("0.0000001"))
        // Lo que pasa de siete decimales no llega a un stroop.
        assertEquals(1L, amountInputToStroops("0.00000019"))
    }

    @Test
    fun `sin numero el cobro queda abierto`() {
        assertEquals(0L, amountInputToStroops(""))
        assertEquals(0L, amountInputToStroops("."))
        assertEquals(40_000_000L, amountInputToStroops("4."))
        assertEquals(5_000_000L, amountInputToStroops(".5"))
    }
}
