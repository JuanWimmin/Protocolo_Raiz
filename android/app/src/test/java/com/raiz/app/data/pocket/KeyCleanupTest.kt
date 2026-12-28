package com.raiz.app.data.pocket

import com.raiz.app.data.chain.V2Fixtures.MERCHANT
import com.raiz.app.data.chain.V2Fixtures.PAYER
import com.raiz.app.data.model.RaizResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** Una llave borrada no vuelve. Se borra solo cuando ya no puede pagar nada, y nunca por no saber. */
class KeyCleanupTest {
    private val disk = FakePocketStorage()
    private val keys = FakeEnvelopeKeys()
    private val store = PocketStore(disk)
    private val signer = EnvelopeSigner(store, keys, PocketFixtures.source, FakePhoneClock())

    private suspend fun newPocket(): SavedPocket =
        (signer.newPocket(PAYER, 260_000_000, 2, latest = 100, locked = 1) as RaizResult.Success).data

    /** [TM-PKT-89] */
    @Test
    fun `sin saber si se abrio no se borra ninguna llave, hasta que pasa el ultimo plazo`() = runTest {
        val pocket = newPocket()
        for (ledger in listOf(100, pocket.terms.validUntil + 1, pocket.terms.redeemUntil)) {
            signer.tidy(ledger)
            assertEquals("$ledger", setOf(pocket.terms.pocketId), keys.pocketIds)
        }
        signer.tidy(pocket.terms.redeemUntil + 1)
        assertEquals(emptySet<String>(), keys.pocketIds)
    }

    @Test
    fun `las de un bolsillo reembolsado se borran, y las de los demas no`() = runTest {
        val refunded = newPocket()
        val other = newPocket()
        store.update(refunded) { it.opened().refunded() }
        signer.tidy(101)
        assertEquals(setOf(other.terms.pocketId), keys.pocketIds)
    }

    @Test
    fun `las que no llegaron a tener un bolsillo se borran`() = runTest {
        disk.full = true
        signer.newPocket(PAYER, 1, 1, latest = 100, locked = 1)
        assertEquals(1, keys.pocketIds.size)
        signer.tidy(101)
        assertEquals(emptySet<String>(), keys.pocketIds)
    }

    /** [TM-PKT-157] Si se olvidara solo la llave, el pago quedaría para siempre como firmado y perdido, y nadie lo firmó. */
    @Test
    fun `un pago que nadie firmo se olvida con su llave`() = runTest {
        val pocket = newPocket()
        store.update(pocket) { it.opened().withReceipts(emptyList()) }
        val unsigned = (signer.prepare(pocket, MERCHANT, null, 5, contribute = false) as RaizResult.Success).data
        signer.tidy(pocket.terms.redeemUntil)
        assertEquals("todavía se puede firmar", listOf(unsigned), sent())

        disk.full = true
        signer.tidy(pocket.terms.redeemUntil + 1)
        assertEquals("si no se puede olvidar, la llave se queda", setOf(pocket.terms.pocketId), keys.pocketIds)
        disk.full = false
        signer.tidy(pocket.terms.redeemUntil + 1)
        assertEquals(emptyList<SentEnvelope>(), sent())
        assertEquals(emptySet<String>(), keys.pocketIds)
    }

    @Test
    fun `un pago firmado, y uno que perdio su llave, no se olvidan`() = runTest {
        val pocket = newPocket()
        store.update(pocket) { it.opened().withReceipts(emptyList()) }
        val payments = List(2) { (signer.prepare(pocket, MERCHANT, null, 5, contribute = false) as RaizResult.Success).data }
        signer.sign(payments[0])
        keys.sign(pocket.terms.pocketId, 1, ByteArray(0))
        signer.tidy(pocket.terms.redeemUntil + 1)
        signer.review()
        assertEquals(listOf(true to false, false to true), sent().map { (it.signature != null) to it.lost })
    }

    private suspend fun sent() = (store.read() as RaizResult.Success).data.sent

    /** [TM-PKT-90] */
    @Test
    fun `si algo guardado no se entiende no se borra ninguna`() = runTest {
        val pocket = newPocket()
        disk.entries[pocket.key] = "{"
        val reopened = EnvelopeSigner(PocketStore(disk), keys, PocketFixtures.source, FakePhoneClock())
        reopened.tidy(pocket.terms.redeemUntil + 1)
        assertEquals(setOf(pocket.terms.pocketId), keys.pocketIds)

        disk.unreadable = true
        EnvelopeSigner(PocketStore(disk), keys, PocketFixtures.source, FakePhoneClock()).tidy(pocket.terms.redeemUntil + 1)
        assertEquals(setOf(pocket.terms.pocketId), keys.pocketIds)
    }
}
