package com.raiz.app.data.pocket

import com.raiz.app.data.chain.V2Fixtures.PAYER
import com.raiz.app.data.chain.V2Fixtures.SIGNER
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.pocket.Envelopes.first
import com.raiz.app.data.pocket.Envelopes.second
import com.raiz.app.data.pocket.PocketFixtures.POCKET
import com.raiz.app.data.pocket.PocketFixtures.terms
import com.raiz.app.data.stellar.FakeSharedPreferences
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Lo guardado del pago sin señal puede ser dinero: no se pierde, no se pisa y no se dice que está si no está. */
class PocketStoreTest {
    private val disk = FakePocketStorage()
    private val store = PocketStore(disk)
    private val pocket = SavedPocket(PAYER, POCKET, terms, locked = 1_326_000_000, createdAtMillis = 1)
    private val received = ReceivedEnvelope(first, acceptedAtMillis = 2)
    private val sent = SentEnvelope(PAYER, POCKET, terms.pocketId, second.envelope, "Panadería", createdAtMillis = 3)

    private suspend fun PocketStore.records(): PocketRecords = (read() as RaizResult.Success).data

    private fun codeOf(result: RaizResult<*>): RaizErrorCode? = (result as? RaizResult.Error)?.code

    /** [TM-PKT-61] */
    @Test
    fun `lo guardado sigue ahi con la app recien abierta`() = runTest {
        val received = received.copy(level = AttestationLevel.B, collectByMillis = 9)
        val merchant = ConfirmedMerchant(POCKET, PAYER, atMillis = 4)
        val spent = SpentKey(POCKET, terms.pocketId, second.envelope.keyIndex, Envelopes.digest(second))
        for (record in listOf(pocket, received, sent, merchant, spent)) assertEquals(RaizResult.Success(record), store.add(record))
        store.update(sent) { it.signed(second.signature) }
        val reopened = PocketStore(disk).records()
        assertEquals(listOf(pocket), reopened.pockets)
        assertEquals(listOf(received), reopened.received)
        assertEquals(received, reopened.received(first))
        assertEquals(merchant, reopened.confirmedMerchant(POCKET, PAYER))
        assertEquals(spent, reopened.spent(second))
        assertEquals(listOf(sent.copy(signature = second.signature)), reopened.sent)
    }

    /** [TM-PKT-263] Que una llave ya pagó y que este teléfono aceptó un pago suyo van en la misma clave: lo primero que se supo se queda. */
    @Test
    fun `una llave que ya pago no se acepta, y lo aceptado no se pisa`() = runTest {
        val spent = SpentKey(POCKET, terms.pocketId, first.envelope.keyIndex)
        assertEquals(received.key, spent.key)
        store.add(spent)
        assertTrue(store.records().hasSeen(first))
        assertEquals(RaizErrorCode.ENVELOPE_SEEN, codeOf(store.add(received)))
        assertEquals(emptyList<ReceivedEnvelope>(), store.records().received)

        val other = PocketStore(FakePocketStorage())
        other.add(received)
        assertEquals(RaizErrorCode.ENVELOPE_SEEN, codeOf(other.add(spent)))
        assertEquals(listOf(received), other.records().received)
    }

    /** [TM-PKT-62] */
    @Test
    fun `si el disco falla no dice que guardo`() = runTest {
        disk.full = true
        assertEquals(RaizErrorCode.OFFLINE_NOT_SAVED, codeOf(store.add(received)))
        assertFalse("y no lo da por visto", store.records().hasSeen(first))
        disk.full = false
        assertTrue(store.add(received) is RaizResult.Success)

        disk.full = true
        assertEquals(RaizErrorCode.OFFLINE_NOT_SAVED, codeOf(store.update(received) { it.sent(5, null) }))
        assertEquals("sigue como estaba", listOf(received), store.records().received)

        disk.full = false
        store.add(sent)
        disk.full = true
        assertEquals("tampoco lo da por borrado", RaizErrorCode.OFFLINE_NOT_SAVED, codeOf(store.discard(sent)))
        assertEquals(listOf(sent), store.records().sent)
    }

    /** [TM-PKT-76] Si no, un sobre estaría en el disco y la app diría que no lo ha visto, hasta volver a abrirla. */
    @Test
    fun `si se cierra la pantalla mientras guarda, no queda a medias`() = runTest {
        val screen = launch(start = CoroutineStart.LAZY) { store.add(received) }
        disk.onWrite = { screen.cancel() }
        screen.join()
        assertTrue("está en el disco", received.key in disk.entries)
        assertTrue("y la app lo sabe", store.records().hasSeen(first))
    }

