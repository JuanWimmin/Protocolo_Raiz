package com.raiz.app.ui.i18n

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Cada regla de [StringResourceCheck] salta cuando debe: se parte de un par de archivos correcto
 * y se rompe una cosa cada vez.
 */
class StringResourceCheckTest {

    private val s1 = "%1\$s"
    private val s2 = "%2\$s"
    private val d1 = "%1\$d"

    private fun string(name: String, value: String, translatable: Boolean = true) =
        "<string name=\"$name\"" + (if (translatable) "" else " translatable=\"false\"") + ">$value</string>"

    private fun plurals(name: String, vararg items: Pair<String, String>) =
        "<plurals name=\"$name\">" +
            items.joinToString("") { (quantity, text) -> "<item quantity=\"$quantity\">$text</item>" } +
            "</plurals>"

    private fun array(name: String, vararg items: String) =
        "<string-array name=\"$name\">" + items.joinToString("") { "<item>$it</item>" } + "</string-array>"

    private val english = listOf(
        string("app_name", "RAÍZ", translatable = false),
        string("demo_title", "Pay"),
        string("demo_share", "Contribute 2% to the territory"),
        string("demo_amount", "$s1 to $s2"),
        plurals("demo_points", "one" to "+$d1 point", "other" to "+$d1 points"),
        array("demo_steps", "First", "Then $s1"),
    )
    private val spanish = listOf(
        string("demo_title", "Pagar"),
        string("demo_share", "Aportar 2% al barrio"),
        string("demo_amount", "$s1 a $s2"),
        plurals("demo_points", "one" to "+$d1 punto", "many" to "+$d1 puntos", "other" to "+$d1 puntos"),
        array("demo_steps", "Primero", "Luego $s1"),
    )

    private fun files(
        en: List<String> = english,
        es: List<String> = spanish,
        file: String = "strings_demo.xml",
    ): Map<String, String> = mapOf(
        "values/$file" to "<resources>${en.joinToString("")}</resources>",
        "values-es/$file" to "<resources>${es.joinToString("")}</resources>",
        "values/themes.xml" to "<resources><style name=\"Theme.Demo\" /></resources>",
    )

    /** La lista con la entrada [name] cambiada por [entry], o quitada si es null. */
    private fun List<String>.replacing(name: String, entry: String?): List<String> =
        mapNotNull { if ("name=\"$name\"" in it) entry else it }

    private fun assertReports(files: Map<String, String>, vararg fragments: String) {
        val problems = StringResourceCheck.check(files)
        assertTrue(
            "Esperaba un problema con ${fragments.joinToString(" + ")}; hubo: $problems",
            problems.any { problem -> fragments.all { it in problem } },
        )
    }

    @Test
    fun `un par correcto no tiene problemas`() {
        assertEquals(emptyList<String>(), StringResourceCheck.check(files()))
    }

    @Test
    fun `falta el archivo en espanol`() {
        assertReports(files() - "values-es/strings_demo.xml", "values/strings_demo.xml: falta su par")
    }

    @Test
    fun `un archivo en espanol sin su par en ingles`() {
        val extra = "<resources>${string("extra_title", "Hola")}</resources>"
        assertReports(files() + ("values-es/strings_extra.xml" to extra), "values-es/strings_extra.xml: falta su par")
    }

    @Test
    fun `falta una clave en espanol`() {
        assertReports(files(es = spanish.replacing("demo_title", null)), "values-es/strings_demo.xml: demo_title: falta")
    }

    @Test
    fun `sobra una clave en espanol`() {
        assertReports(files(es = spanish + string("demo_extra", "Hola")), "values-es/strings_demo.xml: demo_extra: sobra")
    }

    @Test
    fun `la misma clave con otro tipo`() {
        val asPlural = plurals("demo_title", "one" to "Pagar", "many" to "Pagar", "other" to "Pagar")
        assertReports(files(es = spanish.replacing("demo_title", asPlural)), "demo_title: es <plurals>")
    }

    @Test
    fun `otros marcadores en espanol`() {
        val wrong = string("demo_amount", "$s1 a %2\$d")
        assertReports(files(es = spanish.replacing("demo_amount", wrong)), "values-es/strings_demo.xml: demo_amount: marcadores")
    }

    @Test
    fun `un marcador sin posicion`() {
        val wrong = string("demo_amount", "%s to $s2")
        assertReports(files(en = english.replacing("demo_amount", wrong)), "values/strings_demo.xml: demo_amount: marcador sin posición \"%s\"")
    }

