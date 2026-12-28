package com.raiz.app.data.pocket

import com.raiz.app.data.chain.ChainFailure
import com.raiz.app.data.chain.ChainResult
import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.pocket.PayerWorld.Companion.CAP
import com.raiz.app.data.pocket.PayerWorld.Companion.codeOf
import com.raiz.app.data.pocket.PayerWorld.Companion.ok
import com.raiz.app.data.pocket.PocketStage.OPEN
import com.raiz.app.data.pocket.PocketStage.OPENING
import com.raiz.app.data.pocket.PocketStage.READY
import com.raiz.app.data.pocket.PocketStage.REFUNDED
import com.raiz.app.data.pocket.PocketStage.REJECTED
import com.raiz.app.data.wallet.WalletSigner
import com.soneso.stellar.sdk.KeyPair
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Lo que le pasa a un bolsillo abierto. Todo lo que se da por hecho lo dijo la red, y lo que no contesta se queda como estaba. */
class PocketKeeperTest {
    private val world = PayerWorld()
    private val keeper get() = world.app.keeper

    private suspend fun open(count: Int = 1, wallet: WalletSigner = world.passkey): SavedPocket {
        val locked = ok(world.app.opener.quote(wallet.address, CAP, count)).locked
        return ok(world.app.opener.open(wallet, null, CAP, count, locked))
    }

    private suspend fun now(pocket: SavedPocket): SavedPocket? = world.saved()[pocket.key] as SavedPocket?

    private suspend fun now(payment: SentEnvelope): SentEnvelope? = world.saved()[payment.key] as SentEnvelope?

    private fun afterTheDeadline(pocket: SavedPocket) {
        world.chain.ledger = pocket.terms.redeemUntil + 1
    }

    // ── Los recibos ─────────────────────────────────────────────────────────────────────────

    /** [TM-PKT-100] */
    @Test
    fun `sin los recibos no se puede pagar, y al volver la señal se piden otra vez`() = runTest {
        val pocket = open()
        world.relayerIsUp = false
        assertEquals(RaizErrorCode.NETWORK_ERROR, codeOf(keeper.receipts(pocket)))
        assertEquals(OPEN, now(pocket)?.stage)
        assertFalse(now(pocket)!!.canPay(world.chain.ledger))

        world.relayerIsUp = true
        world.reopen()
        keeper.refresh()
        val ready = now(pocket)!!
        assertEquals(READY, ready.stage)
        assertEquals(AttestationLevel.B, ready.level)
        assertEquals(1, ready.receipts.size)
    }

    @Test
    fun `un bolsillo rechazado no paga, y si despues lo dan por bueno, si`() = runTest {
        val pocket = open()
        world.rejects = "software_key"
        assertEquals(REJECTED, ok(keeper.receipts(pocket)).stage)
        world.rejects = null
        keeper.refresh()
        assertEquals(READY, now(pocket)?.stage)
    }

    @Test
    fun `unos recibos de otro operador no se guardan`() = runTest {
        val pocket = open()
        world.signsWith = KeyPair.fromSecretSeed(ByteArray(32) { 6 })
        assertEquals(RaizErrorCode.RECEIPTS_UNTRUSTED, codeOf(keeper.receipts(pocket)))
        assertEquals(OPEN to emptyList<SignedReceipt>(), now(pocket)?.let { it.stage to it.receipts })
    }

    /** El relayer lee la red por otro servidor, que puede no haberse enterado todavía. */
    @Test
    fun `recien abierto, los recibos se piden varias veces antes de rendirse`() = runTest {
        val pocket = open()
        val entry = world.contract.entries.remove(pocket.terms.pocketId)!!
        world.keys.onCertificates = { if (world.asked.count { it.endsWith("/receipts") } == 2) world.contract.entries[pocket.terms.pocketId] = entry }
        assertEquals(READY, ok(keeper.firstReceipts(pocket)).stage)
        assertEquals(3, world.asked.count { it.endsWith("/receipts") })

        world.rejects = "software_key"
        assertEquals("un no es un no", REJECTED, ok(keeper.firstReceipts(open())).stage)
        assertEquals(4, world.asked.count { it.endsWith("/receipts") })
    }

