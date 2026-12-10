package com.raiz.app.ui.i18n

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Los textos de la app están completos en inglés (`values/`) y en español (`values-es/`): cada
 * archivo con su par, las mismas claves, los mismos marcadores y las cantidades de plural de
 * cada idioma. Las reglas, en [StringResourceCheck]; el fallo dice archivo y clave.
 */
class StringResourcesTest {

    private val files = StringResourceCheck.readFolders()

    @Test
    fun `lee los textos de la app de las dos carpetas`() {
        assertTrue(
            "No encontré los textos de pago en los dos idiomas: ${files.keys}",
            "values/strings_pay.xml" in files && "values-es/strings_pay.xml" in files,
        )
    }

    @Test
    fun `cada texto esta en los dos idiomas con los mismos marcadores`() {
        val problems = StringResourceCheck.check(files)
        assertTrue("Textos que corregir:\n" + problems.joinToString("\n"), problems.isEmpty())
    }
}
