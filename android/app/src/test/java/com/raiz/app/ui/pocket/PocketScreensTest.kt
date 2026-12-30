package com.raiz.app.ui.pocket

import android.content.ClipboardManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.raiz.app.R
import com.raiz.app.a11y.AppLanguage
import com.raiz.app.a11y.BogotaTime
import com.raiz.app.a11y.ScreenRule
import com.raiz.app.data.pocket.AttestationLevel
import com.raiz.app.data.pocket.PocketStage
import com.raiz.app.data.pocket.SentEnvelope
import com.raiz.app.data.pocket.Settlement
import com.raiz.app.ui.i18n.UiText
import com.raiz.app.ui.pocket.PocketSamples.collected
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
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Lo que se lee en las pantallas de quien paga sin señal. Los textos son los que aprobó quien opera. */
@RunWith(RobolectricTestRunner::class)
class PocketScreensTest {

    @get:Rule
    val screen = ScreenRule(AppLanguage.SPANISH)

    @get:Rule
    val time = BogotaTime()

    private fun show(state: PocketUiState, actions: PocketActions = PocketActions()) = screen.show { PocketContent(state, actions) }

    private fun show(state: OfflinePayState, actions: OfflinePayActions = OfflinePayActions()) = screen.show { OfflinePayContent(state, actions) }

    private fun show(state: EnvelopeUiState, onTransaction: (String) -> Unit = {}) = screen.show { EnvelopeContent(state, {}, onTransaction) }

    private fun assertReads(vararg expected: String) = screen.assertReads(*expected)

    private fun assertSilent(vararg unexpected: String) = screen.assertSilent(*unexpected)

    private fun button(text: String) = screen.compose.onNodeWithText(text)

    private fun copied(): String? =
        screen.compose.activity.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text?.toString()

    // ── Separar dinero ──────────────────────────────────────────────────────────────────────

    @Test
    fun `antes de separar se ve cuanto, hasta cuando y que no se podra usar`() {
        var opened = 0
        show(newForm, PocketActions(onOpen = { opened++ }))
        assertReads(
            "26,52 USDC", "17 ene, 10:00", "19 ene, 0:30", "19 ene, 15:00", "Hasta entonces ese dinero no se puede usar para otra cosa.",
        )
        button("Separar 26,52 USDC").assertIsEnabled().performClick()
        assertEquals(1, opened)
    }

    @Test
    fun `sin la cifra del contrato no hay boton`() {
        show(newForm.copy(form = PocketSamples.form.copy(cost = Cost.Asking)))
        assertReads("Preguntando al contrato…")
        button("Separar dinero").assertIsNotEnabled()
    }

    // ── El bolsillo ─────────────────────────────────────────────────────────────────────────

    /** [TM-PKT-279] Con el dinero en camino no se deja esta pantalla: es la que dice cómo acaba. */
    @Test
    fun `lo que conviene saber se abre antes de separar el dinero y con el bolsillo listo`() {
        var state by mutableStateOf(newForm)
        var opened = 0
        screen.show { PocketContent(state, PocketActions(onRisks = { opened++ })) }
        button("Lo que conviene saber").performClick()
        state = pocketState()
        button("Lo que conviene saber").performClick()
        assertEquals(2, opened)
        state = newForm.copy(work = PocketWork.OPENING)
        button("Lo que conviene saber").assertIsNotEnabled()
        state = pocketState().copy(work = PocketWork.REFUNDING)
        button("Lo que conviene saber").assertIsNotEnabled()
    }

    /** [TM-PKT-132] */
    @Test
    fun `nivel y vencimiento a la vista`() {
        show(pocketState(five, left = 5))
        assertReads(
            "Hasta 26 USDC", "Te quedan 5 pagos.", "Nivel B", "Que se use una sola vez lo controla Android, no el hardware.",
            "17 ene, 5:00", "18 ene, 19:30", "19 ene, 10:00",
        )
        button("Pagar sin señal").assertIsEnabled()
    }

    @Test
    fun `el nivel A dice lo que controla el hardware`() {
        val receipts = one.receipts.map { it.copy(receipt = it.receipt.copy(level = AttestationLevel.A)) }
        show(pocketState(one.copy(receipts = receipts)))
        assertReads("Nivel A", "es el hardware el que controla que se use una sola vez")
        assertSilent("Nivel B")
    }

