package com.raiz.app.ui.pocket

import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.raiz.app.R
import com.raiz.app.a11y.AppLanguage
import com.raiz.app.a11y.ScreenRule
import com.raiz.app.ui.i18n.StringResourceCheck
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.ParameterizedRobolectricTestRunner.Parameters
import org.robolectric.RuntimeEnvironment

/** Los riesgos del pago sin señal, en la app. Los textos son los que aprobó quien opera, y salen también en el README y en docs/. */
@RunWith(ParameterizedRobolectricTestRunner::class)
class RisksScreenTest(language: AppLanguage) {

    @get:Rule
    val screen = ScreenRule(language)

    private val texts = StringResourceCheck.strings(
        StringResourceCheck.readFolders(),
        "${if (language == AppLanguage.SPANISH) StringResourceCheck.SPANISH else StringResourceCheck.ENGLISH}/strings_risks.xml",
    ).mapValues { (_, text) -> text.replace("\\'", "'") }

    /** Lo que dice el archivo desde [from] hasta [to], sin contarlo. */
    private fun between(from: String, to: String): List<String> {
        val names = texts.keys.toList()
        return names.subList(names.indexOf(from), names.indexOf(to)).map(texts::getValue)
    }

    private fun shown(): List<String> = screen.texts().split(" | ").filter { it.isNotEmpty() && it != texts["risks_back"] }

    /** [TM-PKT-278] Los documentos copian el archivo entero: lo que faltara aquí lo dirían solo ellos. */
    @Test
    fun `se leen todos los riesgos del archivo, y en su orden`() {
        screen.show { RisksScreen(onBack = {}) }
        assertEquals(between("risks_title", "risks_back"), shown())
    }

    @Test
    fun `desde Mis cobros, lo de quien cobra va antes`() {
        screen.show { RisksScreen(onBack = {}, collecting = true) }
        val order = between("risks_title", "risks_paying") + between("risks_collecting", "risks_back") + between("risks_paying", "risks_collecting")
        assertEquals(order, shown())
    }

    /** «Enciende el bloqueo biométrico en Perfil» no sirve si se llama de otra forma. Lo que un texto deje de nombrar se quita de aquí. */
    @Test
    fun `lo que nombran se llama asi en la app`() {
        val app = RuntimeEnvironment.getApplication()
        val names = mapOf(
            R.string.risk_final_text to listOf(R.string.pocket_sent_title),
            R.string.risk_phone_text to listOf(R.string.profile_security_title, R.string.components_nav_profile),
            R.string.risk_promise_title to listOf(R.string.pocket_sent_collected),
            R.string.risk_reuse_text to listOf(R.string.pocket_level_a, R.string.pocket_level_b),
        )
        for ((risk, named) in names) for (name in named) {
            assertTrue("«${app.getString(name)}» en: ${app.getString(risk)}", app.getString(risk).contains(app.getString(name), ignoreCase = true))
        }
    }

    @Test
    fun `un riesgo solo se explica en un recuadro, y se cierra`() {
        var closed = 0
        screen.show { RiskDialog(Risk.REUSE, onClose = { closed++ }) }
        assertEquals(listOf("risk_reuse_title", "risk_reuse_text", "risks_got_it").map(texts::getValue), shown())
        screen.compose.onNodeWithText(texts.getValue("risks_got_it")).performClick()
        assertEquals(1, closed)
    }

    companion object {
        @JvmStatic
        @Parameters(name = "{0}")
        fun languages(): List<Array<Any>> = AppLanguage.entries.map { arrayOf(it) }
    }
}
