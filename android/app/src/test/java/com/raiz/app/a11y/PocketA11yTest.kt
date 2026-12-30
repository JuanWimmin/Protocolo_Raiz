package com.raiz.app.a11y

import androidx.compose.runtime.Composable
import com.raiz.app.R
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.pocket.PocketStage
import com.raiz.app.ui.i18n.UiText
import com.raiz.app.ui.i18n.toUiText
import com.raiz.app.ui.pocket.Cost
import com.raiz.app.ui.pocket.EnvelopeContent
import com.raiz.app.ui.pocket.EnvelopeUiState
import com.raiz.app.ui.pocket.HomeLine
import com.raiz.app.ui.pocket.OfflineHomeRow
import com.raiz.app.ui.pocket.OfflineLogoutDialog
import com.raiz.app.ui.pocket.OfflinePayActions
import com.raiz.app.ui.pocket.OfflinePayContent
import com.raiz.app.ui.pocket.OfflinePayState
import com.raiz.app.ui.pocket.PocketActions
import com.raiz.app.ui.pocket.PocketContent
import com.raiz.app.ui.pocket.PocketSamples
import com.raiz.app.ui.pocket.PocketSamples.doubtful
import com.raiz.app.ui.pocket.PocketSamples.envelopeState
import com.raiz.app.ui.pocket.PocketSamples.everyState
import com.raiz.app.ui.pocket.PocketSamples.five
import com.raiz.app.ui.pocket.PocketSamples.newForm
import com.raiz.app.ui.pocket.PocketSamples.nextDay
import com.raiz.app.ui.pocket.PocketSamples.one
import com.raiz.app.ui.pocket.PocketSamples.payState
import com.raiz.app.ui.pocket.PocketSamples.pocketState
import com.raiz.app.ui.pocket.PocketSamples.rebooted
import com.raiz.app.ui.pocket.PocketSamples.stranger
import com.raiz.app.ui.pocket.PocketSamples.threeDaysLater
import com.raiz.app.ui.pocket.PocketSamples.waiting
import com.raiz.app.ui.pocket.PocketUiState
import com.raiz.app.ui.pocket.PocketWork
import com.raiz.app.ui.pocket.Risk
import com.raiz.app.ui.pocket.RiskDialog
import com.raiz.app.ui.pocket.RisksScreen
import com.raiz.app.ui.pocket.SentState
import com.raiz.app.ui.pocket.Unfinished
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.ParameterizedRobolectricTestRunner.Parameters

/** Las pantallas de quien paga sin señal. Las de carga no tienen nada que pulsar. */
@RunWith(ParameterizedRobolectricTestRunner::class)
class PocketA11yTest(private val sample: Sample<Any>, language: AppLanguage) {

    @get:Rule
    val screen = ScreenRule(language)

    @Test
    fun `lo que se puede pulsar tiene texto o descripcion`() = screen.assertLabeled("pago sin señal", sample) { Show(it) }

    @Composable
    private fun Show(state: Any) {
        when (state) {
            is PocketUiState -> PocketContent(state, PocketActions())
            is OfflinePayState -> OfflinePayContent(state, OfflinePayActions())
            is EnvelopeUiState -> EnvelopeContent(state, onDone = {}, onTransaction = {})
            is HomeLine -> OfflineHomeRow(state, onClick = {})
            is Unfinished -> OfflineLogoutDialog(state, onStay = {}, onLeave = {})
            is Risk -> RiskDialog(state, onClose = {})
            RISKS -> RisksScreen(onBack = {})
            else -> error("$state")
        }
    }

