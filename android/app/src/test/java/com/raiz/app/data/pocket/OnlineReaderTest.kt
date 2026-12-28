package com.raiz.app.data.pocket

import com.raiz.app.data.chain.ChainFailure
import com.raiz.app.data.chain.ChainResult
import com.raiz.app.data.chain.FakeContractInvoker
import com.raiz.app.data.chain.PocketClient
import com.raiz.app.data.chain.ScRead
import com.raiz.app.data.chain.ScWrite
import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.chain.V2Fixtures.arr
import com.raiz.app.data.chain.V2Fixtures.obj
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.pocket.OnlineCheck.Paid
import com.raiz.app.data.pocket.OnlineCheck.Payable
import com.raiz.app.data.pocket.OnlineCheck.Reason
import com.raiz.app.data.pocket.OnlineCheck.Rejected
import com.raiz.app.data.pocket.PocketFixtures.statusAfter
import com.raiz.app.data.pocket.PocketFixtures.text
import com.soneso.stellar.sdk.scval.Scv
import com.soneso.stellar.sdk.xdr.SCValXdr
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * El sobre con señal. Los textos de los QR son los de `envelope-v1.json`, y el bolsillo, el de `contract-v1.json` en
 * cada momento: recién abierto, con el primer sobre cobrado y reembolsado.
 */
class OnlineReaderTest {
    private val fake = FakeContractInvoker()
    private val reader = OnlineReader(PocketClient(fake, V2Fixtures.source, PocketFixtures.source), PocketFixtures.source)

    /** Con la llave 0, que es la que paga en los vectores. */
    private val first = PocketFixtures.valid("account_with_contribution")

    /** Con la llave 1, y para el mismo comercio. */
    private val second = PocketFixtures.valid("smallest_amount_without_contribution")
    private val merchant = first.text("merchant")
    private val redeemUntil = PocketFixtures.terms.redeemUntil

    /** [status], leído en [ledger]. */
    private fun network(status: SCValXdr, ledger: Long = redeemUntil - 1) {
        fake.simulateReturns("status", status)
        fake.ledger = ledger
    }

    private suspend fun check(text: String, merchant: String? = this.merchant): OnlineCheck =
        (reader.check(text, merchant) as RaizResult.Success).data

    /** El sobre, si es que se puede cobrar. */
    private suspend fun payable(text: String, merchant: String? = this.merchant): EnvelopeContainer? = (check(text, merchant) as? Payable)?.container

    /** El sobre, si es que ya está pagado. */
    private suspend fun paid(text: String): EnvelopeContainer? = (check(text) as? Paid)?.container

    private fun container(text: String) = checkNotNull(EnvelopeContainer.decode(text))

    /** El bolsillo recién abierto, con un campo cambiado. */
    private fun changed(field: String, value: SCValXdr): SCValXdr =
        V2Fixtures.structValue(ScRead.map(statusAfter("open"), "status") + (field to value))

    private fun key(publicKey: String, vararg state: SCValXdr): SCValXdr =
        V2Fixtures.structValue(mapOf("public_key" to ScWrite.bytes(publicKey, 65), "state" to Scv.toVec(state.toList())))

    @Test
    fun `un sobre bueno se puede cobrar hasta el ultimo ledger en que aun entra`() = runTest {
        network(statusAfter("open"))
        assertEquals(container(first.text("container")), payable(first.text("container")))
        // El cobro entraría en el siguiente, que ya es tarde.
        network(statusAfter("open"), ledger = redeemUntil)
        assertEquals(Rejected(Reason.EXPIRED), check(first.text("container")))
    }

    /** [TM-PKT-52] Lo cobró alguien en el último ledger, y contesta un servidor que aún no lo ha visto. */
    @Test
    fun `un servidor atrasado no hace vencer un sobre`() = runTest {
        network(statusAfter("open"), ledger = redeemUntil - 1)
        fake.onLatestLedger = { ChainResult.Ok(redeemUntil + 1) }
        assertEquals(container(first.text("container")), payable(first.text("container")))
    }

