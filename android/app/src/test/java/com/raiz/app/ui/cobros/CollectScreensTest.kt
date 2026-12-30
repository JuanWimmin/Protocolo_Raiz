package com.raiz.app.ui.cobros

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.raiz.app.R
import com.raiz.app.a11y.AppLanguage
import com.raiz.app.a11y.BogotaTime
import com.raiz.app.a11y.ScreenRule
import com.raiz.app.data.pocket.AttestationLevel
import com.raiz.app.data.pocket.IncomingEnvelope
import com.raiz.app.data.pocket.MerchantStanding
import com.raiz.app.data.pocket.Reading
import com.raiz.app.data.pocket.ReceivedEnvelope
import com.raiz.app.data.pocket.Refusal
import com.raiz.app.ui.cobros.CollectSamples.cobros
import com.raiz.app.ui.cobros.CollectSamples.cobrosFailed
import com.raiz.app.ui.cobros.CollectSamples.cobrosWithSale
import com.raiz.app.ui.cobros.CollectSamples.collectedPromise
import com.raiz.app.ui.cobros.CollectSamples.emptyInbox
import com.raiz.app.ui.cobros.CollectSamples.fullInbox
import com.raiz.app.ui.cobros.CollectSamples.inbox
import com.raiz.app.ui.cobros.CollectSamples.promise
import com.raiz.app.ui.cobros.CollectSamples.reading
import com.raiz.app.ui.cobros.CollectSamples.refused
import com.raiz.app.ui.cobros.CollectSamples.waiting
import com.raiz.app.ui.cobros.CollectSamples.withKey
import com.raiz.app.ui.pocket.PocketSamples.TX_HASH
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** Lo que se lee en las pantallas de quien cobra sin señal. Los textos son los que aprobó quien opera. */
@RunWith(RobolectricTestRunner::class)
class CollectScreensTest {

    @get:Rule
    val screen = ScreenRule(AppLanguage.SPANISH)

    @get:Rule
    val time = BogotaTime()

    private fun show(state: ReceiveState, actions: ReceiveActions = ReceiveActions()) = screen.show { ReceiveContent(state, actions) }

    private fun show(state: PromiseUiState, actions: PromiseActions = PromiseActions()) = screen.show { PromiseContent(state, actions) }

    private fun button(text: String) = screen.compose.onNodeWithText(text)

    // ── Recién escaneado ────────────────────────────────────────────────────────────────────

    @Test
    fun `mientras se comprueba se dice`() {
        // El círculo no para: con el reloj suelto, el test no acabaría.
        screen.compose.mainClock.autoAdvance = false
        show(reading("comprobando"))
        screen.assertReads("Comprobando el pago…")
    }

    /** [TM-PKT-195] */
    @Test
    fun `antes de aceptar se ve que es una promesa, y hasta cuando se puede cobrar`() {
        val accepted = mutableListOf<IncomingEnvelope>()
        val state = reading("sin señal")
        show(state, ReceiveActions(onAccept = { accepted += it }))
        screen.assertReads(
            "Sin señal", "Comprobado en este teléfono", "La firma y el recibo de RAÍZ son buenos", "Es para tu comercio",
            "¿Es el monto de la venta?", "12,5 USDC", "18 ene, 9:30", "La hora es una estimación de este teléfono, no una garantía.", "Nivel B",
            "Es una promesa firmada, no dinero confirmado.", "abre la app con internet antes de esa hora",
        )
        screen.assertSilent("En Mis cobros habías puesto")
        button("Aceptar 12,5 USDC").performClick()
        assertEquals("se acepta lo que se ve", listOf((state.reading as Reading.Mine).envelope), accepted)
    }

    @Test
    fun `con señal se dice que lo comprobo la red, y que hay que esperar a que se cobre`() {
        show(reading("con señal"))
        screen.assertReads(
            "Comprobado en la red", "El contrato lo acepta: se puede cobrar",
            "Al aceptarla, RAÍZ intenta cobrarla en seguida. Espera a ver «Cobrado».",
        )
        screen.assertSilent("Sin señal", "Comprobado en este teléfono")
    }

    /** [TM-PKT-270] Quien cobra decide si se fía antes de aceptarlo. */
    @Test
    fun `el nivel del telefono de quien paga se ve antes de aceptar`() {
        show(reading("sin señal").copy(reading = Reading.Mine(CollectSamples.offline.copy(level = AttestationLevel.A))))
        screen.assertReads("Teléfono de quien paga", "Nivel A")
        screen.assertSilent("Nivel B")
    }

