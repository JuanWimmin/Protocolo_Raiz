package com.raiz.app.ui.pocket

import com.raiz.app.data.pocket.EnvelopeSigner
import com.raiz.app.data.pocket.LedgerClock
import com.raiz.app.data.pocket.PhoneClock
import com.raiz.app.data.pocket.PocketStage
import com.raiz.app.data.pocket.SavedPocket

/**
 * Las horas de un bolsillo. Los plazos son ledgers, y la red no los cierra siempre al mismo ritmo. Hasta cuándo se puede pagar
 * y cobrar se cuenta con los más rápidos, como lo cuenta el comercio; desde cuándo se recupera lo que sobre, a su ritmo de
 * siempre. Así ninguna de las tres promete de más.
 */
internal data class PocketTimes(val payUntil: Long, val redeemUntil: Long, val refundFrom: Long) {
    companion object {
        fun from(openedAtMillis: Long) = PocketTimes(
            payUntil = halfHourBefore(openedAtMillis + (EnvelopeSigner.PAY_WINDOW - LedgerClock.MARGIN) * LedgerClock.LEDGER_MILLIS),
            redeemUntil = halfHourBefore(openedAtMillis + EnvelopeSigner.REDEEM_WINDOW * LedgerClock.LEDGER_MILLIS),
            refundFrom = halfHourBefore(openedAtMillis + EnvelopeSigner.REDEEM_WINDOW * LedgerClock.USUAL_LEDGER_MILLIS + HALF_HOUR - 1),
        )
    }
}

private const val HALF_HOUR = 30 * 60 * 1_000L

/** La hora en punto o la media de antes. */
internal fun halfHourBefore(millis: Long): Long = millis - Math.floorMod(millis, HALF_HOUR)

internal val SavedPocket.times: PocketTimes get() = PocketTimes.from(createdAtMillis)

/**
 * Ahora, según el teléfono: la hora, y por qué ledger va la red contado de las dos maneras. [ledger], que va por delante, dice
 * hasta cuándo se puede algo; [reached], que va por detrás, desde cuándo. Con una sola se prometería de más por un lado o por
 * el otro.
 */
internal data class Moment(val ledger: Long? = null, val millis: Long = 0, val reached: Long? = ledger) {
    /** El teléfono se reinició y no ha vuelto a tener señal. Solo queda la hora, que se puede cambiar a mano. */
    val unknown: Boolean get() = ledger == null && reached == null

    /** ¿Se puede recuperar ya lo que sobra en [pocket]? El contrato decide. */
    fun canRefund(pocket: SavedPocket): Boolean = when {
        pocket.stage == PocketStage.OPENING || pocket.stage == PocketStage.REFUNDED -> false
        reached != null -> pocket.canRefund(reached)
        else -> millis >= pocket.times.refundFrom
    }

    /** ¿Se puede pagar con [pocket], si le quedan [left] pagos? */
    fun canPay(pocket: SavedPocket, left: Int): Boolean = left > 0 && pocket.canPay(ledger ?: reached) && !canRefund(pocket)

    /** Por la hora ya no se puede pagar con [pocket], y no hay otra cosa por la que saberlo. Se avisa y no se impide: decide el comercio. */
    fun mayBeLate(pocket: SavedPocket): Boolean = unknown && millis >= pocket.times.payUntil

    /** ¿Ya no puede cobrar nadie los pagos de [pocket]? */
    fun isOver(pocket: SavedPocket): Boolean = pocket.stage == PocketStage.REFUNDED || canRefund(pocket)

    companion object {
        fun of(clock: LedgerClock, phone: PhoneClock) = Moment(clock.estimate(), phone.nowMillis(), clock.reached())
    }
}
