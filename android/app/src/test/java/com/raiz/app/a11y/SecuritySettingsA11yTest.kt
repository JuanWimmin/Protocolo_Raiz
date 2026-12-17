package com.raiz.app.a11y

import com.raiz.app.ui.profile.SecuritySettingsCard
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.ParameterizedRobolectricTestRunner.Parameters

/** El interruptor del bloqueo, en la configuración del perfil. */
@RunWith(ParameterizedRobolectricTestRunner::class)
class SecuritySettingsA11yTest(private val sample: Sample<Boolean>, language: AppLanguage) {

    @get:Rule
    val screen = ScreenRule(language)

    @Test
    fun `lo que se puede pulsar tiene texto o descripcion`() = screen.assertLabeled("bloqueo", sample) { enabled ->
        SecuritySettingsCard(enabled = enabled, available = true, onToggle = {})
    }

    companion object {
        private val STATES = listOf(Sample("apagado", controls = 1, state = false), Sample("encendido", controls = 1, state = true))

        @JvmStatic
        @Parameters(name = "{0} · {1}")
        fun parameters(): List<Array<Any>> = STATES.inBothLanguages()
    }
}