    // ── Una apertura de la que no se supo ───────────────────────────────────────────────────

    /** [TM-PKT-101] */
    @Test
    fun `una apertura dudosa se da por hecha o se olvida segun lo que diga la red`() = runTest {
        suspend fun doubtful(entered: Boolean): SavedPocket {
            world.contract.silent = entered
            world.contract.lost = !entered
            return open().also {
                world.contract.silent = false
                world.contract.lost = false
            }
        }

        val mine = doubtful(entered = true)
        keeper.refresh()
        assertEquals("era mía: ya tiene hasta los recibos", READY, now(mine)?.stage)

        val waiting = doubtful(entered = false)
        keeper.refresh()
        assertEquals("todavía puede entrar", OPENING, now(waiting)?.stage)
        world.chain.ledger = waiting.terms.validUntil
        keeper.refresh()
        assertEquals("en el último ledger todavía puede", OPENING, now(waiting)?.stage)
        world.chain.ledger = waiting.terms.validUntil + 1
        keeper.refresh()
        assertEquals("ya no puede entrar", null, now(waiting))

        val taken = doubtful(entered = false)
        world.contract.entries[taken.terms.pocketId] = FakePocketContract.Entry(V2Fixtures.SIGNER, taken.terms, 1)
        keeper.refresh()
        assertEquals("con ese identificador abrió otra cuenta", null, now(taken))
    }

    // ── Los pagos ───────────────────────────────────────────────────────────────────────────

    /** [TM-PKT-102] La cifra que manda es la del contrato, aunque no sea la que calculó el teléfono. */
    @Test
    fun `un pago se da por cobrado cuando se lee su transaccion, y con la cifra del contrato`() = runTest {
        val pocket = world.ready(count = 2)
        val (payment, container) = world.pay(pocket)
        keeper.refresh()
        assertEquals("nadie lo ha cobrado", null, now(payment)?.settlement)
        assertEquals(530_400_000L, now(pocket)?.locked)

        val txHash = world.contract.collect(container, contribution = 2_400_000)
        keeper.refresh()
        assertEquals(Settlement.Collected(txHash, world.chain.ledger, 2_400_000), now(payment)?.settlement)
        assertEquals(530_400_000L - 127_400_000L, now(pocket)?.locked)
    }

    @Test
    fun `cobrado sin saber con que transaccion, se dice que esta pagado y se sigue buscando`() = runTest {
        val pocket = world.ready()
        val (payment, container) = world.pay(pocket)
        world.contract.collect(container)
        val events = world.chain.onEvents
        world.chain.onEvents = { ChainResult.Failed(ChainFailure.Network("sin red")) }
        keeper.refresh()
        assertEquals(Settlement.Paid(lost = false), now(payment)?.settlement)
        assertEquals(265_200_000L - 127_500_000L, now(pocket)?.locked)

        world.chain.onEvents = events
        keeper.refresh()
        assertTrue(now(payment)?.settlement is Settlement.Collected)
    }

    /** Lo que queda y lo que aún se puede cobrar cambian a la vez. Si no, ese pago se restaría dos veces. */
    @Test
    fun `si no se llega a saber que fue de un pago, lo que queda se deja como estaba`() = runTest {
        val pocket = world.ready()
        val (payment, container) = world.pay(pocket)
        world.contract.collect(container)
        val status = world.chain.simulationOf("status")
        var reads = 0
        world.chain.onSimulate("status") { call -> if (++reads == 1) status(call) else ChainResult.Failed(ChainFailure.Network("se cortó")) }
        keeper.refresh()
        assertEquals("se leyó dos veces: el bolsillo y el pago", 2, reads)
        assertEquals(null to 265_200_000L, now(payment)?.settlement to now(pocket)?.locked)
        assertEquals(137_700_000L, world.saved().of(pocket.owner).leftover(now(pocket)!!))
    }