    companion object {
        private val rejected = one.copy(stage = PocketStage.REJECTED, receipts = emptyList())
        private val lost = UiText.Resource(R.string.pocket_sent_lost_text)
        private val old = one.copy(terms = one.terms.copy(pocketId = "ab".repeat(32)))
        private val promised = PocketSamples.sent(0, old.terms.cap).copy(pocketId = old.terms.pocketId)

        private val POCKET = listOf<Sample<Any>>(
            Sample("no se puede leer lo guardado", controls = 1, PocketUiState(blocked = RaizErrorCode.OFFLINE_STORE_UNREADABLE.toUiText())),
            Sample("el teléfono no sirve", controls = 1, pocketState(pocket = null).copy(supported = false)),
            Sample("separar dinero", controls = 5, newForm),
            Sample("separar cinco", controls = 5, newForm.copy(form = newForm.form.copy(count = 5))),
            Sample("preguntando cuánto", controls = 5, newForm.copy(form = PocketSamples.form.copy(cost = Cost.Asking))),
            Sample("sin internet para separar", controls = 5, newForm.copy(form = PocketSamples.form.copy(cost = PocketSamples.failed))),
            Sample("separando", controls = 1, newForm.copy(work = PocketWork.OPENING)),
            Sample("no se sabe si se separó", controls = 3, pocketState(doubtful)),
            Sample("no se sabe si se separó, y casi no queda plazo", controls = 2, pocketState(doubtful, now = nextDay)),
            Sample("sin recibos", controls = 3, pocketState(one.copy(stage = PocketStage.OPEN, receipts = emptyList()))),
            Sample("rechazado", controls = 3, pocketState(rejected)),
            Sample("rechazado, tres días después", controls = 3, pocketState(rejected, now = threeDaysLater)),
            Sample("listo", controls = 3, pocketState()),
            Sample("con pagos de todas las clases", controls = 11, pocketState(five, sent = everyState.values.toList(), left = 4)),
            Sample("recién reiniciado", controls = 3, pocketState(now = rebooted)),
            Sample("con otro bolsillo", controls = 5, pocketState(others = listOf(old))),
            Sample("con otro bolsillo, y todo prometido", controls = 5, pocketState(sent = listOf(promised), others = listOf(old))),
            Sample("gastado", controls = 4, pocketState(sent = listOf(waiting), left = 0)),
            Sample("recuperando", controls = 2, pocketState(left = 0, now = threeDaysLater).copy(work = PocketWork.REFUNDING)),
        )

        private val PAY = listOf<Sample<Any>>(
            Sample("sin pagos listos", controls = 1, payState().copy(left = 0, problem = lost)),
            Sample("elegir comercio", controls = 3, payState(payee = null)),
            Sample("sin lista de comercios", controls = 1, payState(payee = null).copy(merchants = emptyList())),
            Sample("pagar", controls = 4, payState()),
            Sample("pagar sin aporte", controls = 4, payState().copy(wantsToContribute = false)),
            Sample("por encima del tope", controls = 4, payState(amount = "27")),
            Sample("comercio desconocido", controls = 5, payState(stranger)),
            Sample("firma a medias", controls = 4, payState().copy(prepared = everyState.getValue(SentState.UNFINISHED))),
            Sample("con un pago sin cobrar", controls = 5, payState().copy(waiting = listOf(waiting))),
            Sample("con varios pagos sin cobrar", controls = 5, payState().copy(waiting = listOf(waiting, PocketSamples.sent(1, 32_000_000)))),
        )

        private val ENVELOPES = everyState.map { (state, payment) ->
            Sample<Any>("pago $state", controls = if (state == SentState.COLLECTED) 2 else 1, envelopeState(payment))
        } + listOf<Sample<Any>>(
            Sample("QR con el plazo de pagar pasado", controls = 1, envelopeState(waiting, now = nextDay)),
            Sample("QR recién reiniciado el teléfono", controls = 1, envelopeState(waiting, now = rebooted)),
            Sample("pago OVERDUE", controls = 1, envelopeState(waiting, now = threeDaysLater)),
            Sample("pago que no está", controls = 1, EnvelopeUiState(loading = false)),
        )

        private val HOME = listOf(
            HomeLine.None, HomeLine.Ready(1, 260_000_000), HomeLine.Ready(5, 260_000_000), HomeLine.Ready(1, 260_000_000, mayBeLate = true),
            HomeLine.Refund(265_200_000), HomeLine.Doubtful, HomeLine.NoReceipts, HomeLine.Rejected, HomeLine.Late, HomeLine.Spent,
        ).map { Sample<Any>("fila de Inicio, $it", controls = 1, it) }

        private val LOGOUT = listOf<Sample<Any>>(
            Sample("cerrar sesión con un bolsillo", controls = 2, Unfinished(pockets = 1, inPockets = 137_700_000)),
            Sample("cerrar sesión con todo", controls = 2, Unfinished(2, 402_900_000, 265_200_000, sent = 2, 250_000_000, received = 3, 125_000_000)),
        )

        private const val RISKS = "lo que conviene saber"
        private val EXPLAINED = listOf<Sample<Any>>(Sample(RISKS, controls = 1, RISKS), Sample("un riesgo solo", controls = 1, Risk.REUSE))

        @JvmStatic
        @Parameters(name = "{0} · {1}")
        fun parameters(): List<Array<Any>> = (POCKET + PAY + ENVELOPES + HOME + LOGOUT + EXPLAINED).inBothLanguages()
    }
}
