package com.raiz.app.data.pocket

import com.raiz.app.data.chain.V2Fixtures.PAYER
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.pocket.Envelopes.first
import com.raiz.app.data.pocket.PocketFixtures.POCKET
import com.raiz.app.data.pocket.PocketFixtures.terms
import com.raiz.app.data.pocket.PocketStage.OPEN
import com.raiz.app.data.pocket.PocketStage.OPENING
import com.raiz.app.data.pocket.PocketStage.READY
import com.raiz.app.data.pocket.PocketStage.REFUNDED
import com.raiz.app.data.pocket.PocketStage.REJECTED
import com.raiz.app.data.pocket.Settlement.Collected
import com.raiz.app.data.pocket.Settlement.Paid
import com.raiz.app.data.pocket.Settlement.Void
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Por dónde pasan un bolsillo y un sobre, y por dónde no. Cada tabla lleva todos los casos: el que falte, falla. */
class PocketStatesTest {
    private val receipts = listOf(SignedReceipt(first.receipt, first.operatorKeyId, first.receiptSignature))
    private val steps = mapOf<String, (SavedPocket) -> SavedPocket>(
        "abierto" to { it.opened() },
        "recibos" to { it.withReceipts(receipts) },
        "rechazado" to { it.rejected() },
        "reembolsado" to { it.refunded() },
    )

    private fun pocket(stage: PocketStage) =
        SavedPocket(PAYER, POCKET, terms, locked = 1_326_000_000, createdAtMillis = 1, stage = stage, receipts = if (stage == READY) receipts else emptyList())

    /** [TM-PKT-66] */
    @Test
    fun `por donde pasa un bolsillo`() {
        val next = mapOf(
            OPENING to listOf(OPEN, OPENING, OPENING, REFUNDED),
            OPEN to listOf(OPEN, READY, REJECTED, REFUNDED),
            READY to listOf(READY, READY, READY, REFUNDED),
            REJECTED to listOf(REJECTED, READY, REJECTED, REFUNDED),
            REFUNDED to listOf(REFUNDED, REFUNDED, REFUNDED, REFUNDED),
        )
        assertEquals(PocketStage.entries.toSet(), next.keys)
        for ((stage, expected) in next) {
            val reached = steps.values.map { step -> step(pocket(stage)) }
            assertEquals("desde $stage, con ${steps.keys}", expected, reached.map { it.stage })
            for (pocket in reached) if (pocket.stage == READY) assertEquals("listo es con sus recibos", receipts, pocket.receipts)
        }
    }

    /** [TM-PKT-67] El ledger estimado va por delante del de la red. Solo sirve para dejar de pagar. */
    @Test
    fun `el plazo cierra los pagos, y no da por reembolsado nada`() {
        val (validUntil, redeemUntil) = terms.validUntil to terms.redeemUntil
        assertTrue(pocket(READY).canPay(validUntil))
        assertFalse(pocket(READY).canPay(validUntil + 1))
        assertTrue("sin saber el ledger, lo mira el comercio", pocket(READY).canPay(ledger = null))
        for (stage in PocketStage.entries - READY) assertFalse("$stage", pocket(stage).canPay(validUntil))

        val refundable = PocketStage.entries.filter { pocket(it).canRefund(redeemUntil + 1) }
        assertEquals(listOf(OPEN, READY, REJECTED), refundable)
        assertEquals("en el último ledger aún se cobra", emptyList<Any>(), PocketStage.entries.filter { pocket(it).canRefund(redeemUntil) })
        assertEquals(listOf(OPENING), PocketStage.entries.filter { pocket(it).disposable })
    }

    // ── El sobre de quien paga ──────────────────────────────────────────────────────────────

    private val unsigned = SentEnvelope(PAYER, POCKET, terms.pocketId, first.envelope, merchantName = null, createdAtMillis = 1)

    @Test
    fun `un pago se firma una vez, y el que se perdio no se firma`() {
        val signed = unsigned.signed("aa")
        assertEquals("aa", signed.signature)
        assertEquals("la primera firma es la que vale", signed, signed.signed("bb"))
        assertEquals("con su firma guardada, la llave no se perdió", signed, signed.keyGone())
        val lost = unsigned.keyGone()
        assertTrue(lost.lost)
        assertEquals(lost, lost.signed("aa"))
        assertEquals("solo se borra el que nadie puede tener", listOf(true, false, false), listOf(unsigned, signed, lost).map { it.disposable })
    }

    // ── El sobre de quien cobra ─────────────────────────────────────────────────────────────

    private val received = ReceivedEnvelope(first, acceptedAtMillis = 1)

    /** [TM-PKT-68] Un servidor atrasado puede decir después que está sin cobrar, o que venció. */
    @Test
    fun `un sobre pagado no deja de estarlo`() {
        val collected = Collected("aa", ledger = 5, contribution = 3)
        val searching = Paid(lost = false)
        val lost = Paid(lost = true)
        val void = Void(OnlineCheck.Reason.EXPIRED)
        val news = listOf(collected.copy(txHash = "bb"), searching, lost, void)
        val next = mapOf(
            null to news,
            searching to listOf(news[0], searching, lost, searching),
            lost to listOf(news[0], lost, lost, lost),
            collected to List(4) { collected },
            void to List(4) { void },
        )
        for ((settlement, expected) in next) {
            assertEquals("$settlement", expected, news.map { received.copy(settlement = settlement).settled(it).settlement })
            assertEquals("$settlement", expected, news.map { unsigned.copy(settlement = settlement).settled(it).settlement })
        }
        assertEquals("queda algo que hacer", listOf(null, searching), next.keys.filter { received.copy(settlement = it).pending })
    }

    @Test
    fun `los envios se apuntan hasta que se sabe como acabo`() {
        val sending = received.sent(5, "aa")
        assertEquals(Sending(5, "aa"), sending.sending)
        val pause = Pause(9, 1)
        val failed = sending.copy(pause = pause).failed(RaizErrorCode.RATE_LIMITED)
        assertEquals(received.copy(problem = RaizErrorCode.RATE_LIMITED, pause = pause), failed)
        val again = failed.sent(6, null)
        assertEquals("otro intento borra el problema, y no la espera", received.copy(sending = Sending(6, null), pause = pause), again)
        assertEquals("que falle por otro lado tampoco", pause, again.failed(RaizErrorCode.UNKNOWN).pause)
        assertEquals("nadie contestó a ese envío", Sending(6, null, unanswered = true), again.unanswered().sending)
        assertEquals("sin envío no hay nada que contestar", failed, failed.unanswered())
        for (settlement in listOf(Collected("aa", 5, 3), Paid(false), Paid(true), Void(OnlineCheck.Reason.USED))) {
            val over = sending.settled(settlement)
            assertEquals("$settlement", over, over.sent(7, "bb"))
            assertEquals("$settlement", over, over.failed(RaizErrorCode.UNKNOWN))
        }
        assertFalse("ninguno se borra: recuerda que la llave ya se vio", received.disposable)
    }
}