    /** [TM-PKT-63] La regla 11: la llave, y no de quién es el comercio. Vale para todas las wallets del teléfono. */
    @Test
    fun `una llave ya vista no se acepta otra vez, ni con otra wallet ni tras reiniciar`() = runTest {
        store.add(received)
        val otherSale = first.copy(envelope = first.envelope.copy(merchant = SIGNER, amount = 1))
        val reopened = PocketStore(disk)
        assertTrue(reopened.records().hasSeen(otherSale))
        assertFalse("la llave 1 es otra", reopened.records().hasSeen(second))
        assertEquals(RaizErrorCode.ENVELOPE_SEEN, codeOf(reopened.add(ReceivedEnvelope(otherSale, 9))))
        assertEquals("y el primero no se toca", listOf(received), reopened.records().received)
    }

    /** [TM-PKT-64] */
    @Test
    fun `lo que no se entiende no se da por vacio, ni se pisa`() = runTest {
        val key = received.key
        for (text in listOf("{", """{"type":"de otra versión"}""", """{"type":"received","container":"RAIZ1:x","acceptedAtMillis":2}""")) {
            disk.entries[key] = text
            val reopened = PocketStore(disk)
            assertEquals(text, 1, reopened.records().unreadable)
            assertEquals(emptyList<Any>(), reopened.records().received)
            assertTrue("la llave sigue vista", reopened.records().hasSeen(first))
            assertEquals(RaizErrorCode.ENVELOPE_SEEN, codeOf(reopened.add(received)))
            assertEquals(text, disk.entries[key])
        }
    }

    /** Un registro en la clave de otro no es de fiar: la clave es lo que impide cobrar dos veces la misma llave. */
    @Test
    fun `un registro que no es el de su clave no se entiende`() = runTest {
        store.add(received)
        disk.entries[ReceivedEnvelope(second, 0).key] = disk.entries.getValue(received.key)
        val reopened = PocketStore(disk).records()
        assertEquals(1, reopened.unreadable)
        assertEquals(listOf(received), reopened.received)
    }

    @Test
    fun `si no se puede abrir es un error, y se vuelve a intentar`() = runTest {
        store.add(received)
        val reopened = PocketStore(disk)
        disk.unreadable = true
        assertEquals(RaizErrorCode.OFFLINE_STORE_UNREADABLE, codeOf(reopened.read()))
        assertEquals(RaizErrorCode.OFFLINE_STORE_UNREADABLE, codeOf(reopened.add(ReceivedEnvelope(second, 4))))
        assertEquals("no se escribe nada", setOf(received.key), disk.entries.keys)
        disk.unreadable = false
        assertEquals(listOf(received), reopened.records().received)
    }