    @Test
    fun `el identificador se copia entero`() {
        show(pocketState())
        button("Copiar").performClick()
        assertEquals(one.terms.pocketId, copied())
        assertReads("Copiado")
    }

    /** Si la primera vez no entró, repetirlo separa el dinero, y con los plazos de entonces. */
    @Test
    fun `antes de repetir una apertura dudosa se ve cuanto se separa y hasta cuando sirve`() {
        var resumed = 0
        show(pocketState(doubtful), PocketActions(onResume = { resumed++ }))
        assertReads("26,52 USDC", "17 ene, 5:00", "18 ene, 19:30", "19 ene, 10:00", "Si lo intentas otra vez, no se separa dos veces.")
        // Pudo entrar: si la app se desinstala antes de saberse, ese dinero solo se pide con su identificador.
        button("Copiar").performClick()
        assertEquals(doubtful.terms.pocketId, copied())
        button("Volver a intentarlo").performClick()
        assertEquals(1, resumed)
    }

    /** Se ve así desde una hora antes del plazo hasta horas después, cuando la red dice que no se abrió: el texto vale en los dos casos. */
    @Test
    fun `con menos de una hora para pagar no se ofrece repetirla`() {
        show(pocketState(doubtful, now = Moment(millis = one.times.payUntil - PocketSamples.HOUR + 1)))
        assertReads(
            "17 ene, 5:00", "Para pagar con este bolsillo queda muy poco tiempo, o ninguno.",
            "podrás empezar de nuevo más o menos un día después de haberlo pedido", "Identificador",
        )
        assertSilent("Si lo intentas otra vez")
        button("Volver a intentarlo").assertDoesNotExist()
    }

    /** [TM-PKT-133] */
    @Test
    fun `rechazado por el verificador muestra la fecha del reembolso`() {
        val rejected = one.copy(stage = PocketStage.REJECTED, receipts = emptyList())
        show(pocketState(rejected))
        assertReads("No puedes pagar con este bolsillo", "26,52 USDC", "Podrás recuperarlo el 19 ene, hacia las 10:00. Antes no se puede.")
        button("Recuperar 26,52 USDC").assertIsNotEnabled()
        assertSilent("Pagar sin señal")
    }

    @Test
    fun `cuando se puede, se recupera desde ahi`() {
        val refunded = mutableListOf<String>()
        val rejected = one.copy(stage = PocketStage.REJECTED, receipts = emptyList())
        show(pocketState(rejected, now = threeDaysLater), PocketActions(onRefund = { refunded += it.key }))
        button("Recuperar 26,52 USDC").assertIsEnabled().performClick()
        assertEquals(listOf(rejected.key), refunded)
    }

    /** Lo que ya se prometió a un comercio no vuelve, y no se puede enseñar como si volviera. */
    @Test
    fun `lo que sobra no cuenta lo prometido`() {
        show(pocketState(sent = listOf(waiting), left = 0))
        assertReads("13,77 USDC", "En camino")
        button("Recuperar 13,77 USDC").assertIsNotEnabled()
        button("Separar dinero otra vez").assertIsEnabled()
    }

    @Test
    fun `un bolsillo anterior con dinero sigue a la vista`() {
        val old = one.copy(terms = one.terms.copy(pocketId = "ab".repeat(32)), createdAtMillis = one.createdAtMillis - 4 * 24 * PocketSamples.HOUR)
        show(pocketState(others = listOf(old)))
        assertReads("12 ene")
        assertEquals("el del bolsillo viejo", 1, screen.compose.onAllNodesWithText("Recuperar 26,52 USDC").fetchSemanticsNodes().size)
        // Sin la app, lo que sobra en él solo se puede pedir con su identificador.
        screen.compose.onAllNodesWithText("Copiar")[1].performClick()
        assertEquals(old.terms.pocketId, copied())
    }

    /** [TM-PKT-239] Si el comercio no lo cobra, ese dinero se recupera, y sin la app solo se pide con el identificador. */
    @Test
    fun `de un bolsillo anterior con todo prometido se ve tambien el identificador`() {
        val old = one.copy(terms = one.terms.copy(pocketId = "ab".repeat(32)))
        val promised = PocketSamples.sent(0, old.terms.cap).copy(pocketId = old.terms.pocketId)
        show(pocketState(sent = listOf(promised), others = listOf(old)))
        assertReads("Todo lo que queda en él está prometido.")
        button("Recuperar 0 USDC").assertDoesNotExist()
        screen.compose.onAllNodesWithText("Copiar")[1].performClick()
        assertEquals(old.terms.pocketId, copied())
    }

