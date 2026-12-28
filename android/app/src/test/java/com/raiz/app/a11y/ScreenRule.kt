package com.raiz.app.a11y

import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.raiz.app.ui.theme.RaizTheme
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** Los idiomas de la app: `values-es/` y `values/`, que es el inglés. */
enum class AppLanguage(private val tag: String) {
    SPANISH("es"),
    ENGLISH("en"),
    ;

    override fun toString(): String = tag
}

/** Durante el test, la hora es la de Bogotá: las que se ven en las pantallas salen de la del teléfono. */
class BogotaTime : ExternalResource() {
    private val before = TimeZone.getDefault()

    override fun before() = TimeZone.setDefault(TimeZone.getTimeZone("America/Bogota"))

    override fun after() = TimeZone.setDefault(before)
}

/**
 * Un estado de ejemplo de una pantalla: su [name], el modelo que la pinta y cuántas cosas se espera poder
 * pulsar en él, como mínimo. Sin ese mínimo, un estado que no se monta entero pasaría el test en blanco.
 */
class Sample<T>(val name: String, val controls: Int, val state: T) {
    override fun toString(): String = name
}

/** Los parámetros de un test de pantalla: cada estado, en los dos idiomas. */
fun <T> List<Sample<T>>.inBothLanguages(): List<Array<Any>> =
    flatMap { sample -> AppLanguage.entries.map { language -> arrayOf(sample, language) } }

/**
 * Monta en la JVM el contenido de una pantalla, en [language] y con el tema de la app, y mira lo que se
 * puede pulsar en él ([ClickableLabels]).
 *
 * El idioma es el del teléfono y se pone antes de abrir la Activity, que es una vacía: los textos salen de
 * los recursos de ese idioma, como en la app.
 */
class ScreenRule(private val language: AppLanguage) : TestRule {

    val compose = createAndroidComposeRule<ComponentActivity>()

    private val phone = object : ExternalResource() {
        override fun before() {
            RuntimeEnvironment.setQualifiers("+$language")
            // La Activity vacía no está en el manifiesto de la app. Declararla solo en el Android del test
            // evita ui-test-manifest, que entraría en el APK debug.
            val app = RuntimeEnvironment.getApplication()
            shadowOf(app.packageManager).addActivityIfNotPresent(ComponentName(app, ComponentActivity::class.java))
        }
    }

    override fun apply(base: Statement, description: Description): Statement =
        RuleChain.outerRule(phone).around(compose).apply(base, description)

    /** Monta [content], para los tests que lo usan con [compose]. */
    fun show(content: @Composable () -> Unit) = compose.setContent { RaizTheme { content() } }

    /** Todos los textos que se ven, seguidos. También los de un diálogo, y lo que hay escrito en los campos. */
    fun texts(): String = compose.onAllNodes(isRoot()).fetchSemanticsNodes().joinToString(" | ") { root ->
        generateSequence(listOf(root)) { level -> level.flatMap { it.children }.ifEmpty { null } }.flatten()
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() + listOfNotNull(it.config.getOrNull(SemanticsProperties.EditableText)) }
            .joinToString(" | ") { it.text }
    }

    /** Falla si falta alguno de estos trozos de texto. */
    fun assertReads(vararg expected: String) {
        val shown = texts()
        for (text in expected) assertTrue("falta «$text» en: $shown", text in shown)
    }

    /** Falla si se ve alguno de estos trozos de texto. */
    fun assertSilent(vararg unexpected: String) {
        val shown = texts()
        for (text in unexpected) assertTrue("sobra «$text» en: $shown", text !in shown)
    }

    /** Falla si en [content], con el estado de [sample], algo que se puede pulsar no tiene texto ni descripción. */
    fun <T> assertLabeled(screen: String, sample: Sample<T>, content: @Composable (T) -> Unit) {
        val problem = findProblem(screen, sample.name, sample.controls) { content(sample.state) }
        if (problem != null) throw AssertionError(problem)
    }

    /** Los textos de lo que [content] marca como elegido, en el orden de la pantalla. */
    fun selectedTexts(content: @Composable () -> Unit): List<String> {
        show(content)
        return compose.onAllNodes(isSelected()).fetchSemanticsNodes()
            .flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }
    }

    /** El mensaje de [assertLabeled], o `null` si [content] está bien. */
    fun findProblem(screen: String, state: String, controls: Int, content: @Composable () -> Unit): String? {
        show(content)
        assertEquals("El idioma del teléfono", "$language", compose.activity.resources.configuration.locales[0].language)
        val roots = compose.onAllNodes(isRoot()).fetchSemanticsNodes()
        return ClickableLabels.problem("pantalla \"$screen\", estado \"$state\", idioma $language", roots, controls)
    }
}
