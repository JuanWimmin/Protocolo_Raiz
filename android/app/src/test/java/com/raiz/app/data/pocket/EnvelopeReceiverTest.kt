package com.raiz.app.data.pocket

import com.raiz.app.data.chain.ChainFailure
import com.raiz.app.data.chain.ChainResult
import com.raiz.app.data.chain.V2Fixtures.MERCHANT
import com.raiz.app.data.chain.V2Fixtures.OTHER_MERCHANT
import com.raiz.app.data.chain.V2Fixtures.POOL
import com.raiz.app.data.chain.V2Fixtures.arr
import com.raiz.app.data.chain.V2Fixtures.obj
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.pocket.PayerWorld.Companion.codeOf
import com.raiz.app.data.pocket.PayerWorld.Companion.ok
import com.raiz.app.data.pocket.PocketFixtures.text
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** El QR de un pago sin señal, leído en el teléfono de un comercio con señal, sin ella y con una que no contesta. */
@OptIn(ExperimentalCoroutinesApi::class)
class EnvelopeReceiverTest {
    private val world = PayerWorld()
    private val shop = MerchantPhone(world)

    /** Un pago firmado para este comercio, que ya tuvo señal hace un rato. */
    private suspend fun signed(amount: Long = 125_000_000): EnvelopeContainer {
        shop.connect()
        return world.pay(world.ready(), amount).second
    }

    private suspend fun refusal(container: EnvelopeContainer): Refusal? = (shop.scan(container) as? Reading.Refused)?.reason

    // ── Sin señal ───────────────────────────────────────────────────────────────────────────

    /** [TM-PKT-143] */
    @Test
    fun `sin señal un pago bueno se puede aceptar, con su nivel y hasta cuando se cobra`() = runTest {
        val container = signed()
        shop.hasSignal = false
        shop.antenna.before = { error("sin señal no se pregunta") }
        val collectBy = shop.phone.now + (container.receipt.redeemUntil - checkNotNull(shop.app.clock.estimate())) * LedgerClock.LEDGER_MILLIS
        assertEquals(Reading.Mine(IncomingEnvelope(container, AttestationLevel.B, collectBy, online = false)), shop.scan(container))
        assertEquals("leer no guarda nada", emptyList<ReceivedEnvelope>(), shop.received())
    }

    /** [TM-PKT-144] Con cada motivo, el suyo: el texto de la pantalla sale de él. */
    @Test
    fun `sin señal cada pago malo se rechaza por su motivo`() = runTest {
        val good = signed()
        shop.hasSignal = false
        assertEquals(Reading.Refused(Refusal.FORMAT), shop.scan("raiz:pay:$MERCHANT"))
        val field = PocketFixtures.envelopes.obj("containers").arr("invalid").map { it.jsonObject }.first { it.text("reason") == "field" }
        assertEquals(Reading.Refused(Refusal.FIELD), shop.scan(field.text("container")))
        assertEquals(Refusal.CONTRACT, refusal(good.copy(contract = POOL)))
        assertEquals(Refusal.MERCHANT, refusal(good.copy(envelope = good.envelope.copy(merchant = OTHER_MERCHANT))))
        assertEquals(Refusal.OPERATOR_KEY, refusal(good.copy(operatorKeyId = "00000000")))
        assertEquals(Refusal.RECEIPT, refusal(good.copy(receiptSignature = "00".repeat(64))))
        assertEquals(Refusal.SIGNATURE, refusal(good.copy(envelope = good.envelope.copy(amount = 1))))
        shop.phone.elapsed += (good.receipt.validUntil - world.chain.ledger) * LedgerClock.LEDGER_MILLIS
        assertEquals(Refusal.EXPIRED, refusal(good))
    }

    /** [TM-PKT-145] La persona puede arreglarlo: basta un momento con señal. */
    @Test
    fun `sin saber que ledger es no se acepta, y se dice por que`() = runTest {
        val container = signed()
        shop.hasSignal = false
        shop.phone.boots = 8
        assertEquals(Refusal.NO_ESTIMATE, refusal(container))
    }

    /** [TM-PKT-146] El contrato no le pagaría a una cuenta sin registrar, y para entonces la venta ya está entregada. */
    @Test
    fun `una cuenta que la red no ha confirmado como comercio no acepta pagos sin señal`() = runTest {
        val container = world.pay(world.ready()).second
        ok(shop.app.clock.sync())
        shop.hasSignal = false
        assertEquals(Refusal.UNCONFIRMED, refusal(container))
    }