    @Test
    fun `un bolsillo anterior sin nada dentro ya no sale`() {
        show(pocketState(others = listOf(one.copy(terms = one.terms.copy(pocketId = "ab".repeat(32)), locked = 0))))
        assertSilent("Bolsillo del")
    }

    /** [TM-PKT-134] */
    @Test
    fun `cada pago dice como va, y solo el que no se firmo se puede firmar o descartar`() {
        val taps = mutableListOf<String>()
        val actions = PocketActions(onShow = { taps += "ver" }, onSign = { taps += "firmar" }, onDiscard = { taps += "descartar" })
        show(pocketState(five, sent = everyState.values.mapIndexed { index, it -> it.copy(envelope = it.envelope.copy(keyIndex = index)) }, left = 1), actions)
        assertReads(*everyState.keys.map { screen.compose.activity.getString(it.label) }.toTypedArray())
        assertReads(*everyState.keys.map { screen.compose.activity.getString(it.text) }.toTypedArray())
        // Uno solo de cada botón: el del pago a medias.
        button("Firmar").performClick()
        button("Descartar").performClick()
        button("En camino").performClick()
        assertEquals(listOf("firmar", "descartar", "ver"), taps)
    }

    /** [TM-PKT-172] Lo que se firmaría lleva aporte: sin verlo, «Firmar» escondería una parte del precio. */
    @Test
    fun `un pago sin terminar enseña tambien su aporte`() {
        val unfinished = everyState.getValue(SentState.UNFINISHED)
        show(pocketState(five, sent = listOf(unfinished), left = 4))
        assertReads("12,5 USDC", "y 0,25 USDC de aporte al territorio")
    }

    @Test
    fun `sin aporte no se habla de el`() {
        val unfinished = everyState.getValue(SentState.UNFINISHED)
        show(pocketState(five, sent = listOf(unfinished.copy(envelope = unfinished.envelope.copy(contribute = false))), left = 4))
        assertReads("Sin terminar", "12,5 USDC")
        assertSilent("de aporte al territorio")
    }

    /** [TM-PKT-173] */
    @Test
    fun `con el plazo pasado se dice, y hasta cuando se puede cobrar lo que va en camino`() {
        show(pocketState(sent = listOf(waiting), left = 0, now = nextDay))
        assertReads("Se acabó el plazo para pagar con tu bolsillo.", "En camino", "El comercio puede cobrar hasta", "18 ene, 19:30")
        button("Pagar sin señal").assertDoesNotExist()
    }

    /** Si el comercio no lo cobra, ese dinero vuelve, y sin la app solo se pide con el identificador. */
    @Test
    fun `con todo prometido, el identificador sigue a la vista`() {
        show(pocketState(sent = listOf(PocketSamples.sent(0, one.terms.cap)), left = 0))
        assertReads("Identificador")
        button("Recuperar 0 USDC").assertDoesNotExist()
    }

    /** [TM-PKT-174] No se sabe si el plazo pasó: ni se promete ni se impide. */
    @Test
    fun `recien reiniciado el telefono, el bolsillo no dice que esta listo`() {
        show(pocketState(now = rebooted))
        assertReads(screen.compose.activity.getString(R.string.pocket_pay_no_clock))
        assertSilent("Listo para pagar")
        assertEquals("el título y el botón", 2, screen.compose.onAllNodesWithText("Pagar sin señal").fetchSemanticsNodes().size)
    }

    // ── Pagar ───────────────────────────────────────────────────────────────────────────────

    /** [TM-PKT-135] */
    @Test
    fun `antes de firmar se ve a quien, cuanto, el aporte y quien lo calculo`() {
        var signed: OfflinePayment? = null
        show(payState(), OfflinePayActions(onSign = { signed = it }))
        assertReads(
            "Panadería Ejemplo", "12,5 USDC", "0,25 USDC", "12,75 USDC",
            "Calculado en este teléfono. La cifra definitiva la da el contrato al cobrarse.",
            "Sin señal no da puntos.",
        )
        screen.compose.onNode(isToggleable()).assertIsOn()
        button("Firmar y mostrar el QR").performClick()
        assertEquals("se firma lo que se ve", OfflinePayment(PocketSamples.payee, 125_000_000, contribute = true), signed)
    }