    /** [TM-PKT-43] */
    @Test
    fun `cobrado con otro digest no es cobrado`() = runTest {
        network(statusAfter("redeem"))
        assertEquals("el de este sobre", container(first.text("container")), paid(first.text("container")))
        network(statusAfter("redeem"), ledger = redeemUntil + 1)
        assertEquals("y lo sigue estando", container(first.text("container")), paid(first.text("container")))

        val other = key(PocketFixtures.terms.publicKeys[0], ScWrite.symbol("Redeemed"), ScWrite.bytes32("00".repeat(32)))
        network(changed("keys", Scv.toVec(listOf(other))))
        assertEquals(Rejected(Reason.USED), check(first.text("container")))
    }

    @Test
    fun `un bolsillo reembolsado ya no paga, y lo que pago antes sigue pagado`() = runTest {
        network(statusAfter("refund"), ledger = redeemUntil + 10)
        assertEquals(Rejected(Reason.REFUNDED), check(second.text("container")))
        assertEquals(container(first.text("container")), paid(first.text("container")))
    }

    /** [TM-PKT-44] La clave, el tope y las llaves salen de la red: del recibo del QR no se cree nada. */
    @Test
    fun `manda lo que dice la red, y no el recibo del QR`() = runTest {
        val unused = ScWrite.symbol("Unused")
        network(changed("keys", Scv.toVec(listOf(key(PocketFixtures.terms.publicKeys[1], unused)))))
        assertEquals(Rejected(Reason.SIGNATURE), check(first.text("container")))
        network(changed("cap", ScWrite.i128(first.text("amount").toLong() - 1)))
        assertEquals(Rejected(Reason.CAP), check(first.text("container")))
        network(changed("cap", ScWrite.i128(first.text("amount").toLong())))
        assertTrue(check(first.text("container")) is Payable)
        network(statusAfter("open"))
        val last = PocketFixtures.valid("last_key_index")
        assertEquals("el bolsillo tiene cinco llaves", Rejected(Reason.KEY), check(last.text("container"), last.text("merchant")))
    }

    /** Un recibo que no vale no impide cobrar con señal. */
    @Test
    fun `con señal el recibo no se mira`() = runTest {
        network(statusAfter("open"))
        val forged = container(first.text("container")).copy(receiptSignature = "00".repeat(64), operatorKeyId = "00000000")
        assertEquals(forged, payable(forged.encode()))
    }

    @Test
    fun `lo que se ve en el QR se rechaza sin preguntar a la red`() = runTest {
        val good = first.text("container")
        assertEquals(Rejected(Reason.FORMAT), check(good.dropLast(1)))
        val field = PocketFixtures.envelopes.obj("containers").arr("invalid").map { it.jsonObject }.first { it.text("reason") == "field" }
        assertEquals(Rejected(Reason.FIELD), check(field.text("container")))
        assertEquals(Rejected(Reason.CONTRACT), check(container(good).copy(contract = V2Fixtures.POOL).encode()))
        assertEquals(Rejected(Reason.MERCHANT), check(good, V2Fixtures.MERCHANT))
        assertEquals(emptyList<Any>(), fake.records)
    }

    @Test
    fun `quien ayuda a cobrar a otro no mira para quien es`() = runTest {
        network(statusAfter("open"))
        assertEquals(container(first.text("container")), payable(first.text("container"), merchant = null))
    }

    /** [TM-PKT-45] */
    @Test
    fun `si la red no contesta no es un rechazo`() = runTest {
        fake.onSimulate("status") { ChainResult.Failed(ChainFailure.Network("sin red")) }
        assertEquals(RaizErrorCode.NETWORK_ERROR, (reader.check(first.text("container"), merchant) as RaizResult.Error).code)
        // Un bolsillo recién abierto puede no verse todavía.
        fake.simulateFails("status", 601, PocketFixtures.POCKET)
        assertEquals(RaizErrorCode.POCKET_NOT_FOUND, (reader.check(first.text("container"), merchant) as RaizResult.Error).code)
    }
}
