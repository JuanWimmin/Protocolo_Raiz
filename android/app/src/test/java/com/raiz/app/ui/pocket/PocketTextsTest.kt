package com.raiz.app.ui.pocket

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.raiz.app.R
import com.raiz.app.a11y.AppLanguage
import com.raiz.app.a11y.ScreenRule
import com.raiz.app.ui.i18n.StringResourceCheck
import com.raiz.app.ui.pocket.PocketSamples.HOUR
import com.raiz.app.ui.pocket.PocketSamples.OPENED_AT
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.ParameterizedRobolectricTestRunner.Parameters

/** Los textos que se arman: horas, plazos y el estado de cada pago. */
@RunWith(ParameterizedRobolectricTestRunner::class)
class PocketTextsTest(private val language: AppLanguage) {

    @get:Rule
    val screen = ScreenRule(language)

    private val zone = TimeZone.getDefault()

    @Before
    fun inBogota() = TimeZone.setDefault(TimeZone.getTimeZone("America/Bogota"))

    @After
    fun back() = TimeZone.setDefault(zone)

    private fun assertTexts(vararg texts: Pair<String, String>, content: @Composable () -> List<String>) {
        var shown = emptyList<String>()
        screen.show {
            shown = content()
            Text("")
        }
        screen.compose.waitForIdle()
        assertEquals(texts.map { if (language == AppLanguage.SPANISH) it.first else it.second }, shown)
    }

    @Test
    fun `las horas se dicen como se dicen en cada idioma`() {
        val times = PocketTimes.from(OPENED_AT)
        assertTexts(
            "17 ene, 5:00" to "17 Jan, 5:00",
            "18 ene, 19:30" to "18 Jan, 19:30",
            "19 ene, 10:00" to "19 Jan, 10:00",
            "las 10:00" to "10:00",
            // A la una no son «las».
            "la 1:05" to "1:05",
            "las 13:00" to "13:00",
        ) {
            listOf(
                dateTimeText(times.payUntil),
                dateTimeText(times.redeemUntil),
                dateTimeText(times.refundFrom),
                theHourText(times.refundFrom),
                theHourText(OPENED_AT - 9 * HOUR + 5 * 60_000),
                theHourText(OPENED_AT + 3 * HOUR),
            )
        }
    }

    /** «Hoy» y «ayer» son días del calendario, y no 24 horas. */
    @Test
    fun `cuanto hace se cuenta por dias`() {
        val lateAtNight = OPENED_AT + 13 * HOUR + 50 * 60_000
        val soonAfter = lateAtNight + 20 * 60_000
        assertTexts(
            "hoy a las 23:50" to "today at 23:50",
            "ayer a las 23:50" to "yesterday at 23:50",
            "el 16 ene a las 23:50" to "on 16 Jan at 23:50",
            "23:50" to "23:50",
            "ayer" to "yesterday",
            "16 ene" to "16 Jan",
        ) {
            val moments = listOf(lateAtNight + 60_000, soonAfter, soonAfter + 24 * HOUR)
            moments.map { sinceText(lateAtNight, it) } + moments.map { shortSinceText(lateAtNight, it) }
        }
    }

    /** [TM-PKT-129] */
    @Test
    fun `cada estado de un pago tiene su etiqueta y su texto`() {
        assertEquals("un ejemplo de cada uno", SentState.entries.toSet(), PocketSamples.everyState.keys + SentState.OVERDUE)
        for ((state, payment) in PocketSamples.everyState) {
            assertEquals(state, payment.state(PocketSamples.one, PocketSamples.afternoon))
            val later = if (state == SentState.WAITING) SentState.OVERDUE else state
            assertEquals("$state, tres días después", later, payment.state(PocketSamples.one, PocketSamples.threeDaysLater))
        }

        val names = R.string::class.java.fields.associate { it.getInt(null) to it.name }
        val folder = if (language == AppLanguage.SPANISH) "values-es" else "values"
        val texts = StringResourceCheck.strings(StringResourceCheck.readFolders(), "$folder/strings_pocket.xml")
        for (state in SentState.entries) {
            for (id in listOf(state.label, state.text)) assertTrue("$state: ${names[id]}", texts[names.getValue(id)]?.isNotBlank() == true)
        }
        assertEquals("ningún texto vale para dos estados", SentState.entries.size, SentState.entries.map { it.text }.toSet().size)
        assertEquals(
            "«cobrado» solo se dice con su transacción a la vista",
            listOf(SentState.COLLECTED),
            SentState.entries.filter { it.label == R.string.pocket_sent_collected },
        )
    }

    companion object {
        @JvmStatic
        @Parameters(name = "{0}")
        fun parameters(): List<Array<Any>> = AppLanguage.entries.map { arrayOf(it) }
    }
}