    /** [TM-PKT-140] Un pago cobrado ya no está separado. Si solo se anota lo primero, la app promete devolver de más. */
    @Test
    fun `si la red se corta a mitad, no se cuenta dos veces el mismo dinero`() = runTest {
        val pocket = world.ready(count = 2)
        repeat(2) { world.contract.collect(world.pay(pocket).second) }
        val status = world.chain.simulationOf("status")
        var reads = 0
        // La primera es la del bolsillo; las otras dos, una por pago.
        world.chain.onSimulate("status") { call -> if (++reads == 3) ChainResult.Failed(ChainFailure.Network("se cortó")) else status(call) }
        suspend fun leftover() = world.saved().let { OfflineMoney(it.pockets, it.sent).leftover(it.pockets.single()) }
        val left = 530_400_000L - 2 * 127_500_000L
        keeper.refresh()
        assertEquals(3, reads)
        assertEquals(left, leftover())
        keeper.refresh()
        assertEquals("y con red sale lo mismo", left, leftover())
        assertTrue("${world.saved().sent}", world.saved().sent.all { it.settlement is Settlement.Collected })
    }

    /** [TM-PKT-103] */
    @Test
    fun `lo que no se cobro a tiempo ya no se cobra, y vuelve`() = runTest {
        val pocket = world.ready()
        val (payment, _) = world.pay(pocket)
        world.chain.ledger = pocket.terms.redeemUntil
        keeper.refresh()
        assertEquals("en el último ledger todavía se puede", null, now(payment)?.settlement)
        afterTheDeadline(pocket)
        keeper.refresh()
        assertTrue("${now(payment)}", now(payment)?.settlement is Settlement.Void)
        assertEquals(265_200_000L, now(pocket)?.locked)
    }

    // ── El aporte ───────────────────────────────────────────────────────────────────────────

    /** [TM-PKT-104] */
    @Test
    fun `si el aporte cambia, no se firma con aporte hasta que vuelva a ser el de antes`() = runTest {
        val pocket = world.ready(count = 3)
        world.contract.bps = 300
        keeper.refresh()
        assertTrue(now(pocket)!!.contributionChanged)
        val signer = world.app.signer
        assertEquals(RaizErrorCode.CONTRIBUTION_CHANGED, codeOf(signer.prepare(pocket, V2Fixtures.MERCHANT, null, 10, contribute = true)))
        assertEquals("sin aporte sí", false, ok(signer.prepare(pocket, V2Fixtures.MERCHANT, null, 10, contribute = false)).envelope.contribute)

        world.chain.onSimulate("config") { ChainResult.Failed(ChainFailure.Network("sin red")) }
        keeper.refresh()
        assertTrue("que no conteste no quiere decir que volviera", now(pocket)!!.contributionChanged)
    }

    @Test
    fun `si el aporte vuelve a ser el de antes, se vuelve a ofrecer`() = runTest {
        val pocket = world.ready(count = 3)
        world.contract.bps = 300
        keeper.refresh()
        world.contract.bps = 200
        keeper.refresh()
        assertFalse(now(pocket)!!.contributionChanged)
    }

    // ── Recuperar lo que sobra ──────────────────────────────────────────────────────────────

    /** [TM-PKT-105] */
    @Test
    fun `lo que sobra vuelve cuando lo dice el contrato, y antes no`() = runTest {
        for (wallet in listOf<WalletSigner>(world.passkey, world.seed)) {
            val pocket = world.ready(wallet = wallet)
            assertEquals(RaizErrorCode.REFUND_TOO_EARLY, codeOf(keeper.refund(wallet, null, pocket)))
            assertEquals(READY, now(pocket)?.stage)
            afterTheDeadline(pocket)
            assertEquals(pocket.locked, ok(keeper.refund(wallet, null, pocket)))
            assertEquals(REFUNDED to 0L, now(pocket)?.run { stage to locked })
        }
    }