    @Test
    fun `un por ciento suelto en un texto con marcadores`() {
        val wrong = string("demo_amount", "2% de $s1 a $s2")
        assertReports(files(es = spanish.replacing("demo_amount", wrong)), "demo_amount: un % suelto")
    }

    @Test
    fun `un por ciento doble en un texto sin marcadores`() {
        val wrong = string("demo_share", "Aportar 2%% al barrio")
        assertReports(files(es = spanish.replacing("demo_share", wrong)), "demo_share: %% solo va")
    }

    @Test
    fun `un valor vacio`() {
        assertReports(files(es = spanish.replacing("demo_title", string("demo_title", " "))), "demo_title: valor vacío")
        // aapt2 quita las comillas dobles sin escapar: "" queda vacío y "  ", en blanco.
        assertReports(files(es = spanish.replacing("demo_title", string("demo_title", "\"\""))), "demo_title: valor vacío")
        assertReports(files(es = spanish.replacing("demo_title", string("demo_title", "\"  \""))), "demo_title: valor vacío")
        val emptyItem = plurals("demo_points", "one" to "", "many" to "+$d1 puntos", "other" to "+$d1 puntos")
        assertReports(files(es = spanish.replacing("demo_points", emptyItem)), "demo_points[one]: valor vacío")
        // Un texto entre comillas no está vacío, ni unas comillas escapadas.
        val quoted = spanish
            .replacing("demo_title", string("demo_title", "\"Pagar\""))
            .replacing("demo_share", string("demo_share", "\\\"\\\""))
        assertEquals(emptyList<String>(), StringResourceCheck.check(files(es = quoted)))
    }

    @Test
    fun `las cantidades de plural de cada idioma`() {
        val withoutMany = plurals("demo_points", "one" to "+$d1 punto", "other" to "+$d1 puntos")
        assertReports(files(es = spanish.replacing("demo_points", withoutMany)), "values-es/strings_demo.xml: demo_points: faltan las cantidades [many]")
        val withZero = plurals("demo_points", "zero" to "no points", "one" to "+$d1 point", "other" to "+$d1 points")
        assertReports(files(en = english.replacing("demo_points", withZero)), "values/strings_demo.xml: demo_points: sobran las cantidades [zero]")
    }

    @Test
    fun `un texto que no se traduce aparece en espanol`() {
        assertReports(files(es = spanish + string("app_name", "RAÍZ")), "values-es/strings_demo.xml: app_name: no se traduce")
    }

    @Test
    fun `translatable false solo vale para la lista`() {
        // El atajo que sugiere lint ante una traducción que falta: un texto visible solo en inglés.
        val en = english + string("demo_cta", "Pay now", translatable = false)
        assertReports(files(en = en), "values/strings_demo.xml: demo_cta: translatable=\"false\" solo vale para [app_name]")
        // Tampoco en un archivo de textos que no se traducen y no tiene par.
        val alone = "<resources>${string("demo_brand", "Pay", translatable = false)}</resources>"
        assertReports(files() + ("values/strings_brand.xml" to alone), "values/strings_brand.xml: demo_brand: translatable")
    }

    @Test
    fun `una clave que no esta en snake_case`() {
        val en = english.replacing("demo_title", string("demoTitle", "Pay"))
        val es = spanish.replacing("demo_title", string("demoTitle", "Pagar"))
        assertReports(files(en = en, es = es), "demoTitle: la clave va en snake_case")
    }

    @Test
    fun `textos fuera de un archivo strings_modulo`() {
        assertReports(files(file = "strings.xml"), "values/strings.xml: los textos van en un archivo strings_<módulo>.xml")
    }

    @Test
    fun `una lista con otro largo u otros marcadores`() {
        assertReports(files(es = spanish.replacing("demo_steps", array("demo_steps", "Primero"))), "demo_steps: tiene 1 elementos")
        val swapped = array("demo_steps", "Primero $s1", "Luego")
        assertReports(files(es = spanish.replacing("demo_steps", swapped)), "demo_steps[0]: marcadores")
    }

    @Test
    fun `un XML que no se puede leer`() {
        assertReports(files() + ("values-es/strings_demo.xml" to "<resources><string name="), "values-es/strings_demo.xml: no se pudo leer")
    }
}