    // ── Con señal ───────────────────────────────────────────────────────────────────────────

    /** [TM-PKT-147] */
    @Test
    fun `con señal manda la red, y el plazo es el del bolsillo`() = runTest {
        val container = signed()
        val collectBy = shop.phone.now + (container.receipt.redeemUntil - world.chain.ledger) * LedgerClock.LEDGER_MILLIS
        assertEquals(Reading.Mine(IncomingEnvelope(container, AttestationLevel.B, collectBy, online = true)), shop.scan(container))

        // Del recibo no se cree nada que no se haya comprobado, y para cobrar ahora no hace falta.
        val forged = container.copy(receipt = container.receipt.copy(level = AttestationLevel.A, redeemUntil = container.receipt.redeemUntil + 9_000))
        assertEquals(Reading.Mine(IncomingEnvelope(forged, level = null, collectBy, online = true)), shop.scan(forged))
    }

    /** Se reinició, o lleva un día sin señal: ahora que la hay, se pregunta. */
    @Test
    fun `con señal no hace falta estimar nada`() = runTest {
        val container = signed()
        shop.phone.boots = 8
        assertTrue(shop.scan(container) is Reading.Mine)
        // Pasado el plazo para pagar todavía se puede cobrar.
        world.chain.ledger = container.receipt.redeemUntil - 1
        assertTrue(shop.scan(container) is Reading.Mine)
    }

    /** [TM-PKT-148] */
    @Test
    fun `con señal se sabe si la llave ya pago, a quien, y si aun hay plazo`() = runTest {
        val pocket = world.ready(count = 3)
        val (paid, used, left) = List(3) { world.pay(pocket).second }
        shop.connect()
        assertEquals(Refusal.KEY, refusal(left.copy(envelope = left.envelope.copy(keyIndex = 7))))

        world.contract.collect(paid)
        assertEquals("ese mismo pago", Reading.Paid(paid), shop.scan(paid))
        world.contract.collect(used.copy(envelope = used.envelope.copy(amount = 1)))
        assertEquals(Refusal.USED, refusal(used))

        world.chain.ledger = left.receipt.redeemUntil
        assertEquals(Refusal.TOO_LATE, refusal(left))
        world.contract.entries.getValue(left.pocketId).refunded = true
        assertEquals(Refusal.REFUNDED, refusal(left))
    }

    @Test
    fun `con señal se sabe si la cuenta puede cobrar`() = runTest {
        val container = world.pay(world.ready()).second
        shop.receives = false
        assertEquals(Refusal.CANNOT_RECEIVE, refusal(container))
        shop.receives = null
        assertEquals("no contestan", Refusal.UNCONFIRMED, refusal(container))
        world.contract.merchants.clear()
        assertEquals(Refusal.NOT_A_MERCHANT, refusal(container))
    }

    /** [TM-PKT-149] Quien paga está esperando en el mostrador. */
    @Test
    fun `si la red no contesta se decide como sin señal, y sin esperar mas de la cuenta`() = runTest {
        val container = signed()
        shop.antenna.before = { awaitCancellation() }
        val reading = shop.scan(container)
        assertEquals(false, (reading as Reading.Mine).envelope.online)
        assertEquals(EnvelopeReceiver.PATIENCE_MILLIS, currentTime)
        assertEquals(Refusal.SIGNATURE, refusal(container.copy(envelope = container.envelope.copy(amount = 1))))
    }

    /** [TM-PKT-210] Un servidor en apuros contesta de muchas formas, y ninguna dice nada del pago. */
    @Test
    fun `si la red contesta algo que no se entiende se decide como sin señal`() = runTest {
        val container = signed()
        for (failure in listOf(ChainFailure.Malformed("un 429 que no es JSON"), ChainFailure.Rejected("error del servidor"))) {
            world.chain.onSimulate("status") { ChainResult.Failed(failure) }
            assertEquals("$failure", false, (shop.scan(container) as Reading.Mine).envelope.online)
            assertEquals("$failure", Refusal.SIGNATURE, refusal(container.copy(envelope = container.envelope.copy(amount = 1))))
        }
    }

