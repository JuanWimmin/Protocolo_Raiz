package com.raiz.app.ui.become_merchant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * El nombre del comercio: opcional, y si se da, de 2 a 40 caracteres contados como los cuenta el
 * Pool (`check_name`: los bytes UTF-8 que empiezan un punto de código) y como los cuenta el relayer
 * (puntos de código, en texto Unicode bien formado).
 */
class MerchantNameTest {

    /** Cómo cuenta el contrato: los bytes UTF-8 que no son de continuación (`10xxxxxx`). */
    private fun contractChars(text: String): Int = text.toByteArray(Charsets.UTF_8).count { (it.toInt() and 0xC0) != 0x80 }

    @Test
    fun cuentaComoElContrato() {
        for (text in listOf("", "ab", "Café Luna", "Ñandú", "😀", "a😀b", "पान", "👩‍🍳 Cocina", "中文名")) {
            assertEquals(text, contractChars(text), MerchantName.codePoints(text))
        }
    }

    @Test
    fun vacioODeDosACuarentaCaracteres() {
        assertTrue(MerchantName.isValid(""))
        assertTrue(MerchantName.isValid("   "))
        assertFalse(MerchantName.isValid("a"))
        assertFalse(MerchantName.isValid(" a "))
        assertTrue(MerchantName.isValid("ab"))
        assertTrue(MerchantName.isValid("x".repeat(40)))
        assertFalse(MerchantName.isValid("x".repeat(41)))
        // Un emoji es un carácter para el contrato aunque en Kotlin ocupe dos unidades.
        assertFalse(MerchantName.isValid("😀"))
        assertTrue(MerchantName.isValid("😀😀"))
        assertTrue(MerchantName.isValid("😀".repeat(40)))
        assertFalse(MerchantName.isValid("😀".repeat(41)))
    }

    @Test
    fun elCampoVacioNoSeEnvia() {
        assertNull(MerchantName.toRequestName(""))
        assertNull(MerchantName.toRequestName("    "))
        assertNull(MerchantName.toRequestName("\n\t "))
        assertEquals("Café Luna", MerchantName.toRequestName("  Café Luna "))
    }

    @Test
    fun elCampoNoDejaEscribirLoQueElContratoNoAcepta() {
        // Caracteres de control fuera.
        assertEquals("Café Luna", MerchantName.sanitizeInput("Café\u0007 Luna\u0000"))
        // Un sustituto suelto no es Unicode bien formado: fuera.
        assertEquals("ab", MerchantName.sanitizeInput("a\uD83Db"))
        assertEquals("ab", MerchantName.sanitizeInput("a\uDE00b"))
        // Como mucho 40 caracteres, sin partir un emoji.
        assertEquals("x".repeat(40), MerchantName.sanitizeInput("x".repeat(45)))
        val emojiAtTheEnd = "x".repeat(39) + "😀😀"
        assertEquals("x".repeat(39) + "😀", MerchantName.sanitizeInput(emojiAtTheEnd))
        assertEquals(40, MerchantName.codePoints(MerchantName.sanitizeInput(emojiAtTheEnd)))
    }
}
