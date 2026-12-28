package com.raiz.app.data.pocket

import com.raiz.app.data.pocket.EnvelopeCheck.Accepted
import com.raiz.app.data.pocket.EnvelopeCheck.Reason
import com.raiz.app.data.pocket.EnvelopeCheck.Rejected
import com.raiz.app.data.pocket.Envelopes.first
import com.raiz.app.data.pocket.PocketFixtures.text
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** Los dos motivos que dependen del teléfono del comercio: los vectores no los pueden llevar. */
class OfflineReaderPhoneTest {
    private val text = PocketFixtures.valid("account_with_contribution").text("container")
    private val deployment = PocketFixtures.deployment
    private val reader = OfflineReader(
        networkPassphrase = deployment.networkPassphrase,
        contract = deployment.contract,
        // El activo de los sobres de los vectores no es el del contrato de los otros.
        asset = PocketFixtures.envelopes.getValue("pocket").let { it as kotlinx.serialization.json.JsonObject }.text("asset"),
        merchant = first.envelope.merchant,
        operatorKeys = deployment.receiptKeys,
    )
    private val validUntil = first.receipt.validUntil

    /** [TM-PKT-72] */
    @Test
    fun `se acepta hasta el ultimo ledger de su plazo`() = runTest {
        assertEquals(Accepted(first), reader.check(text, validUntil) { false })
        assertEquals(Rejected(Reason.EXPIRED), reader.check(text, validUntil + 1) { false })
    }

    /** Sin saber qué ledger es, el teléfono no puede decir que siga en plazo. */
    @Test
    fun `sin estimacion no se acepta`() = runTest {
        assertEquals(Rejected(Reason.EXPIRED), reader.check(text, ledger = null) { false })
    }

    /** [TM-PKT-73] */
    @Test
    fun `la misma llave no se acepta dos veces`() = runTest {
        val store = PocketStore(FakePocketStorage())
        suspend fun seen(container: EnvelopeContainer) = checkNotNull(store.read().getOrNull()).hasSeen(container)
        val before = seen(first)
        assertEquals(Accepted(first), reader.check(text, validUntil) { before })
        store.add(ReceivedEnvelope(first, 1))
        val after = seen(first)
        assertEquals(Rejected(Reason.SEEN), reader.check(text, validUntil) { after })
    }

    /** Uno vencido no se cuenta como repetido: el motivo es el primero que falle. */
    @Test
    fun `el plazo se mira antes que si ya se vio, y nada de esto antes que las firmas`() = runTest {
        var asked = false
        val seen = { _: EnvelopeContainer -> true.also { asked = true } }
        assertEquals(Rejected(Reason.EXPIRED), reader.check(text, validUntil + 1, seen))
        assertEquals(Rejected(Reason.EXPIRED), reader.check(text, null, seen))
        val forged = first.copy(signature = "11".repeat(64)).encode()
        assertEquals(Rejected(Reason.SIGNATURE), reader.check(forged, null, seen))
        assertFalse(asked)
    }
}