    @Test
    fun `con el aporte apagado, el total es el precio`() {
        show(payState().copy(wantsToContribute = false))
        screen.compose.onNode(isToggleable()).assertIsOff()
        assertReads("0 USDC")
        assertSilent("12,75", "0,25")
    }

    @Test
    fun `por encima del tope se dice cual es`() {
        show(payState(amount = "27"))
        assertReads("26 USDC")
        button("Firmar y mostrar el QR").assertIsNotEnabled()
    }

    @Test
    fun `si los contratos cobran otro aporte, el interruptor lo dice y no se mueve`() {
        show(payState().copy(pocket = one.copy(contributionChanged = true)))
        assertReads("El aporte cambió")
        screen.compose.onNode(isToggleable()).assertIsOff().assertIsNotEnabled()
        button("Firmar y mostrar el QR").assertIsEnabled()
    }

    @Test
    fun `sin saber la hora de la red se avisa, y se puede pagar`() {
        show(payState().copy(now = rebooted))
        assertReads(screen.compose.activity.getString(R.string.pocket_pay_no_clock))
        button("Firmar y mostrar el QR").assertIsEnabled()
    }

    @Test
    fun `un comercio desconocido enseña su direccion y pide un si`() {
        show(payState(stranger))
        assertReads(screen.compose.activity.getString(R.string.pocket_pay_unknown_title))
        assertEquals("una vez", 1, screen.compose.onAllNodesWithText(stranger.title).fetchSemanticsNodes().size)
        button("Firmar y mostrar el QR").assertIsNotEnabled()
    }

    /** [TM-PKT-283] */
    @Test
    fun `antes de firmar otro al mismo comercio se avisa, y se puede ver el que ya tiene`() {
        val opened = mutableListOf<SentEnvelope>()
        show(payState().copy(waiting = listOf(waiting)), OfflinePayActions(onShow = { opened += it }))
        assertReads(
            "Ya le firmaste un pago a este comercio",
            "Son 12,5 USDC, y aún no consta que lo haya cobrado. Si no le salió, enséñale el mismo QR: no se cobra dos veces. Si firmas otro, puede cobrar los dos.",
        )
        button("Firmar y mostrar el QR").assertIsEnabled()
        button("Ver ese QR").performClick()
        assertEquals(listOf(waiting), opened)
    }

    @Test
    fun `si tiene varios se dice cuanto suman, y se ven en Mis sobres`() {
        var opened = 0
        show(payState().copy(waiting = listOf(PocketSamples.sent(1, 32_000_000), waiting)), OfflinePayActions(onPocket = { opened++ }))
        assertReads("Ya le firmaste 2 pagos a este comercio", "Suman 15,7 USDC, y aún no consta que los haya cobrado.", "Si firmas otro, puede cobrarlos todos.")
        assertSilent("Ver ese QR")
        button("Ver mis sobres").performClick()
        assertEquals(1, opened)
    }

    @Test
    fun `sin elegir ese comercio no hay aviso, y mientras se firma no se va a otro QR`() {
        var state by mutableStateOf(payState(payState().merchants[1]).copy(waiting = listOf(waiting)))
        screen.show { OfflinePayContent(state, OfflinePayActions()) }
        assertSilent("Ya le firmaste")
        state = payState().copy(waiting = listOf(waiting), signing = true)
        button("Ver ese QR").assertIsNotEnabled()
    }

    /** Si la firma se perdió con la última llave, la pantalla se queda sin pagos: tiene que decir por qué. */
    @Test
    fun `al quedarse sin pagos se dice que paso con el ultimo`() {
        show(payState().copy(left = 0, problem = UiText.Resource(R.string.pocket_sent_lost_text)))
        assertReads("No tienes pagos listos", "No se guardó la firma. Ese dinero se recupera con lo que sobre.")
    }

    // ── El QR y después ─────────────────────────────────────────────────────────────────────

