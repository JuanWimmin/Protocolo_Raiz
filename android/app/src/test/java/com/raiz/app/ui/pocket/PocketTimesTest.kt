package com.raiz.app.ui.pocket

import com.raiz.app.data.pocket.PayerWorld
import com.raiz.app.data.pocket.PayerWorld.Companion.ok
import com.raiz.app.data.pocket.PocketStage
import com.raiz.app.data.pocket.SavedPocket
import com.raiz.app.ui.pocket.PocketSamples.HOUR
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Las horas que se enseñan y lo que se puede hacer en cada momento. */
class PocketTimesTest {
    private val bogota = ZoneId.of("America/Bogota")

    private fun millis(day: Int, hour: Int, minute: Int = 0) =
        LocalDateTime.of(2027, 1, day, hour, minute).atZone(bogota).toInstant().toEpochMilli()

    /** [TM-PKT-110] Las de la maqueta que aprobó quien opera: abierto el 16 de enero a las 10:00. */
    @Test
    fun `los tres plazos no prometen de mas`() {
        assertEquals(PocketTimes(millis(17, 5), millis(18, 19, 30), millis(19, 10)), PocketTimes.from(millis(16, 10)))
        // Cinco minutos después, los dos primeros siguen en su media hora. El último espera a la siguiente.
        assertEquals(PocketTimes(millis(17, 5), millis(18, 19, 30), millis(19, 10, 30)), PocketTimes.from(millis(16, 10, 5)))
    }

    @Test
    fun `pagar se acaba cuando lo dice el ledger, y recuperar empieza cuando ya no se puede cobrar`() = runTest {
        val pocket = PayerWorld().ready()
        val (pay, redeem) = pocket.terms.validUntil to pocket.terms.redeemUntil
        assertTrue(Moment(pay).canPay(pocket, left = 1))
        assertFalse("ni una llave", Moment(pay).canPay(pocket, left = 0))
        assertFalse(Moment(pay + 1).canPay(pocket, left = 1))
        assertFalse(Moment(redeem).canRefund(pocket))
        assertTrue(Moment(redeem + 1).canRefund(pocket))
    }

    /** Lo que marcan los dos relojes del teléfono tras pasar [hours] horas sin señal. */
    private fun PayerWorld.offline(hours: Int): Moment {
        phone.elapsed += hours * HOUR
        phone.now += hours * HOUR
        return Moment.of(app.clock, phone)
    }

    /** [TM-PKT-164] El que va por delante lo ofrecería horas antes, y el contrato diría que no. */
    @Test
    fun `recuperar se ofrece con el reloj que va por detras`() = runTest {
        val world = PayerWorld()
        val pocket = world.ready()
        world.passes(pocket.terms.redeemUntil - 12_000 - world.chain.ledger)
        ok(world.app.clock.sync())
        val early = world.offline(hours = 14)
        assertTrue("el otro ya pasó del plazo", checkNotNull(early.ledger) > pocket.terms.redeemUntil)
        assertFalse(early.canRefund(pocket))
        assertTrue(world.offline(hours = 3).canRefund(pocket))
    }

    /** [TM-PKT-165] Tras 24 horas sin señal ya no se estima el ledger, y eso no le devuelve el plazo a nadie. */
    @Test
    fun `un plazo que paso no vuelve a empezar por estar otro dia sin señal`() = runTest {
        val world = PayerWorld()
        val pocket = world.ready()
        assertFalse(world.offline(hours = 23).canPay(pocket, left = 1))
        val later = world.offline(hours = 2)
        assertNull(later.ledger)
        assertFalse(later.canPay(pocket, left = 1))
        assertFalse("no es una duda", later.mayBeLate(pocket))

        world.phone.boots = 8
        val rebooted = world.offline(hours = 0)
        assertTrue("sin nada por lo que saberlo, decide el comercio", rebooted.canPay(pocket, left = 1))
        assertTrue("y se avisa", rebooted.mayBeLate(pocket))
        world.phone.now -= 10 * HOUR
        assertFalse("con la hora dentro del plazo no hay nada que avisar", world.offline(hours = 0).mayBeLate(pocket))
    }

    /** Tras reiniciar el teléfono no se sabe en qué ledger va la red. Pagar se puede, y la pantalla lo avisa. */
    @Test
    fun `sin saber el ledger manda la hora, y a esa hora ya no se paga`() = runTest {
        val pocket = PayerWorld().ready()
        val since = pocket.times.refundFrom
        assertTrue(Moment(ledger = null, millis = since - 1).canPay(pocket, left = 1))
        assertFalse(Moment(ledger = null, millis = since - 1).canRefund(pocket))
        assertTrue(Moment(ledger = null, millis = since).canRefund(pocket))
        assertFalse(Moment(ledger = null, millis = since).canPay(pocket, left = 1))
        assertFalse("con el ledger a la vista, la hora no cuenta", Moment(pocket.terms.redeemUntil, since).canRefund(pocket))
    }

    @Test
    fun `de uno dudoso o ya reembolsado no hay nada que recuperar`() = runTest {
        val pocket: SavedPocket = PayerWorld().ready()
        val late = Moment(pocket.terms.redeemUntil + 1)
        assertFalse(late.canRefund(pocket.copy(stage = PocketStage.OPENING)))
        assertFalse(late.canRefund(pocket.refunded()))
        assertTrue(late.canRefund(pocket.copy(stage = PocketStage.OPEN)))
        assertTrue(late.canRefund(pocket.copy(stage = PocketStage.REJECTED)))
        assertTrue("sus pagos ya no los cobra nadie", late.isOver(pocket))
        assertFalse("de uno dudoso no se sabe", late.isOver(pocket.copy(stage = PocketStage.OPENING)))
        assertTrue(Moment(pocket.terms.validUntil).isOver(pocket.refunded()))
        assertFalse("todavía se pueden cobrar", Moment(pocket.terms.redeemUntil).isOver(pocket))
    }
}