    /** [TM-PKT-211] Con señal se puede saber, y la venta se entrega al aceptarlo. */
    @Test
    fun `con señal se pregunta cada vez si la cuenta puede cobrar`() = runTest {
        val container = signed()
        shop.receives = false
        assertEquals("quitó el USDC de su cuenta", Refusal.CANNOT_RECEIVE, refusal(container))
        shop.receives = true
        assertTrue(shop.scan(container) is Reading.Mine)
        world.contract.merchants.clear()
        assertEquals("la dieron de baja", Refusal.NOT_A_MERCHANT, refusal(container))
        shop.hasSignal = false
        assertEquals("y sin señal ya no se fía de lo de antes", Refusal.UNCONFIRMED, refusal(container))
    }

    /** [TM-PKT-212] De esa cuenta ya se sabía. Esperar a que lo repita no puede tirar lo que la red sí dijo del pago. */
    @Test
    fun `si lo que tarda es la cuenta, vale lo ultimo que dijo la red de ella`() = runTest {
        val container = signed()
        shop.horizon = { awaitCancellation() }
        assertTrue((shop.scan(container) as Reading.Mine).envelope.online)
        assertEquals(EnvelopeReceiver.ACCOUNT_MILLIS, currentTime)

        val fresh = MerchantPhone(world)
        fresh.horizon = shop.horizon
        ok(fresh.app.clock.sync())
        assertEquals("de esta no se sabe nada", Reading.Refused(Refusal.UNCONFIRMED), fresh.scan(container))
        assertEquals(EnvelopeReceiver.ACCOUNT_MILLIS + EnvelopeReceiver.PATIENCE_MILLIS, currentTime)
    }

    /** Que no exista el bolsillo sí lo dice la red, y no se tapa con la comprobación de sin señal. */
    @Test
    fun `si la red no conoce el bolsillo no se acepta`() = runTest {
        val container = signed()
        world.contract.entries.clear()
        assertEquals(RaizErrorCode.POCKET_NOT_FOUND, codeOf(shop.app.receiver.read(container.encode(), MERCHANT, hasSignal = true)))
    }

    // ── De otro comercio, o repetido ────────────────────────────────────────────────────────

    /** [TM-PKT-150] La decisión 4: con señal, cualquiera puede cobrarlo por él. */
    @Test
    fun `el pago de otro comercio se puede cobrar por el, pero solo con señal`() = runTest {
        val container = signed()
        val helper = MerchantPhone(world, world.seed)
        val reading = helper.scan(container)
        assertEquals(container, (reading as Reading.Another).envelope.container)
        assertNull("el recibo no se comprobó", reading.envelope.level)
        helper.hasSignal = false
        assertEquals(Reading.Refused(Refusal.MERCHANT), helper.scan(container))
        helper.hasSignal = true
        world.contract.collect(container)
        assertEquals("ya no hace falta ayudar", Reading.Paid(container), helper.scan(container))
    }

    /** [TM-PKT-151] Escanearlo dos veces es normal. Que la misma llave firme otra cosa, no. */
    @Test
    fun `el mismo pago otra vez no es otro pago, y otro con la misma llave no se acepta`() = runTest {
        val container = signed()
        val saved = ok(shop.app.settler.accept(container))
        for (signal in listOf(true, false)) {
            shop.hasSignal = signal
            assertEquals(Reading.Known(saved), shop.scan(container))
        }
        assertEquals("sin preguntar a la red", 0, shop.antenna.tries - CONNECT_TRIES)

        val again = MerchantPhone(world)
        again.connect()
        ok(again.app.settler.accept(container.copy(envelope = container.envelope.copy(amount = 1))))
        for (signal in listOf(true, false)) {
            again.hasSignal = signal
            assertEquals("con señal: $signal", Reading.Refused(Refusal.SEEN), again.scan(container))
        }
    }

    /** Aunque no se entienda lo guardado, esa llave ya se vio. */
    @Test
    fun `si no se sabe que se acepto con una llave, no se acepta nada mas con ella`() = runTest {
        val container = signed()
        shop.disk.entries[receivedKey(container)] = "{"
        shop.reopen()
        assertEquals(Refusal.SEEN, refusal(container))
        shop.disk.unreadable = true
        shop.reopen()
        assertEquals(RaizErrorCode.OFFLINE_STORE_UNREADABLE, codeOf(shop.app.receiver.read(container.encode(), MERCHANT, hasSignal = true)))
    }

    private companion object {
        /** Lo que se pregunta en [MerchantPhone.connect]: el ledger y el comercio. */
        const val CONNECT_TRIES = 2
    }
}