    /** [TM-PKT-280] «Nivel B» no le dice nada a quien cobra, y saberlo le sirve antes de aceptar. */
    @Test
    fun `tocar el nivel cuenta que quiere decir, sin aceptar el pago`() {
        val accepted = mutableListOf<IncomingEnvelope>()
        show(reading("sin señal"), ReceiveActions(onAccept = { accepted += it }))
        button("Nivel B").performClick()
        screen.assertReads("Sin señal no se sabe si un pago ya se usó", "En el nivel B lo controla Android")
        button("Entendido").performClick()
        screen.assertSilent("En el nivel B lo controla Android")
        assertEquals(emptyList<IncomingEnvelope>(), accepted)
        button("Aceptar 12,5 USDC").assertIsEnabled()
    }

    /** De un recibo que no se pudo comprobar no se cree nada. */
    @Test
    fun `sin nivel comprobado no se dice ninguno`() {
        show(reading("con señal y sin nivel"))
        screen.assertSilent("Nivel A", "Nivel B", "Teléfono de quien paga")
        screen.assertReads("18 ene, 9:30")
    }

    @Test
    fun `si el monto es otro se avisa, y no hay que aceptarlo`() {
        var closed = 0
        show(reading("con otro monto en Cobros"), ReceiveActions(onClose = { closed++ }))
        screen.assertReads("En Mis cobros habías puesto 13 USDC. Este pago es de 12,5 USDC.")
        button("No es ese monto").performClick()
        assertEquals(1, closed)
    }

    @Test
    fun `si no se pudo guardar se dice que no se hizo nada`() {
        show(reading("sin poder guardarlo"))
        screen.assertReads("El teléfono no pudo guardarlo, así que no se hizo nada.")
    }

    @Test
    fun `si no se pudo comprobar se dice por que, y se puede repetir`() {
        var checks = 0
        show(reading("sin poder leer lo guardado"), ReceiveActions(onCheck = { checks++ }))
        screen.assertReads("Pago sin señal", RuntimeEnvironment.getApplication().getString(R.string.error_offline_store_unreadable))
        button("Volver a comprobar").performClick()
        assertEquals(1, checks)
    }

    @Test
    fun `mientras se guarda no se puede tocar nada mas`() {
        show(reading("sin señal").copy(working = true))
        button("No es ese monto").assertIsNotEnabled()
    }

    @Test
    fun `el que ya se acepto lleva a ver como va`() {
        val seen = mutableListOf<ReceivedEnvelope>()
        show(reading("ya aceptado"), ReceiveActions(onPromise = { seen += it }))
        screen.assertReads("Ya habías aceptado este pago", "Este teléfono lo aceptó hoy a las 14:32. No es un pago nuevo.", "En camino")
        button("Ver cómo va").performClick()
        assertEquals(listOf(waiting), seen)
    }

    /** Un QR viejo se puede enseñar otra vez: «ya se cobró» no quiere decir que esta venta esté pagada. */
    @Test
    fun `el que ya se cobro no se da por pagado`() {
        show(reading("ya cobrado"))
        screen.assertReads("Este pago ya se cobró", "Puede ser el QR de otra venta.")
    }

    @Test
    fun `el de otro ya cobrado dice que le llego`() {
        show(reading("ya cobrado, de otro"))
        screen.assertReads("Era para otro comercio, y ya le llegó.")
    }

    // ── Lo que no se acepta ─────────────────────────────────────────────────────────────────

    @Test
    fun `uno que no vale se rechaza, y se escanea otro`() {
        var scans = 0
        show(refused(Refusal.SIGNATURE), ReceiveActions(onScan = { scans++ }))
        screen.assertReads("No aceptes este pago", "La firma del pago no vale.", "Pide que te paguen de otra forma.")
        button("Escanear otro QR").performClick()
        assertEquals(1, scans)
    }

    /** Puede ser bueno: no se manda a quien paga a pagar otra vez. */
    @Test
    fun `si este telefono no puede saberlo, se comprueba otra vez`() {
        var checks = 0
        show(refused(Refusal.NO_ESTIMATE), ReceiveActions(onCheck = { checks++ }))
        screen.assertReads("Falta comprobarlo con internet", "Este teléfono se reinició", "Mientras tanto, no lo des por pagado.")
        screen.assertSilent("No aceptes este pago")
        button("Volver a comprobar").performClick()
        assertEquals(1, checks)
    }

