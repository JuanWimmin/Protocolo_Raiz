package com.raiz.app.data.pocket

import com.raiz.app.data.chain.V2Fixtures.MERCHANT
import com.raiz.app.data.chain.V2Fixtures.PAYER
import com.raiz.app.data.chain.toHex
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Una llave firma una vez. Lo que se prueba es que, pase lo que pase alrededor, esa firma no se pierde ni se da por buena sin serlo. */
class EnvelopeSignerTest {
    private val disk = FakePocketStorage()
    private val keys = FakeEnvelopeKeys()
    private val phone = FakePhoneClock()
    private var deployment: RaizResult<PocketDeployment> = PocketFixtures.source.load()
    private var store = PocketStore(disk)
    private var signer = newSigner()

    private fun newSigner() = EnvelopeSigner(store, keys, { deployment }, phone)

    /** La app se cierra y se vuelve a abrir: queda lo que hay en el disco y en el almacén de llaves. */
    private suspend fun reopen() {
        store = PocketStore(disk)
        signer = newSigner()
        signer.review()
    }

    private fun <T> ok(result: RaizResult<T>): T = (result as? RaizResult.Success)?.data ?: throw AssertionError("$result")

    private fun codeOf(result: RaizResult<*>): RaizErrorCode? = (result as? RaizResult.Error)?.code

    /** Un bolsillo listo para pagar. */
    private suspend fun ready(keys: Int = 1): SavedPocket {
        val pocket = ok(signer.newPocket(PAYER, CAP, keys, latest = 100, locked = 1))
        // Aquí los recibos solo cuentan para la etapa.
        return ok(store.update(pocket) { it.opened().withReceipts(emptyList()) })
    }

    private suspend fun prepare(pocket: SavedPocket, amount: Long = 125_000_000, contribute: Boolean = true): SentEnvelope =
        ok(signer.prepare(pocket, MERCHANT, "Panadería", amount, contribute))

    private suspend fun saved(payment: SentEnvelope): SentEnvelope? = ok(store.read()).sent.find { it.key == payment.key }

    private fun message(payment: SentEnvelope): ByteArray =
        payment.envelope.message(PocketRef(PocketFixtures.deployment.networkPassphrase, payment.contract, payment.pocketId))

    /** [TM-PKT-77] */
    @Test
    fun `un bolsillo nuevo queda guardado antes de abrirse, con lo que hay que decirle al contrato`() = runTest {
        val pocket = ok(signer.newPocket(PAYER, CAP, 3, latest = 100, locked = 1))
        assertEquals(PocketStage.OPENING, pocket.stage)
        assertEquals(listOf(pocket), ok(PocketStore(disk).read()).pockets)
        assertEquals(PAYER to PocketFixtures.POCKET, pocket.owner to pocket.contract)
        assertEquals(3, pocket.terms.publicKeys.toSet().size)
        assertEquals("un día para pagar", 100 + 17_280L, pocket.terms.validUntil)
        assertEquals("y dos más para cobrar, lo menos que acepta un comercio", 100 + 17_280L + 34_560L, pocket.terms.redeemUntil)
        val certificates = ok(keys.certificates(pocket.terms.pocketId, 3))
        assertEquals(sha256(Attestation.bundle(certificates)).toHex(), pocket.terms.attestationHash)
        assertFalse("cada bolsillo tiene su identificador", pocket.terms.pocketId == ok(signer.newPocket(PAYER, CAP, 1, 100, 1)).terms.pocketId)
    }

    @Test
    fun `sin sus llaves, o sin poder guardarlo, no hay bolsillo que abrir`() = runTest {
        keys.silent = true
        assertEquals(RaizErrorCode.KEYS_UNAVAILABLE, codeOf(signer.newPocket(PAYER, CAP, 1, 100, 1)))
        keys.silent = false
        disk.full = true
        assertEquals(RaizErrorCode.OFFLINE_NOT_SAVED, codeOf(signer.newPocket(PAYER, CAP, 1, 100, 1)))
    }

    /** [TM-PKT-78] La firma vale para el mensaje de la especificación, con la clave que tiene el contrato. */
    @Test
    fun `se firma el mensaje del sobre con la llave de su indice`() = runTest {
        val pocket = ready(keys = 2)
        for (index in 0..1) {
            val payment = ok(signer.sign(prepare(pocket)))
            assertEquals(index, payment.envelope.keyIndex)
            assertTrue(EnvelopeSignature.verify(pocket.terms.publicKeys[index], message(payment), checkNotNull(payment.signature)))
            assertEquals(payment, saved(payment))
        }
    }

