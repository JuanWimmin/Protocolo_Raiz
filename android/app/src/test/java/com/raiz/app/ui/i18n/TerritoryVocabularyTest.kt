package com.raiz.app.ui.i18n

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regla 9 del plan: la app habla de territorio, pagador y aporte en los dos idiomas, en todas sus
 * pantallas.
 */
class TerritoryVocabularyTest {

    private val files = StringResourceCheck.readFolders()

    private val old = Regex(
        """\b(barrios?|turistas?|tur[ií]stic[oa]s?|propinas?|tips?|tourists?|neighbou?rhoods?|token de residencia|residency token)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** Lo que se queda: el lema de la marca, "Tu paga, el barrio crece", en la portada y en la bienvenida. */
    private val motto = setOf("common_tagline", "main_activity_splash_tagline")

    private fun texts(path: String): Map<String, String> =
        StringResourceCheck.entries(files.getValue(path))
            .filter { it.name !in motto }
            .flatMap { entry -> entry.values.map { (quantity, text) -> "${entry.name}$quantity" to text } }
            .toMap()

    @Test
    fun `los textos de la app usan el vocabulario de v2`() {
        for (folder in listOf(StringResourceCheck.ENGLISH, StringResourceCheck.SPANISH)) {
            assertTrue("$folder no tiene textos", files.keys.any { it.startsWith("$folder/strings_") })
        }
        for (path in files.keys) {
            assertEquals(path, emptyMap<String, String>(), texts(path).filterValues(old::containsMatchIn))
        }
    }

    @Test
    fun `la animacion de exito y la bienvenida dicen lo que pide el plan`() {
        val common = texts("${StringResourceCheck.SPANISH}/strings_common.xml")
        assertEquals("Aporte al territorio", common["common_success_contribution_icon"])
        assertEquals("+%1\$s al territorio", common["common_success_contribution_amount"])
        assertEquals("Tu pago hace crecer el territorio", common["common_success_contribution_message"])
        val welcome = texts("${StringResourceCheck.SPANISH}/strings_welcome.xml")
        assertEquals("Soy pagador", welcome["welcome_role_payer_title"])
        assertEquals("Entrar como pagador", welcome["welcome_role_payer_action"])
        assertTrue("credencial de residente" in welcome.getValue("welcome_role_resident_description"))
        assertTrue("código de invitación" in welcome.getValue("welcome_role_resident_description"))
    }

    @Test
    fun `el lema de la marca no cambia`() {
        assertEquals("Tu paga, el barrio crece", StringResourceCheck.strings(files, "values-es/strings_common.xml")["common_tagline"])
        assertEquals("Tu paga, el barrio crece", StringResourceCheck.strings(files, "values-es/strings_main_activity.xml")["main_activity_splash_tagline"])
    }
}