    @Test
    fun `si el problema es la cuenta se dice como arreglarla`() {
        show(refused(Refusal.CANNOT_RECEIVE))
        screen.assertReads("Tu cuenta no puede cobrarlo", "Actívalo en Inicio y vuelve a escanear el QR.")
        screen.assertSilent("No aceptes este pago")
    }

    // ── El de otro comercio ─────────────────────────────────────────────────────────────────

    /** [TM-PKT-196] */
    @Test
    fun `antes de ayudar se ve a quien le llega el dinero`() {
        var helps = 0
        show(reading("de otro comercio"), ReceiveActions(onHelp = { helps++ }))
        screen.assertReads(
            "Este pago es para otro comercio", "12,5 USDC", "para Panadería Ejemplo", "El dinero le llega a ese comercio, no a ti",
            "No te cuesta nada", "En este teléfono no se guarda",
        )
        button("Cobrarlo para Panadería Ejemplo").performClick()
        assertEquals(1, helps)
    }

    @Test
    fun `cobrado para otro enseña su transaccion`() {
        val opened = mutableListOf<String>()
        show(reading("cobrado para otro"), ReceiveActions(onTransaction = { opened += it }))
        screen.assertReads("Cobrado para Panadería Ejemplo", "El dinero ya le llegó.")
        button("Ver la transacción").performClick()
        assertEquals(listOf(TX_HASH), opened)
    }

    @Test
    fun `enviado para otro no dice cobrado`() {
        show(reading("enviado para otro"))
        screen.assertReads("Enviado a la red", "La red todavía no lo muestra.", "Mirar otra vez")
        screen.assertSilent("Cobrado")
    }

    // ── Cómo va ─────────────────────────────────────────────────────────────────────────────

    private fun qr() = screen.compose.onNode(hasContentDescription("Código QR del pago, para cobrarlo desde otro teléfono"))

    private fun top(text: String) = screen.compose.onNode(hasText(text, substring = true)).fetchSemanticsNode().boundsInRoot.top