    @Test
    fun `si ya habia vuelto, tambien se sabe`() = runTest {
        val pocket = world.ready()
        afterTheDeadline(pocket)
        world.contract.entries.getValue(pocket.terms.pocketId).run { refunded = true; remaining = 0 }
        assertEquals("lo pidió otro", null, ok(keeper.refund(world.passkey, null, pocket)))
        assertEquals(REFUNDED, now(pocket)?.stage)
    }

    @Test
    fun `un reembolso sin respuesta no se da por hecho, y lo dice la red despues`() = runTest {
        for (wallet in listOf<WalletSigner>(world.passkey, world.seed)) {
            world.contract.silent = false
            val pocket = world.ready(wallet = wallet)
            afterTheDeadline(pocket)
            world.contract.silent = true
            assertEquals(RaizErrorCode.OUTCOME_UNKNOWN, codeOf(keeper.refund(wallet, null, pocket)))
            assertEquals(READY, now(pocket)?.stage)
            keeper.refresh()
            assertEquals(REFUNDED, now(pocket)?.stage)
        }
    }

    /** Un error diría que el dinero no volvió. */
    @Test
    fun `un reembolso que no se pudo anotar se cuenta igual, y la red lo recuerda`() = runTest {
        val pocket = world.ready()
        afterTheDeadline(pocket)
        world.disk.full = true
        assertEquals(265_200_000L, ok(keeper.refund(world.passkey, null, pocket)))
        world.disk.full = false
        assertEquals(READY, now(pocket)?.stage)
        keeper.refresh()
        assertEquals(REFUNDED, now(pocket)?.stage)
    }

    /** Si no, seguiría «en camino» para siempre. */
    @Test
    fun `un pago sin cobrar de un bolsillo ya reembolsado se da por no cobrado`() = runTest {
        val pocket = world.ready()
        val (payment, _) = world.pay(pocket)
        afterTheDeadline(pocket)
        ok(keeper.refund(world.passkey, null, pocket))
        keeper.refresh()
        assertTrue("${now(payment)}", now(payment)?.settlement is Settlement.Void)
        assertEquals(REFUNDED, now(pocket)?.stage)
    }

    // ── Todo junto ──────────────────────────────────────────────────────────────────────────

    /** Al cerrar sesión, los bolsillos de esa wallet se quedan. */
    @Test
    fun `se siguen los bolsillos de todas las wallets del teléfono`() = runTest {
        val one = open(wallet = world.passkey)
        val other = open(wallet = world.seed)
        keeper.refresh()
        assertEquals(listOf(READY, READY), listOf(one, other).map { now(it)?.stage })
    }

    @Test
    fun `sin red no cambia nada`() = runTest {
        val pocket = world.ready()
        val (payment, _) = world.pay(pocket)
        val before = world.disk.entries.toMap()
        for (function in listOf("status", "config")) world.chain.onSimulate(function) { ChainResult.Failed(ChainFailure.Network("sin red")) }
        keeper.refresh()
        assertEquals(before, world.disk.entries)
        assertEquals(null, now(payment)?.settlement)
    }

    @Test
    fun `sin nada guardado no se pregunta nada`() = runTest {
        keeper.refresh()
        assertEquals(emptyList<Any>(), world.chain.records)
    }

    /** [TM-PKT-106] */
    @Test
    fun `el registro no dice de que bolsillo ni de quien`() = runTest {
        val pocket = open()
        world.rejects = "software_key"
        keeper.receipts(pocket)
        world.relayerIsUp = false
        keeper.refresh()
        assertTrue(world.log.lines.isNotEmpty())
        for (line in world.log.lines) for (secret in listOf(pocket.terms.pocketId, pocket.owner, pocket.contract)) assertFalse(line, secret in line)
    }
}
