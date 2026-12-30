package com.raiz.app.a11y

import androidx.compose.runtime.Composable
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.pocket.MerchantStanding
import com.raiz.app.ui.cobros.CobrosContent
import com.raiz.app.ui.cobros.CobrosUiState
import com.raiz.app.ui.cobros.CollectSamples
import com.raiz.app.ui.cobros.CollectSamples.cobros
import com.raiz.app.ui.cobros.CollectSamples.cobrosFailed
import com.raiz.app.ui.cobros.CollectSamples.cobrosWithSale
import com.raiz.app.ui.cobros.CollectSamples.emptyInbox
import com.raiz.app.ui.cobros.CollectSamples.everyPromise
import com.raiz.app.ui.cobros.CollectSamples.fullInbox
import com.raiz.app.ui.cobros.EnvelopeList
import com.raiz.app.ui.cobros.InboxState
import com.raiz.app.ui.cobros.PromiseActions
import com.raiz.app.ui.cobros.PromiseContent
import com.raiz.app.ui.cobros.PromiseUiState
import com.raiz.app.ui.i18n.toUiText
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.ParameterizedRobolectricTestRunner.Parameters

/** Los pagos sin señal en Cobros, su lista y cómo va cada uno. */
@RunWith(ParameterizedRobolectricTestRunner::class)
class EnvelopeInboxA11yTest(private val sample: Sample<Any>, language: AppLanguage) {

    @get:Rule
    val screen = ScreenRule(language)

    @Test
    fun `lo que se puede pulsar tiene texto o descripcion`() = screen.assertLabeled("pagos por cobrar", sample) { Show(it) }

    @Composable
    private fun Show(state: Any) {
        when (state) {
            is Pair<*, *> -> CobrosContent(state.first as CobrosUiState, state.second as InboxState)
            is InboxState -> EnvelopeList(state, onPromise = {})
            is PromiseUiState -> PromiseContent(state, PromiseActions())
            else -> error("$state")
        }
    }

    companion object {
        private val blocked = InboxState(blocked = RaizErrorCode.OFFLINE_STORE_UNREADABLE.toUiText())

        private val COBROS = listOf<Sample<Any>>(
            Sample("Cobros sin pagos sin señal", controls = 3, cobros to emptyInbox),
            Sample("Cobros con uno de cada", controls = 6, cobros to fullInbox),
            Sample("Cobros sin internet", controls = 6, cobrosFailed to fullInbox),
            Sample("Cobros con una venta", controls = 4, cobrosWithSale to emptyInbox),
            Sample("Cobros sin poder leer lo guardado", controls = 3, cobros to blocked),
            Sample("Cobros de quien no es comercio", controls = 3, cobros to emptyInbox.copy(standing = MerchantStanding.NOT_A_MERCHANT)),
        )

        private val LIST = listOf<Sample<Any>>(
            Sample("la lista con uno de cada", controls = 4, fullInbox),
            Sample("la lista vacía", controls = 0, emptyInbox),
            Sample("la lista, sin poder leerla", controls = 0, blocked),
        )

        private val PROMISES = everyPromise.keys.map { Sample<Any>("pago $it", controls = 1, CollectSamples.promise(it)) } + listOf<Sample<Any>>(
            Sample("pago que no está", controls = 1, PromiseUiState(loading = false)),
            Sample("pago sin internet", controls = 2, CollectSamples.promise("en camino").copy(problem = RaizErrorCode.NETWORK_ERROR.toUiText())),
        )

        @JvmStatic
        @Parameters(name = "{0} · {1}")
        fun parameters(): List<Array<Any>> = (COBROS + LIST + PROMISES).inBothLanguages()
    }
}
