package com.raiz.app.data.pocket

import com.raiz.app.data.chain.FakeSigner
import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.chain.V2Fixtures.PAYER
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.pocket.Envelopes.first
import com.raiz.app.data.pocket.Envelopes.passkeyMerchant
import com.raiz.app.data.pocket.Envelopes.second
import com.raiz.app.data.pocket.PayerWorld.Companion.ok
import com.raiz.app.data.pocket.PocketStage.READY
import com.raiz.app.data.pocket.PocketStage.REFUNDED
import com.raiz.app.data.wallet.FakeSignerWallet
import com.raiz.app.data.wallet.SignerWallet
import com.raiz.app.data.wallet.WalletSigner
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Lo guardado, visto desde una wallet: lo suyo y nada más. */
@OptIn(ExperimentalCoroutinesApi::class)
class OfflineMoneyTest {
    private val world = PayerWorld()

    private suspend fun money(address: String = PAYER): OfflineMoney = world.saved().of(address)

    /** [TM-PKT-107] En el teléfono puede haber más de una wallet. */
    @Test
    fun `cada wallet ve lo suyo`() = runTest {
        val mine = world.ready()
        val other = world.ready(wallet = world.seed)
        val (payment, _) = world.pay(mine)
        ok(world.app.store.add(ReceivedEnvelope(first, acceptedAtMillis = 1)))
        ok(world.app.store.add(ReceivedEnvelope(passkeyMerchant, acceptedAtMillis = 2)))

        assertEquals(listOf(mine) to listOf(payment), money().let { it.pockets to it.sent })
        assertEquals(listOf(other) to emptyList<SentEnvelope>(), money(other.owner).let { it.pockets to it.sent })
        assertEquals(listOf(first), money(first.envelope.merchant).received.map { it.container })
        assertEquals(emptyList<ReceivedEnvelope>(), money().received)
    }

    /** [TM-PKT-154] Las promesas no son ventas, y una ya cobrada no puede contar en los dos sitios. */
    @Test
    fun `por cobrar esta lo que falta, y no lo que ya sale en las ventas`() = runTest {
        val shop = first.envelope.merchant
        ok(world.app.store.add(ReceivedEnvelope(first, acceptedAtMillis = 1)))
        ok(world.app.store.add(ReceivedEnvelope(second, acceptedAtMillis = 2)))
        assertEquals("lo último, arriba", listOf(second, first), money(shop).promises().map { it.container })

        val sent = ok(world.app.store.update(ReceivedEnvelope(first, 1)) { it.sent(3, "aa") })
        assertEquals("enviado no es cobrado", 2, money(shop).promises(setOf("bb")).size)
        assertEquals("la red lo cuenta ya entre las ventas", listOf(second), money(shop).promises(setOf("aa")).map { it.container })
        for (news in listOf(Settlement.Paid(lost = false), Settlement.Collected("aa", 7, 3))) {
            world.app.store.update(sent) { it.settled(news) }
            assertEquals("$news", listOf(second), money(shop).promises().map { it.container })
        }
    }

    /** [TM-PKT-205] Entonces hay que volver a leer las ventas. */
    @Test
    fun `al pagarse uno se avisa, y otra vez al saberse con que transaccion`() = runTest {
        val merchant = WalletSigner.Account(FakeSigner(first.envelope.merchant))
        var news = 0
        val watching = launch { EnvelopeInbox(world.app.store, FakeSignerWallet(merchant)).collections().collect { news++ } }
        val received = listOf(first, second).map { ok(world.app.store.add(ReceivedEnvelope(it, acceptedAtMillis = 1))) }
        runCurrent()
        assertEquals("aceptado no es cobrado", 0, news)
        world.app.store.update(received[0]) { it.settled(Settlement.Paid(lost = false)) }
        runCurrent()
        assertEquals("ya no está por cobrar: tiene que salir en las ventas", 1, news)
        world.app.store.update(received[0]) { it.settled(Settlement.Collected("aa", 7, 3)) }
        runCurrent()
        assertEquals("la lista de antes pudo leerse de un servidor atrasado", 2, news)
        world.app.store.update(received[1]) { it.settled(Settlement.Void(OnlineCheck.Reason.EXPIRED)) }
        runCurrent()
        assertEquals("este no llegó a ser una venta", 2, news)
        watching.cancel()
    }

