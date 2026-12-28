package com.raiz.app.ui.cobros

import androidx.compose.material3.Text
import com.raiz.app.a11y.AppLanguage
import com.raiz.app.a11y.BogotaTime
import com.raiz.app.a11y.ScreenRule
import com.raiz.app.ui.cobros.CollectSamples.ACCEPTED_AT
import com.raiz.app.ui.cobros.CollectSamples.COLLECT_BY
import com.raiz.app.ui.cobros.CollectSamples.everyPromise
import com.raiz.app.ui.cobros.CollectSamples.reading
import com.raiz.app.ui.pocket.PocketSamples.HOUR
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.ParameterizedRobolectricTestRunner.Parameters

/** Lo que tiene que estar en los dos idiomas: qué se acepta, hasta cuándo y con qué seguridad. */
@RunWith(ParameterizedRobolectricTestRunner::class)
class CollectLanguagesTest(private val language: AppLanguage) {

    @get:Rule
    val screen = ScreenRule(language)

    @get:Rule
    val time = BogotaTime()

    private infix fun String.or(english: String): String = if (language == AppLanguage.SPANISH) this else english

    /** [TM-PKT-202] */
    @Test
    fun `nivel, plazo y estimacion a la vista en los dos idiomas`() {
        screen.show { ReceiveContent(reading("sin señal"), ReceiveActions()) }
        screen.assertReads(
            "12,5 USDC" or "12.5 USDC",
            "Nivel B" or "Level B",
            "18 ene, 9:30" or "18 Jan, 9:30",
            "La hora es una estimación de este teléfono, no una garantía." or "The time is an estimate by this phone, not a guarantee.",
            "Es una promesa firmada, no dinero confirmado." or "It's a signed promise, not confirmed money.",
        )
    }

    @Test
    fun `las horas se dicen como se dicen en cada idioma`() {
        var shown = emptyList<String>()
        screen.show {
            shown = listOf(
                whenText(ACCEPTED_AT, ACCEPTED_AT + HOUR),
                whenText(ACCEPTED_AT, ACCEPTED_AT + 24 * HOUR),
                whenText(ACCEPTED_AT, ACCEPTED_AT + 48 * HOUR),
                untilText(ACCEPTED_AT + HOUR, ACCEPTED_AT),
                untilText(ACCEPTED_AT + 24 * HOUR, ACCEPTED_AT),
                untilText(COLLECT_BY, ACCEPTED_AT),
                deadlineText(COLLECT_BY, ACCEPTED_AT),
                // Queda menos de lo que se redondea: la hora de verdad, y no una que ya pasó.
                deadlineText(COLLECT_BY, COLLECT_BY - 60_000),
            )
            Text("")
        }
        screen.compose.waitForIdle()
        assertEquals(
            listOf(
                "hoy, 14:32" or "today, 14:32",
                "ayer, 14:32" or "yesterday, 14:32",
                "16 ene, 14:32" or "16 Jan, 14:32",
                "hoy a las 15:32" or "today at 15:32",
                "mañana a las 14:32" or "tomorrow at 14:32",
                "el 18 ene a las 9:45" or "on 18 Jan at 9:45",
                "18 ene, 9:30" or "18 Jan, 9:30",
                "18 ene, 9:45" or "18 Jan, 9:45",
            ),
            shown,
        )
    }

    /** Dos estados distintos no se pueden explicar con la misma frase. */
    @Test
    fun `cada forma de ir o de acabar tiene su explicacion`() {
        var texts = emptyMap<String, String>()
        screen.show {
            texts = everyPromise.mapValues { (_, sample) -> sample.first.stateText(sample.second) }
            Text("")
        }
        screen.compose.waitForIdle()
        assertEquals("$texts", texts.size, texts.values.toSet().size)
        assertTrue(texts.values.all { it.isNotBlank() })
    }

    companion object {
        @JvmStatic
        @Parameters(name = "{0}")
        fun languages(): List<Array<Any>> = AppLanguage.entries.map { arrayOf(it) }
    }
}