    @Test
    fun `solo se borra lo que nunca llego a ser dinero`() = runTest {
        for (record in listOf(pocket, received, sent)) store.add(record)
        assertTrue(runCatching { store.discard(received) }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(RaizResult.Success(Unit), store.discard(sent))
        assertEquals(RaizResult.Success(Unit), store.discard(sent))
        assertEquals(setOf(pocket.key, received.key), disk.entries.keys)

        // Manda como está guardado, y no la copia que tenga quien lo pide.
        store.update(pocket) { it.opened() }
        assertTrue(runCatching { store.discard(pocket) }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(RaizErrorCode.NOT_FOUND, codeOf(store.update(sent) { it.keyGone() }))
    }

    @Test
    fun `un cambio se hace sobre lo que hay guardado, y no sobre una copia vieja`() = runTest {
        store.add(received)
        store.update(received) { it.sent(5, "aa") }
        store.update(received) { it.settled(Settlement.Paid(lost = false)) }
        assertEquals(received.copy(sending = Sending(5, "aa"), settlement = Settlement.Paid(lost = false)), store.records().received.single())
    }

    @Test
    fun `quinientos sobres, muchos a la vez, y no se pierde ninguno`() = runTest {
        val many = List(500) { ReceivedEnvelope(first.copy(pocketId = "%064x".format(it)), it.toLong()) }
        many.map { async { store.add(it) } }.awaitAll()
        assertEquals("en el disco", many.toSet(), PocketStore(disk).records().received.toSet())
        assertEquals("y en la memoria", many.toSet(), store.records().received.toSet())
    }

    @Test
    fun `quien mira se entera de cada cambio`() = runTest {
        store.add(received)
        assertEquals(1, store.records.first().received.size)
        store.add(ReceivedEnvelope(second, 4))
        assertEquals(2, store.records.first().received.size)
    }

    // ── El formato ──────────────────────────────────────────────────────────────────────────

    /**
     * Lo que ya hay en los teléfonos. Si este test falla, la app nueva no entendería lo guardado por la anterior: no se
     * cambian estos textos, se añade la forma nueva.
     */
    @Test
    fun `se entiende lo que guardo esta version`() = runTest {
        val text = PocketFixtures.valid("account_with_contribution").getValue("container")
        disk.entries["merchant/$POCKET/$PAYER"] = """{"type":"merchant","pool":"$POCKET","address":"$PAYER","atMillis":4}"""
        disk.entries[received.key] = """{"type":"received","container":$text,"acceptedAtMillis":2,"level":"A","collectByMillis":8,"sending":{"atMillis":5,"txHash":"aa","unanswered":true},""" +
            """"problem":"RATE_LIMITED","pause":{"sinceMillis":9,"millis":1},"settlement":{"type":"collected","txHash":"aa","ledger":7,"contribution":3}}"""
        val spent = SpentKey(POCKET, terms.pocketId, keyIndex = 7, digest = "bb")
        disk.entries[spent.key] = """{"type":"spent","contract":"$POCKET","pocketId":"${terms.pocketId}","keyIndex":7,"digest":"bb"}"""
        disk.entries[sent.key] = """{"type":"sent","owner":"$PAYER","contract":"$POCKET","pocketId":"${terms.pocketId}","envelope":""" +
            """{"keyIndex":1,"merchant":"${second.envelope.merchant}","amount":1,"contribute":false},"merchantName":"Panadería",""" +
            """"createdAtMillis":3,"signature":null,"lost":true,"settlement":{"type":"void","reason":"EXPIRED"}}"""
        disk.entries[pocket.key] = """{"type":"pocket","owner":"$PAYER","contract":"$POCKET","terms":{"pocketId":"${terms.pocketId}",""" +
            """"publicKeys":["${terms.publicKeys[0]}"],"cap":260000000,"validUntil":5017280,"redeemUntil":5051840,""" +
            """"attestationHash":"${terms.attestationHash}"},"locked":${pocket.locked},"createdAtMillis":1,"stage":"REJECTED",""" +
            """"receipts":[],"contributionChanged":false}"""
        val records = store.records()
        assertEquals(0, records.unreadable)
        assertEquals(ConfirmedMerchant(POCKET, PAYER, 4), records.confirmedMerchant(POCKET, PAYER))
        assertEquals(spent, records.spent(first.copy(envelope = first.envelope.copy(keyIndex = 7))))
        assertEquals(
            received.copy(
                level = AttestationLevel.A,
                collectByMillis = 8,
                sending = Sending(5, "aa", unanswered = true),
                problem = RaizErrorCode.RATE_LIMITED,
                pause = Pause(9, 1),
                settlement = Settlement.Collected("aa", 7, 3),
            ),
            records.received.single(),
        )
        assertEquals(sent.copy(lost = true, settlement = Settlement.Void(OnlineCheck.Reason.EXPIRED)), records.sent.single())
        assertEquals(pocket.copy(terms = terms.copy(publicKeys = terms.publicKeys.take(1)), stage = PocketStage.REJECTED), records.pockets.single())
    }

    @Test
    fun `un codigo de error o un dato que no conoce no estropean el resto`() = runTest {
        val text = PocketFixtures.valid("account_with_contribution").getValue("container")
        disk.entries[received.key] =
            """{"type":"received","container":$text,"acceptedAtMillis":2,"problem":"DE_OTRA_VERSION","nuevo":1}"""
        assertEquals(received, store.records().received.single())
    }

    @Test
    fun `el sobre se guarda como el texto de su QR`() = runTest {
        store.add(received)
        val saved = Json.parseToJsonElement(disk.entries.getValue(received.key)).jsonObject
        assertEquals(PocketFixtures.valid("account_with_contribution").getValue("container"), saved.getValue("container"))
    }

    // ── El archivo de verdad ────────────────────────────────────────────────────────────────

    /** [TM-PKT-65] Android deja en la memoria el cambio que no llegó al disco, y lo escribiría con el siguiente. */
    @Test
    fun `lo que el disco no confirmo no aparece despues`() {
        val prefs = FakeSharedPreferences("a" to "1")
        val storage = DevicePocketStorage(MemoryLog()) { prefs }
        prefs.diskFull = true
        assertFalse(storage.write("a", "2"))
        assertFalse(storage.write("b", "1"))
        prefs.diskFull = false
        assertTrue(storage.write("c", "1"))
        assertEquals(mapOf("a" to "1", "c" to "1"), prefs.onDisk)
        assertEquals(mapOf("a" to "1", "c" to "1"), storage.readAll())
        assertTrue(storage.write("a", null))
        assertEquals(mapOf("c" to "1"), prefs.onDisk)
    }

    @Test
    fun `un archivo que no se abre no es un archivo vacio`() {
        val log = MemoryLog()
        val storage = DevicePocketStorage(log) { throw SecurityException("clave de $PAYER") }
        assertThrows(PocketStorage.Unreadable::class.java) { storage.readAll() }
        assertFalse(storage.write("a", "1"))
        assertEquals("dos avisos", 2, log.lines.size)
        assertEquals("sin el mensaje", emptyList<String>(), log.lines.filter { PAYER in it })
    }
}