    @Test
    fun `sin wallet no hay nada, y si no se puede leer se dice`() = runTest {
        world.ready()
        assertEquals(listOf(1, 0), listOf(world.passkey, null).map { signer ->
            ok(EnvelopeInbox(world.app.store, FakeSignerWallet(signer)).mine().first()).pockets.size
        })
        world.disk.unreadable = true
        world.reopen()
        val unreadable = EnvelopeInbox(world.app.store, FakeSignerWallet(world.passkey)).mine().first()
        assertEquals(RaizErrorCode.OFFLINE_STORE_UNREADABLE, (unreadable as RaizResult.Error).code)
    }

    /** [TM-PKT-236] Se mira tras cada cambio, en el hilo de la pantalla. Con una frase semilla, sacar la clave cada vez la frenaría. */
    @Test
    fun `mirar lo guardado no saca la clave de la wallet`() = runTest {
        world.ready()
        val wallet = object : SignerWallet {
            override suspend fun signer() = throw AssertionError("solo hace falta para firmar")
            override suspend fun address() = world.passkey.address
            override fun redeemedTerritory(address: String): String? = null
        }
        assertEquals(1, ok(EnvelopeInbox(world.app.store, wallet).mine().first()).pockets.size)
    }

    @Test
    fun `el bolsillo de ahora es el ultimo que no se ha reembolsado`() = runTest {
        assertNull(money().current)
        val old = world.ready()
        world.chain.ledger += 1
        // Alguien atrasa el reloj del teléfono.
        world.phone.now -= 3_600_000
        val new = world.ready()
        assertEquals(new, money().current)
        assertEquals("el otro todavía tiene dinero", listOf(old), money().others)
        world.app.store.update(new) { it.refunded() }
        assertEquals(old, money().current)
        world.app.store.update(old) { it.refunded() }
        assertNull(money().current)
        assertEquals(listOf(REFUNDED, REFUNDED), money().pockets.map { it.stage })
    }

    /** [TM-PKT-108] 26,52 menos los 12,75 que aún se pueden cobrar, como en la pantalla aprobada. */
    @Test
    fun `lo que vuelve es lo que sigue separado menos lo que aun se puede cobrar`() = runTest {
        val pocket = world.ready()
        assertEquals(265_200_000L, money().leftover(pocket))
        val payment = ok(world.app.signer.prepare(pocket, V2Fixtures.MERCHANT, "Café", 125_000_000, contribute = true))
        assertEquals("sin firmar, nadie lo puede cobrar", 265_200_000L, money().leftover(pocket))
        ok(world.app.signer.sign(payment))
        assertEquals(137_700_000L, money().leftover(pocket))

        val container = checkNotNull(pocket.container(money().sent.single()))
        world.contract.collect(container)
        world.app.keeper.refresh()
        assertEquals("cobrado, ya no está", 137_700_000L, money().leftover(money().pockets.single()))
    }

    /** [TM-PKT-159] El comercio pudo cobrarlo sin que este teléfono se entere. */
    @Test
    fun `que pase el plazo no devuelve lo prometido, hasta que lo diga la red`() = runTest {
        val pocket = world.ready()
        world.pay(pocket)
        world.chain.ledger = pocket.terms.redeemUntil + 1
        assertEquals(137_700_000L, money().leftover(money().pockets.single()))
        world.app.keeper.refresh()
        assertEquals("nadie lo cobró", 265_200_000L, money().leftover(money().pockets.single()))
    }

    @Test
    fun `un pago sin aporte solo compromete su precio`() = runTest {
        val pocket = world.ready()
        world.pay(pocket, amount = 100_000_000, contribute = false)
        assertEquals(165_200_000L, money().leftover(pocket))
    }

    @Test
    fun `lo que se enseña de cada bolsillo es de ese bolsillo`() = runTest {
        val old = world.ready()
        world.pay(old)
        world.phone.now += 1_000
        val new = world.ready()
        assertEquals(265_200_000L, money().leftover(new))
        assertEquals(137_700_000L, money().leftover(old))
        assertEquals(READY, new.stage)
        assertEquals(listOf(1, 0), listOf(old, new).map { money().sentWith(it).size })
    }
}