    /** [TM-PKT-136] */
    @Test
    fun `la frase de la promesa sale donde toca`() {
        show(envelopeState(waiting))
        assertReads("Es una promesa firmada", "Todavía no es dinero confirmado: lo será cuando el comercio la cobre.", "12,5 USDC", "0,25 USDC")
        assertSilent("Cobrado", "raiz:sobre")
        screen.compose.onNode(hasContentDescription("QR", substring = true)).assertExists()
    }

    @Test
    fun `cobrado ya no es una promesa, y sus cifras son las del contrato`() {
        var opened = ""
        show(envelopeState(collected)) { opened = it }
        assertReads("Cobrado", "12,5 USDC", "0,25 USDC", "12,75 USDC", "13,77 USDC")
        assertSilent("promesa")
        button("Ver la transacción").performClick()
        assertEquals(PocketSamples.TX_HASH, opened)
    }

    /** [TM-PKT-137] */
    @Test
    fun `si el contrato puso otro aporte, se ve el suyo y se dice cual era el otro`() {
        show(envelopeState(collected.copy(settlement = Settlement.Collected(PocketSamples.TX_HASH, ledger = 1, contribution = 3_750_000))))
        assertReads("0,375 USDC", "12,875 USDC", "0,25 USDC")
    }

    @Test
    fun `lo que no se cobro dice que paso, y no enseña un QR`() {
        show(envelopeState(everyState.getValue(SentState.EXPIRED), now = threeDaysLater))
        assertReads("No se cobró", "26,52 USDC")
        assertSilent("Es una promesa firmada")
        assertEquals(0, screen.compose.onAllNodes(hasContentDescription("QR", substring = true)).fetchSemanticsNodes().size)
    }

    /** [TM-PKT-175] */
    @Test
    fun `entre los dos plazos el QR sigue, y se dice hasta cuando vale`() {
        show(envelopeState(waiting, now = nextDay))
        assertReads("El comercio todavía puede cobrarlo con internet, hasta el 18 ene, 19:30.", "Es una promesa firmada")
        screen.compose.onNode(hasContentDescription("QR", substring = true)).assertExists()
    }

    /** La hora se cuenta con la red más rápida, así que puede pasar antes que el plazo. */
    @Test
    fun `pasada esa hora, no se dice que todavia se puede cobrar`() {
        show(envelopeState(waiting, now = nextDay.copy(millis = one.times.redeemUntil)))
        assertReads("el plazo para cobrarlo pudo acabar ya", "Es una promesa firmada")
        assertSilent("todavía puede cobrarlo")
    }

    /** Quien crea que ya no vale paga otra vez, y el comercio puede cobrar los dos. */
    @Test
    fun `recien reiniciado el telefono, el QR dice que con internet aun se puede cobrar`() {
        show(envelopeState(waiting, now = rebooted))
        assertReads("Si pasó, el comercio no lo aceptará sin señal, pero con internet todavía puede cobrarlo.")
    }

    /** [TM-PKT-176] */
    @Test
    fun `sin saber si se cobro a tiempo, no se enseña un QR que no sirve ni se promete su dinero`() {
        show(envelopeState(waiting, now = threeDaysLater))
        assertReads("Plazo acabado", "Ya no se puede cobrar.", "13,77 USDC")
        assertSilent("Es una promesa firmada", "26,52")
        assertEquals(0, screen.compose.onAllNodes(hasContentDescription("QR", substring = true)).fetchSemanticsNodes().size)
    }

    // ── Cerrar la sesión ────────────────────────────────────────────────────────────────────

    /** [TM-PKT-138] */
    @Test
    fun `cerrar la sesion con dinero sin mover avisa, y no lo impide`() {
        val taps = mutableListOf<String>()
        val unfinished = Unfinished(
            pockets = 1, inPockets = 137_700_000, doubtful = 265_200_000, sent = 1, promised = 75_000_000, received = 1, toCollect = 125_000_000,
        )
        screen.show { OfflineLogoutDialog(unfinished, { taps += "quedarse" }, { taps += "salir" }) }
        assertReads(
            "13,77 USDC", "Quizá 26,52 USDC", "Un pago tuyo de 7,5 USDC", "Un pago por cobrar de 12,5 USDC",
            "Todo se queda guardado y cifrado en este teléfono.", "Si desinstalas la app, se pierde lo que falta por cobrar.",
        )
        button("Quedarme").performClick()
        button("Cerrar sesión").performClick()
        assertEquals(listOf("quedarse", "salir"), taps)
    }
}
