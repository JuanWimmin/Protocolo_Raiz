package com.raiz.app.ui.pocket

import androidx.lifecycle.viewModelScope
import com.raiz.app.R
import com.raiz.app.data.chain.V2Fixtures.ADMIN
import com.raiz.app.data.chain.V2Fixtures.MERCHANT
import com.raiz.app.data.chain.V2Fixtures.PAYER
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.pocket.Envelope
import com.raiz.app.data.pocket.PayerWorld
import com.raiz.app.data.pocket.PayerWorld.Companion.ok
import com.raiz.app.data.pocket.SentEnvelope
import com.raiz.app.ui.i18n.UiText
import com.raiz.app.ui.i18n.toUiText
import com.raiz.app.ui.pay.MainDispatcherRule
import com.raiz.app.ui.pay.PayFixtures
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Pagar sin señal: se firma lo que enseña la pantalla y nada más, y no hay QR sin un sobre guardado. */
@OptIn(ExperimentalCoroutinesApi::class)
class OfflinePayViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    private val world = PayerWorld()

    private fun OfflinePayViewModel.now() = state.value

    /** La pantalla con [merchant] elegido y el monto escrito. */
    private fun ready(amount: String = "12.50", merchant: String = MERCHANT) = world.payViewModel(merchant).apply { updateAmount(amount) }

    private fun OfflinePayViewModel.sign() = sign(checkNotNull(now().payment) { "no hay nada que firmar: ${now()}" })

    private suspend fun envelopes(): List<Envelope> = world.mine().sent.map { it.envelope }

    /** [TM-PKT-116] */
    @Test
    fun `el comercio, el monto y el interruptor que se firman son los de la pantalla`() = runTest {
        world.ready(count = 2)
        val screen = ready()
        val shown = screen.now()
        assertEquals(PayFixtures.MERCHANT_NAME, shown.payee?.name)
        assertEquals(125_000_000L to 2_500_000L, shown.amount to shown.contribution)
        assertEquals(127_500_000L, shown.total)
        screen.sign()

        val signed = checkNotNull(screen.now().signed)
        assertEquals(Envelope(keyIndex = 0, MERCHANT, 125_000_000, contribute = true), signed.envelope)
        assertEquals("el mensaje que firmó la llave", 1, world.keys.signed.size)
        assertEquals(PayFixtures.MERCHANT_NAME, signed.merchantName)
    }

    /** [TM-PKT-117] El último byte del mensaje firmado es la elección. */
    @Test
    fun `sin aporte, el sobre firma 00`() = runTest {
        world.ready(count = 2)
        ready().sign()
        val screen = ready()
        assertTrue("encendido al llegar", screen.now().contribute)
        screen.toggleContribution()
        assertEquals(0L to 125_000_000L, screen.now().contribution to screen.now().total)
        screen.sign()
        assertEquals(listOf(1, 0), world.keys.signed.map { it.last().toInt() })
        assertFalse(checkNotNull(screen.now().signed).envelope.contribute)
    }

    /** [TM-PKT-118] */
    @Test
    fun `el QR solo aparece con el sobre en disco`() = runTest {
        world.ready()
        val screen = ready()
        // El disco se llena después de apartar la llave, justo al guardar la firma.
        world.keys.onSign = { world.disk.full = true }
        screen.sign()
        assertNull("sin guardar no hay QR", screen.now().signed)
        assertEquals(RaizErrorCode.OFFLINE_NOT_SAVED.toUiText(), screen.now().problem)
        assertFalse("y los datos ya no se tocan", screen.now().editable)

        world.disk.full = false
        world.keys.onSign = {}
        screen.sign()
        val signed = checkNotNull(screen.now().signed)
        assertEquals("la misma firma, sin gastar otra llave", 1, world.keys.signed.size)
        world.reopen()
        assertEquals("está en el disco", signed.signature, world.mine().sent.single().signature)
    }

    /** [TM-PKT-119] */
    @Test
    fun `por encima del tope no firma`() = runTest {
        world.ready()
        val screen = ready("26.0000001")
        assertTrue(screen.now().overCap)
        assertNull(screen.now().payment)
        assertNull("ni se calcula", screen.now().total)
        screen.updateAmount("26")
        assertFalse(screen.now().overCap)
        assertEquals(265_200_000L, screen.now().total)
        screen.updateAmount("")
        assertNull(screen.now().payment)
        screen.updateAmount("0")
        assertNull(screen.now().payment)
        assertTrue(world.keys.signed.isEmpty())
    }

    /** [TM-PKT-275] Si la pantalla dejara firmar antes de saberlo, el bloqueo de la app no serviría. */
    @Test
    fun `en cuanto se puede firmar ya se sabe si hay que pedir la huella`() = runTest {
        world.ready()
        world.merchants.before = { awaitCancellation() }
        for (unlock in listOf(true, false)) {
            val screen = world.payViewModel(unlock = unlock)
            assertEquals(OfflinePayView.LOADING, screen.now().view)
            screen.look()
            assertEquals(false to unlock, screen.now().run { loading to requireUnlock })
        }
    }

    @Test
    fun `si cambia algo entre el toque y la huella, no se firma`() = runTest {
        world.ready()
        val screen = ready()
        val shown = checkNotNull(screen.now().payment)
        screen.toggleContribution()
        screen.sign(shown)
        assertTrue(world.keys.signed.isEmpty() && envelopes().isEmpty())
        screen.toggleContribution()
        screen.sign(shown)
        assertEquals(1, envelopes().size)
    }

    /** [TM-PKT-282] No se puede anular: si el comercio dice que no le salió y se le firma otro, puede cobrar los dos. */
    @Test
    fun `antes de firmar otro al mismo comercio se sabe cual tiene sin cobrar, y se puede pagar igual`() = runTest {
        val pocket = world.ready(count = 4)
        assertEquals("todavía nada", emptyList<SentEnvelope>(), ready().now().already)
        val (first) = world.pay(pocket)
        ok(world.app.signer.prepare(pocket, MERCHANT, "Café", 10_000_000, contribute = true))
        assertEquals("a otro comercio, nada", emptyList<SentEnvelope>(), ready(merchant = PAYER).now().already)

        val screen = ready()
        assertEquals("solo el firmado", listOf(first), screen.now().already)
        assertNotNull("no lo impide", screen.now().payment)
        screen.sign()
        assertNotNull(screen.now().signed)
        assertEquals("el que se acaba de firmar no es otro", listOf(first), screen.now().already)
        assertEquals("en el siguiente, los dos", 2, ready().now().already.size)
    }

    /** Con el primero gastado se puede separar más dinero, y lo firmado antes aún se puede cobrar. */
    @Test
    fun `tambien se sabe del que se firmo con el dinero de otro bolsillo`() = runTest {
        val (first) = world.pay(world.ready())
        assertNotEquals(first.pocketId, world.ready().terms.pocketId)
        assertEquals(listOf(first), ready().now().already)
    }

    @Test
    fun `uno cobrado, o que ya no se puede cobrar, no se avisa`() = runTest {
        val pocket = world.ready(count = 3)
        val (first, content) = world.pay(pocket)
        world.pay(pocket)
        val screen = ready()
        assertEquals(2, screen.now().already.size)
        world.contract.redeem(first.pocketId, first.envelope, content.signature)
        world.app.keeper.refresh()
        assertEquals("se entera sin volver a entrar", 1, screen.now().already.size)

        world.passes(17_280 + 34_560 + 1)
        world.ready()
        assertEquals("su QR ya no sirve", emptyList<SentEnvelope>(), ready().now().already)
    }

    /** [TM-PKT-120] */
    @Test
    fun `un comercio que no está en la lista pide confirmar`() = runTest {
        world.ready()
        val screen = ready(merchant = PAYER)
        assertEquals(Payee(PAYER), screen.now().payee)
        assertNull("falta decir que sí", screen.now().payment)
        screen.acceptUnknown(true)
        assertNotNull(screen.now().payment)
        screen.choose(null)
        assertEquals(OfflinePayView.PICK, screen.now().view)
        screen.scanned(PAYER)
        assertNull("el sí era para aquella vez", screen.now().payment)
        screen.acceptUnknown(true)
        screen.sign()
        assertNull("sin nombre", checkNotNull(screen.now().signed).merchantName)
    }

    @Test
    fun `el QR de un comercio trae su monto, y uno que no lo es se dice`() = runTest {
        world.ready()
        val screen = world.payViewModel()
        assertEquals(OfflinePayView.PICK, screen.now().view)
        assertEquals(listOf(MERCHANT), screen.now().merchants.map { it.address })
        screen.scanned("https://raizapp.xyz")
        assertEquals(UiText.Resource(R.string.wallet_scan_invalid_qr), screen.now().problem)
        screen.scanned("raiz:pay?to=$MERCHANT&amount=1234567")
        assertNull(screen.now().problem)
        assertEquals("0.1234567" to 1_234_567L, screen.now().amountInput to screen.now().amount)

        val scannedAtHome = world.payViewModel(MERCHANT, 200_000_000)
        assertEquals("20" to 200_000_000L, scannedAtHome.now().amountInput to scannedAtHome.now().amount)
    }

    /** [TM-PKT-121] */
    @Test
    fun `un pago sin terminar se firma o se descarta, y su llave no se ofrece`() = runTest {
        val pocket = world.ready()
        val screen = ready()
        world.keys.silent = true
        screen.sign()
        world.keys.silent = false
        val prepared = checkNotNull(screen.now().prepared)
        assertEquals(RaizErrorCode.KEYS_UNAVAILABLE.toUiText(), screen.now().problem)
        assertEquals("la última llave está apartada", 0, ok(world.app.signer.left(pocket)))
        assertEquals("y la pantalla sigue aquí", OfflinePayView.PAY, screen.now().view)

        screen.updateAmount("1")
        screen.toggleContribution()
        screen.choose(null)
        assertEquals("no se cambia", Triple(125_000_000L, true, MERCHANT), screen.now().run { Triple(amount, contribute, payee?.address) })
        screen.sign()
        assertEquals("se firma ese mismo", prepared.key, screen.now().signed?.key)
        assertEquals(1, world.keys.signed.size)
    }

    @Test
    fun `descartado, se puede cambiar lo que haga falta`() = runTest {
        world.ready()
        val screen = ready()
        world.keys.silent = true
        screen.sign()
        world.keys.silent = false
        screen.discard()
        assertNull(screen.now().prepared)
        assertNull(screen.now().problem)
        assertEquals(emptyList<Envelope>(), envelopes())
        screen.updateAmount("3")
        screen.sign()
        assertEquals(listOf(30_000_000L), envelopes().map { it.amount })
    }

    @Test
    fun `una firma perdida se dice, y con otra llave se empieza de nuevo`() = runTest {
        val pocket = world.ready(count = 2)
        val screen = ready()
        world.keys.insteadOfSignature = { RaizResult.Success(ByteArray(8)) }
        screen.sign()
        assertNull(screen.now().signed)
        assertEquals(UiText.Resource(R.string.pocket_sent_lost_text), screen.now().problem)
        assertTrue(screen.now().editable)
        world.keys.insteadOfSignature = null
        screen.sign()
        assertEquals("con la otra", 1, checkNotNull(screen.now().signed).envelope.keyIndex)
        assertEquals(setOf(SentState.LOST, SentState.WAITING), world.mine().sent.map { it.state(pocket, screen.now().now) }.toSet())
    }

    @Test
    fun `cerrar la pantalla mientras firma no pierde el sobre ni lo deja a medias`() = runTest {
        world.ready(count = 2)
        val first = ready()
        world.keys.onSign = { first.viewModelScope.cancel() }
        first.sign()
        world.keys.onSign = {}
        // Esta se cierra antes, al apartar la llave.
        val second = ready()
        world.disk.onWrite = { second.viewModelScope.cancel() }
        second.sign()
        assertEquals("los dos, con su firma", 2, world.mine().sent.count { it.signature != null })
    }

    /** Al volver la señal, la app también repasa las llaves. */
    @Test
    fun `cerrar la pantalla mientras la firma espera turno tampoco lo deja a medias`() = runTest {
        val pocket = world.ready()
        val screen = ready()
        val answer = CompletableDeferred<Unit>()
        world.keys.onLook = { answer.await() }
        screen.sign()
        val other = launch { world.app.signer.left(pocket) }
        runCurrent()
        // La llave ya está apartada, y para firmar hay que esperar a la otra tarea.
        world.disk.onWrite = { screen.viewModelScope.cancel() }
        answer.complete(Unit)
        other.join()
        runCurrent()
        assertEquals(1, world.mine().sent.count { it.signature != null })
    }

    /** [TM-PKT-122] */
    @Test
    fun `si los contratos cobran otro aporte, solo se paga sin el`() = runTest {
        world.ready()
        world.contract.bps = 300
        world.app.keeper.refresh()
        val screen = ready()
        assertFalse(screen.now().canContribute)
        assertFalse(screen.now().contribute)
        assertEquals(0L, screen.now().contribution)
        screen.toggleContribution()
        assertFalse(screen.now().contribute)
        screen.sign()
        assertEquals(0, world.keys.signed.single().last().toInt())
    }

    /** [TM-PKT-168] Lo que se ve es lo que se firmaría, y con esa cifra ya no se firma. */
    @Test
    fun `si el aporte cambia con el pago a medias, se ve el que lleva y no se firma`() = runTest {
        val pocket = world.ready()
        val screen = ready()
        world.keys.silent = true
        screen.sign()
        world.keys.silent = false
        ok(world.app.store.update(pocket) { it.copy(contributionChanged = true) })
        assertFalse(screen.now().canContribute)
        assertEquals("el pago lo lleva", true to 2_500_000L, screen.now().contribute to screen.now().contribution)
        screen.sign()
        assertEquals(RaizErrorCode.CONTRIBUTION_CHANGED.toUiText(), screen.now().problem)
        assertTrue(world.keys.signed.isEmpty())

        screen.discard()
        assertEquals("el siguiente, sin él", false to 0L, screen.now().contribute to screen.now().contribution)
        screen.sign()
        assertEquals(0, world.keys.signed.single().last().toInt())
    }

    @Test
    fun `sin bolsillo, sin llaves o fuera de plazo no se paga`() = runTest {
        assertEquals("sin bolsillo", OfflinePayView.NO_MONEY, ready().now().view)
        val pocket = world.ready()
        assertEquals(OfflinePayView.PAY, ready().now().view)
        world.passes(17_281)
        val late = ready()
        assertEquals("se acabó el plazo", OfflinePayView.NO_MONEY, late.now().view)
        assertEquals(1, late.now().left)
        late.sign(OfflinePayment(checkNotNull(late.now().payee), 10_000_000, contribute = true))
        assertTrue(world.keys.signed.isEmpty())
        world.passes(-17_281)
        world.pay(pocket)
        assertEquals("sin llaves", OfflinePayView.NO_MONEY, ready().now().view)
        world.disk.unreadable = true
        world.reopen()
        assertEquals(OfflinePayView.BLOCKED, ready().now().view)
    }

    @Test
    fun `sin saber el ledger se puede pagar, y se sabe que no se sabe`() = runTest {
        world.ready()
        world.phone.boots = 8
        val screen = ready()
        assertTrue(screen.now().now.unknown)
        screen.sign()
        assertNotNull(screen.now().signed)
    }

    /** Un comercio puede estar en la lista de dos territorios leídos en días distintos. */
    @Test
    fun `la lista sale ordenada y sin repetir`() = runTest {
        world.ready()
        val merchant = world.merchants.saved.values.single().single()
        world.merchants.saved["b".repeat(64)] = listOf(merchant, merchant.copy(address = PAYER, name = ""), merchant.copy(address = ADMIN, name = "Arepas"))
        val listed = world.payViewModel().now().merchants
        assertEquals(setOf("Arepas", PayFixtures.MERCHANT_NAME, Payee(PAYER).title), listed.map { it.title }.toSet())
        assertEquals("Arepas", listed.first().title)
        assertEquals(3, listed.size)
    }
}
