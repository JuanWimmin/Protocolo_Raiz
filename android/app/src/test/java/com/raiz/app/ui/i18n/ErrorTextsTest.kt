package com.raiz.app.ui.i18n

import com.raiz.app.R
import com.raiz.app.data.model.RaizErrorCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Cada [RaizErrorCode] tiene su propio texto, `error_<código en minúsculas>`, en los dos idiomas.
 * Un código nuevo ya no compila sin su rama en [textRes]; esto atrapa que apunte al texto de otro
 * o que el texto falte en un idioma.
 */
class ErrorTextsTest {

    private val names: Map<Int, String> = R.string::class.java.fields.associate { it.getInt(null) to it.name }

    private fun expected(code: RaizErrorCode) = "error_" + code.name.lowercase()

    @Test
    fun `cada codigo apunta a su propio texto`() {
        val wrong = RaizErrorCode.entries
            .filter { names[it.textRes()] != expected(it) }
            .map { "$it → ${names[it.textRes()]}; se esperaba ${expected(it)}" }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    @Test
    fun `cada codigo tiene texto en ingles y en espanol`() {
        val files = StringResourceCheck.readFolders()
        val want = RaizErrorCode.entries.map(::expected).toSortedSet()
        for (folder in listOf(StringResourceCheck.ENGLISH, StringResourceCheck.SPANISH)) {
            val path = "$folder/strings_errors.xml"
            val have = StringResourceCheck.strings(files, path)
            assertEquals("$path: un texto por código, ni más ni menos", want, have.keys.toSortedSet())
            assertTrue("$path: textos vacíos", have.values.none { it.isBlank() })
        }
    }

    @Test
    fun `el estado de un error lleva el texto de su codigo`() {
        assertEquals(UiText.Resource(R.string.error_network_error), RaizErrorCode.NETWORK_ERROR.toUiText())
    }
}
