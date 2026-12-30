package com.raiz.app.a11y

import com.raiz.app.data.pocket.Reading
import com.raiz.app.data.pocket.Refusal
import com.raiz.app.ui.cobros.CollectSamples
import com.raiz.app.ui.cobros.ReceiveActions
import com.raiz.app.ui.cobros.ReceiveContent
import com.raiz.app.ui.cobros.ReceiveState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.ParameterizedRobolectricTestRunner.Parameters

/** Lo que sale al escanear un pago sin señal. Mientras se comprueba no hay nada que pulsar. */
@RunWith(ParameterizedRobolectricTestRunner::class)
class ReceiveEnvelopeA11yTest(private val sample: Sample<Any>, language: AppLanguage) {

    @get:Rule
    val screen = ScreenRule(language)

    @Test
    fun `lo que se puede pulsar tiene texto o descripcion`() =
        screen.assertLabeled("recibir un pago", sample) { ReceiveContent(it as ReceiveState, ReceiveActions()) }

    companion object {
        @JvmStatic
        @Parameters(name = "{0} · {1}")
        fun parameters(): List<Array<Any>> {
            val states = CollectSamples.everyReading + Refusal.entries.associate { "rechazado: $it" to CollectSamples.refused(it) }
            // Siempre se puede volver y hacer algo más, salvo si el pago de otro ya acabó. Con el nivel a la vista, también ver qué quiere decir.
            val over = setOf("otro ya lo tenía pagado", "de otro, y ya no vale")
            return states.filterKeys { it != "comprobando" }
                .map { (name, state) ->
                    val level = (state.reading as? Reading.Mine)?.envelope?.level
                    Sample<Any>(name, controls = if (name in over) 1 else if (level == null) 2 else 3, state)
                }
                .inBothLanguages()
        }
    }
}