    /** [TM-PKT-197] */
    @Test
    fun `en camino se ve el QR, y que lo puede cobrar otro telefono`() {
        var tries = 0
        show(promise("en camino"), PromiseActions(onCollect = { tries++ }))
        screen.assertReads(
            "12,5 USDC", "En camino", "Promesa firmada, no dinero confirmado.", "hoy, 14:32", "18 ene, 9:30 aprox.", "Nivel B",
            "¿Otro teléfono tiene señal?", "El dinero te llega a ti.",
        )
        assertNull("un lector de pantalla no lee los 445 caracteres", qr().fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text))
        assertTrue("primero el QR", qr().fetchSemanticsNode().boundsInRoot.top < top("¿Otro teléfono tiene señal?"))
        button("Intentar cobrar ahora").performClick()
        assertEquals(1, tries)
    }

    @Test
    fun `si este telefono no lo consigue, lo primero es probar con otro`() {
        show(promise("sin respuesta"))
        screen.assertReads("Sin respuesta", "La red no contestó. RAÍZ mira si se cobró antes de volver a intentarlo.")
        assertTrue(top("Prueba con otro teléfono que tenga internet") < qr().fetchSemanticsNode().boundsInRoot.top)
    }

    /** [TM-PKT-224] Con señal y un problema, decir que se cobra al volver la señal es decir que no hay nada que hacer. */
    @Test
    fun `con un problema se dice cual, y no que se cobra solo`() {
        show(promise("con un problema"))
        screen.assertReads("Es una promesa firmada, no dinero confirmado.", "Todavía no se pudo cobrar. Demasiadas solicitudes.", "Prueba con otro teléfono")
        screen.assertSilent("al volver la señal")
    }

    /** Aquí fallaron el servicio y la reserva. En otro teléfono, lo normal es que pase lo mismo. */
    @Test
    fun `si el servicio no puede cobrarlo no se manda a otro telefono`() {
        show(promise("el servicio no puede"))
        screen.assertReads("Todavía no se pudo cobrar. El servicio que los cobra no puede hacerlo por ahora.", "sigue valiendo hasta que acabe su plazo")
        screen.assertSilent("Prueba con otro teléfono", "¿Otro teléfono tiene señal?")
        qr().assertExists()
    }

    /** El dinero llega a la cuenta del comercio: con otro teléfono pasaría lo mismo. */
    @Test
    fun `si su cuenta no puede recibir USDC se dice donde activarlo, y no que pruebe con otro telefono`() {
        show(promise("sin poder recibir USDC"))
        screen.assertReads("Todavía no se pudo cobrar. Tu cuenta no puede recibir USDC: actívalo en Inicio.")
        screen.assertSilent("Prueba con otro teléfono", "¿Otro teléfono tiene señal?")
    }

    /** [TM-PKT-225] La hora es una estimación, y suele quedar tiempo. Lo que se puede arreglar va antes. */
    @Test
    fun `pasada la hora se sigue diciendo que arreglar`() {
        show(promise("sin poder recibir USDC").copy(nowMillis = CollectSamples.COLLECT_BY + 60_000))
        screen.assertReads("Tu cuenta no puede recibir USDC: actívalo en Inicio.")
        screen.assertSilent("el plazo para cobrarlo ya pasó")
    }

    @Test
    fun `si su cuenta ya no es de un comercio se dice que la registre, y no que pruebe con otro telefono`() {
        show(promise("sin su registro de comercio"))
        screen.assertReads("Todavía no se pudo cobrar. Tu cuenta no está registrada como comercio en RAÍZ: regístrala en Perfil.")
        screen.assertSilent("Prueba con otro teléfono")
    }

    @Test
    fun `si pidieron esperar se dice hasta cuando`() {
        show(promise("en pausa"))
        screen.assertReads("El servicio que los cobra pidió esperar hasta hoy a las 17:32.")
    }

    /** [TM-PKT-252] Este teléfono cobra sin el servicio: lo que lo para es la cuenta, y eso se arregla ya. */
    @Test
    fun `si pidieron esperar y hay algo que arreglar, se dice que arreglar`() {
        val blocked = promise("sin poder recibir USDC")
        show(blocked.copy(promise = blocked.promise?.copy(pause = promise("en pausa").promise?.pause)))
        screen.assertReads("Todavía no se pudo cobrar. Tu cuenta no puede recibir USDC: actívalo en Inicio.")
        screen.assertSilent("pidió esperar")
    }

    @Test
    fun `mientras se envia no se puede insistir`() {
        show(promise("cobrando"))
        screen.assertReads("Cobrando", "Enviado a la red. Falta que lo confirme.")
        button("Intentar cobrar ahora").assertIsNotEnabled()
    }

    /** La hora es una estimación: no se dice que se perdió. */
    @Test
    fun `pasada la hora se avisa, y se puede seguir intentando`() {
        show(promise("pasada la hora"))
        screen.assertReads("Según la hora de este teléfono, el plazo para cobrarlo ya pasó.", "Intentar cobrar ahora")
        qr().assertExists()
    }

    /** [TM-PKT-198] */
    @Test
    fun `cobrado enseña su transaccion y el ledger`() {
        val opened = mutableListOf<String>()
        show(promise("cobrado"), PromiseActions(onTransaction = { opened += it }))
        screen.assertReads(
            "Cobrado", "12,5 USDC", "Ya está en tu wallet.", "Recibido", "Enviado a la red", "Confirmado en el ledger 6480112",
            "«Cobrado» solo aparece con una transacción confirmada en la red.",
        )
        screen.assertSilent("tus ventas")
        button("Ver la transacción").performClick()
        assertEquals(listOf(TX_HASH), opened)
        qr().assertDoesNotExist()
    }

    @Test
    fun `pagado sin su transaccion no dice cobrado`() {
        show(promise("pagado, sin su transacción"))
        screen.assertReads("Pagado")
        screen.assertSilent("Cobrado", "Ver la transacción")
        qr().assertDoesNotExist()
    }

    @Test
    fun `vencido dice que ya no vale, y no enseña el QR`() {
        show(promise("vencido"))
        screen.assertReads("No se pudo cobrar", "Se acabó el plazo para cobrarlo. Ya no vale.")
        qr().assertDoesNotExist()
    }

    @Test
    fun `si su llave ya habia pagado otra cosa se dice, y no enseña el QR`() {
        show(promise("llave usada"))
        screen.assertReads("No se pudo cobrar", "Su llave ya había pagado otra cosa. Este pago no vale.")
        qr().assertDoesNotExist()
    }

    // ── Cobros ──────────────────────────────────────────────────────────────────────────────

    private fun show(state: CobrosUiState, inbox: InboxState, onPromise: (ReceivedEnvelope) -> Unit = {}, onPromises: () -> Unit = {}) =
        screen.show { CobrosContent(state, inbox, onPromise = onPromise, onPromises = onPromises) }

    /** [TM-PKT-199] Sin internet las ventas no se pueden leer, y es justo cuando hace falta ver esto. */
    @Test
    fun `con las ventas en error la bandeja sigue a la vista`() {
        show(cobrosFailed, inbox(waiting, checkNotNull(promise("pagado, sin su transacción").promise).withKey(1)))
        screen.assertReads(
            "Escanear un pago sin señal", "Este teléfono puede comprobarlos hasta mañana a las 9:40.", "Por cobrar · 1 promesa firmada",
            "12,5 USDC", "Se cobra al volver la señal. No está en tus ventas.", "Ya pagado · 1 pago sin señal", "No se pudieron cargar los cobros.",
        )
    }

    @Test
    fun `lo que conviene saber se abre tambien sin internet`() {
        var opened = 0
        screen.show { CobrosContent(cobrosFailed, fullInbox, onRisks = { opened++ }) }
        button("Lo que conviene saber").performClick()
        assertEquals(1, opened)
    }

    @Test
    fun `mientras se leen las ventas, la bandeja ya se ve`() {
        show(cobros.copy(loading = true), inbox(waiting, collectedPromise.withKey(1)))
        screen.assertReads("Por cobrar · 1 promesa firmada")
        screen.assertSilent("Ya pagado")
    }

    /** [TM-PKT-200] */
    @Test
    fun `lo pendiente no suma en ventas`() {
        show(cobros, inbox(waiting, waiting.withKey(1)))
        screen.assertReads("Por cobrar · 2 promesas firmadas | 20,5 USDC", "Ventas recibidas | 0 USDC | 0 cobros en total")
    }

    /** [TM-PKT-201] */
    @Test
    fun `cobrado aparece una vez, con su transaccion entre las ventas`() {
        show(cobrosWithSale, inbox(collectedPromise))
        screen.assertReads("1 cobro en total")
        screen.assertSilent("Por cobrar", "Ya pagado")
    }

    @Test
    fun `cada bloque dice lo suyo`() {
        show(cobros, fullInbox)
        screen.assertReads(
            "Por cobrar · 2 promesas firmadas", "20,5 USDC", "Ya pagado · 1 pago sin señal", "Saldrá en tus ventas cuando la red las enseñe.",
            "No se pudo cobrar · 1 pago", "Mira por qué.",
        )
    }

    /** [TM-PKT-226] El comercio tiene internet y no entra a mirar: el pago se le vence. */
    @Test
    fun `si alguno no se puede cobrar, el bloque lo dice`() {
        val stuck = checkNotNull(promise("sin poder recibir USDC").promise)
        screen.show {
            Column {
                for (envelopes in listOf(listOf(stuck), listOf(waiting, stuck.withKey(1)))) {
                    InboxCard(InboxBlock(InboxBlock.Kind.WAITING, envelopes), emptyInbox.nowMillis, onClick = {})
                }
            }
        }
        screen.assertReads(
            "No se está pudiendo cobrar. Mira por qué. No está en tus ventas.",
            "Hay alguno que no se está pudiendo cobrar. Mira por qué. No están en tus ventas.",
        )
        screen.assertSilent("al volver la señal")
    }

    /** Aquí se decía que se cobraría solo, y al abrirlo, que se había acabado el plazo. */
    @Test
    fun `si a alguno se le acabo el plazo, el bloque no dice que se cobrara solo`() {
        screen.show { InboxCard(InboxBlock(InboxBlock.Kind.WAITING, listOf(waiting)), checkNotNull(waiting.collectByMillis) + 1, onClick = {}) }
        screen.assertReads("No se está pudiendo cobrar. Mira por qué.")
        screen.assertSilent("al volver la señal")
    }

    @Test
    fun `tocar un bloque abre el pago, o la lista si hay varios`() {
        val opened = mutableListOf<Any>()
        show(cobros, inbox(waiting, waiting.withKey(1), collectedPromise.withKey(2)), onPromise = { opened += it }, onPromises = { opened += "lista" })
        screen.compose.onNode(hasText("Por cobrar · 2 promesas firmadas")).performClick()
        screen.compose.onNode(hasText("Ya pagado · 1 pago sin señal")).performClick()
        assertEquals(listOf("lista", collectedPromise.withKey(2)), opened)
    }

    @Test
    fun `lo que puede hacer este telefono se dice antes de escanear`() {
        show(cobros, emptyInbox.copy(checksUntil = null))
        screen.assertReads("Ahora mismo este teléfono solo puede comprobarlos con internet.")
    }

    @Test
    fun `si la cuenta no puede cobrarlos se dice`() {
        screen.show {
            Column {
                for (standing in listOf(MerchantStanding.NOT_A_MERCHANT, MerchantStanding.CANNOT_RECEIVE)) {
                    ScanCard(emptyInbox.copy(standing = standing, checksUntil = null), onScan = {})
                }
            }
        }
        screen.assertReads(
            "Esta cuenta no está registrada como comercio, así que no puede cobrarlos.",
            "Esta cuenta aún no puede recibir USDC, así que no puede cobrarlos. Actívalo en Inicio.",
        )
        screen.assertSilent("solo puede comprobarlos con internet")
    }

    // ── La lista ────────────────────────────────────────────────────────────────────────────

    @Test
    fun `la lista separa lo que falta de lo que ya acabo`() {
        val opened = mutableListOf<ReceivedEnvelope>()
        screen.show { EnvelopeList(fullInbox, onPromise = { opened += it }) }
        screen.assertReads(
            "Son promesas firmadas, no dinero confirmado.", "En camino", "Sin respuesta", "Terminados", "Cobrado", "No se pudo cobrar", "hoy, 14:32",
        )
        assertTrue(top("Sin respuesta") < top("Terminados"))
        for (state in listOf("Cobrado", "No se pudo cobrar")) assertTrue("«$state» va debajo, y una vez", top("Terminados") < top(state))
        screen.compose.onNode(hasText("En camino")).performClick()
        assertEquals(listOf(waiting), opened)
    }

    @Test
    fun `sin nada por cobrar tambien se dice`() {
        screen.show { EnvelopeList(inbox(collectedPromise), onPromise = {}) }
        screen.assertReads("No tienes pagos por cobrar.", "Terminados")
        screen.assertSilent("Son promesas firmadas")
    }

    /** [TM-PKT-227] Estas pantallas cambian solas, y quien no las ve tiene que enterarse. */
    @Test
    fun `lo que cambia lo dice un lector de pantalla`() {
        var page by mutableStateOf<Any>(promise("en camino"))
        screen.show {
            when (val now = page) {
                is PromiseUiState -> PromiseContent(now, PromiseActions())
                is ReceiveState -> ReceiveContent(now, ReceiveActions())
            }
        }
        val announced = SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion)
        val pages = listOf(
            promise("cobrando") to listOf("Cobrando", "Enviado a la red. Falta que lo confirme."),
            promise("sin respuesta") to listOf("Sin respuesta", "La red no contestó."),
            promise("vencido") to listOf("Se acabó el plazo para cobrarlo."),
            promise("cobrado") to listOf("Ya está en tu wallet."),
            reading("sin señal") to listOf("Pago sin señal"),
            reading("de otro comercio") to listOf("Este pago es para otro comercio"),
            reading("enviado para otro") to listOf("Enviado a la red"),
            reading("ya aceptado") to listOf("Este teléfono lo aceptó"),
        )
        for ((state, texts) in pages) {
            page = state
            screen.compose.waitForIdle()
            for (text in texts) screen.compose.onNode(hasText(text, substring = true) and announced).assertExists("no se anuncia «$text»")
        }
        page = promise("sin respuesta")
        screen.compose.waitForIdle()
        screen.compose.onNode(hasText("12,5 USDC") and announced).assertDoesNotExist()
    }

    /** El nivel A dice otra cosa, y es la que aprobó quien opera. */
    @Test
    fun `el nivel es el de su recibo`() {
        show(promise("en camino").run { copy(promise = promise?.copy(level = AttestationLevel.A)) })
        screen.assertReads("Nivel A")
        screen.assertSilent("Nivel B")
    }
}