    /** [TM-PKT-79] */
    @Test
    fun `una llave no firma dos pagos distintos`() = runTest {
        val pocket = ready(keys = 1)
        assertEquals(1, ok(signer.left(pocket)))
        val first = prepare(pocket)
        assertEquals("apartada", 0, ok(signer.left(pocket)))
        assertEquals(RaizErrorCode.POCKET_EMPTY, codeOf(signer.prepare(pocket, MERCHANT, null, 1, false)))
        val signed = ok(signer.sign(first))
        assertEquals("firmarlo otra vez da el mismo", signed, ok(signer.sign(first)))
        assertEquals(RaizErrorCode.POCKET_EMPTY, codeOf(signer.prepare(pocket, MERCHANT, null, 1, false)))
        assertEquals(1, keys.signed.size)
    }

    /** [TM-PKT-80] */
    @Test
    fun `se firma lo que hay guardado, y solo si es lo que traia la pantalla`() = runTest {
        val payment = prepare(ready())
        val changed = payment.copy(envelope = payment.envelope.copy(amount = 1))
        for (other in listOf(changed, payment.copy(pocketId = "00".repeat(32)))) {
            assertEquals(RaizErrorCode.NOT_FOUND, codeOf(signer.sign(other)))
        }
        assertEquals("sin gastar la llave", emptyList<ByteArray>(), keys.signed)
        assertEquals(payment.envelope, ok(signer.sign(payment)).envelope)
        assertEquals(message(payment).toHex(), keys.signed.single().toHex())
    }

    /** [TM-PKT-81] */
    @Test
    fun `abrir la app no firma nada, y un pago sin terminar aparta su llave`() = runTest {
        val pocket = ready()
        val payment = prepare(pocket)
        reopen()
        assertEquals(emptyList<ByteArray>(), keys.signed)
        assertTrue(checkNotNull(saved(payment)).unfinished)
        assertEquals("su llave no se ofrece", 0, ok(signer.left(pocket)))
        assertNotNull("y se puede firmar después", ok(signer.sign(payment)).signature)
    }

    /** [TM-PKT-82] */
    @Test
    fun `si la app se cierra entre firmar y guardar, el pago se da por perdido`() = runTest {
        val pocket = ready()
        val payment = prepare(pocket)
        disk.full = true
        assertEquals("sin la firma en el disco no hay QR", RaizErrorCode.OFFLINE_NOT_SAVED, codeOf(signer.sign(payment)))
        assertNull(checkNotNull(saved(payment)).signature)
        disk.full = false
        reopen()
        assertTrue(checkNotNull(saved(payment)).lost)
        assertTrue("volver a pedirlo no cambia nada", ok(signer.sign(payment)).lost)
        assertEquals(1, keys.signed.size)
        assertEquals(0, ok(signer.left(pocket)))
    }

    /** [TM-PKT-83] */
    @Test
    fun `si falla el disco, al repetir sale la misma firma`() = runTest {
        val pocket = ready()
        val payment = prepare(pocket)
        disk.full = true
        assertEquals(RaizErrorCode.OFFLINE_NOT_SAVED, codeOf(signer.sign(payment)))
        signer.review()
        disk.full = false
        signer.review()
        val signed = ok(signer.sign(payment))
        assertTrue(EnvelopeSignature.verify(pocket.terms.publicKeys[0], message(payment), checkNotNull(signed.signature)))
        assertEquals(1, keys.signed.size)
    }

    /** [TM-PKT-84] */
    @Test
    fun `si se cierra la pantalla mientras firma, la firma se guarda igual`() = runTest {
        val payment = prepare(ready())
        val screen = launch(start = CoroutineStart.LAZY) { signer.sign(payment) }
        keys.onSign = { screen.cancel() }
        screen.join()
        assertNotNull(checkNotNull(saved(payment)).signature)
    }

    /** [TM-PKT-85] */
    @Test
    fun `una firma que no vale no se guarda, y su pago se da por perdido`() = runTest {
        val pocket = ready(keys = 3)
        val other = ready()
        val foreign = ok(keys.sign(other.terms.pocketId, 0, "otra cosa".toByteArray()))
        for (answer in listOf(RaizResult.Success(foreign), RaizResult.Success(ByteArray(8)), FakeEnvelopeKeys.FAILED)) {
            keys.insteadOfSignature = { answer }
            val payment = ok(signer.sign(prepare(pocket)))
            assertTrue("$answer", payment.lost && payment.signature == null)
        }
    }

    /** [TM-PKT-86] Que el almacén de llaves falle no quiere decir que la llave ya no esté. */
    @Test
    fun `si el almacen de llaves no contesta no se da nada por perdido`() = runTest {
        val payment = prepare(ready())
        keys.silent = true
        assertEquals(RaizErrorCode.KEYS_UNAVAILABLE, codeOf(signer.sign(payment)))
        reopen()
        assertTrue(checkNotNull(saved(payment)).unfinished)
        keys.silent = false
        assertNotNull(ok(signer.sign(payment)).signature)
    }

    /** [TM-PKT-87] */
    @Test
    fun `descartar un pago sin firmar deja libre su llave, y uno firmado no se descarta`() = runTest {
        val pocket = ready()
        val payment = prepare(pocket)
        assertEquals(RaizResult.Success(Unit), signer.discard(payment))
        assertNull(saved(payment))
        assertEquals(RaizResult.Success(Unit), signer.discard(payment))

        val next = prepare(pocket, amount = 7)
        val signed = ok(signer.sign(next))
        assertEquals("con la pantalla sin enterarse", RaizErrorCode.ENVELOPE_USED, codeOf(signer.discard(next)))
        assertEquals(signed, saved(next))
        assertEquals(7L, signed.envelope.amount)
    }

    /** La firma que quedó sin guardar no puede acabar en otro pago. */
    @Test
    fun `descartar un pago con la llave gastada lo da por perdido`() = runTest {
        val pocket = ready()
        val payment = prepare(pocket)
        disk.full = true
        signer.sign(payment)
        disk.full = false
        keys.silent = true
        assertEquals(RaizResult.Success(Unit), signer.discard(payment))
        assertTrue(checkNotNull(saved(payment)).lost)
        assertEquals(RaizErrorCode.POCKET_EMPTY, codeOf(signer.prepare(pocket, MERCHANT, null, 1, false)))
    }

    /** [TM-PKT-163] La app sabe que su cuenta del aporte ya no es la del contrato: no firma una cifra que no es. */
    @Test
    fun `si el aporte cambia despues de apartar la llave, no se firma con el`() = runTest {
        val pocket = ready()
        val payment = prepare(pocket)
        ok(store.update(pocket) { it.copy(contributionChanged = true) })
        assertEquals(RaizErrorCode.CONTRIBUTION_CHANGED, codeOf(signer.sign(payment)))
        assertTrue("sin gastar la llave", keys.signed.isEmpty() && checkNotNull(saved(payment)).unfinished)

        assertEquals("se descarta", RaizResult.Success(Unit), signer.discard(payment))
        assertNotNull("y sin aporte se paga", ok(signer.sign(prepare(pocket, contribute = false))).signature)
    }

    @Test
    fun `lo que ya se firmo se guarda, aunque el aporte cambie despues`() = runTest {
        val pocket = ready()
        val payment = prepare(pocket)
        disk.full = true
        signer.sign(payment)
        disk.full = false
        ok(store.update(pocket) { it.copy(contributionChanged = true) })
        assertNotNull(ok(signer.sign(payment)).signature)
        assertEquals(1, keys.signed.size)
    }

    /** [TM-PKT-88] Sin los recibos, ningún comercio sin señal aceptaría el pago. */
    @Test
    fun `solo se paga con un bolsillo que tiene sus recibos`() = runTest {
        val pocket = ok(signer.newPocket(PAYER, CAP, 1, latest = 100, locked = 1))
        for (step in listOf<(SavedPocket) -> SavedPocket>({ it }, { it.opened() }, { it.rejected() }, { it.refunded() })) {
            val now = ok(store.update(pocket, step))
            assertEquals("${now.stage}", 0, ok(signer.left(pocket)))
            assertEquals("${now.stage}", RaizErrorCode.POCKET_EMPTY, codeOf(signer.prepare(pocket, MERCHANT, null, 1, false)))
        }
    }

    @Test
    fun `lo que no se puede firmar no aparta ninguna llave`() = runTest {
        val pocket = ready()
        val wrong = listOf(MERCHANT to CAP + 1, MERCHANT to 0L, "G123" to 5L)
        for ((merchant, amount) in wrong) {
            assertThrows("$merchant $amount", IllegalArgumentException::class.java) {
                kotlinx.coroutines.runBlocking { signer.prepare(pocket, merchant, null, amount, false) }
            }
        }
        val found = deployment
        deployment = RaizResult.Error(RaizErrorCode.OFFLINE_PAYMENTS_OFF, "sin contrato")
        assertEquals(RaizErrorCode.OFFLINE_PAYMENTS_OFF, codeOf(signer.prepare(pocket, MERCHANT, null, 5, false)))
        deployment = found
        assertEquals(1, ok(signer.left(pocket)))
        assertEquals("el tope entero sí", CAP, prepare(pocket, CAP).envelope.amount)
    }

    private companion object {
        const val CAP = 260_000_000L
    }
}
