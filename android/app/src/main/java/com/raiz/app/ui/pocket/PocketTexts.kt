package com.raiz.app.ui.pocket

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import com.raiz.app.R
import com.raiz.app.data.model.abbreviated
import com.raiz.app.data.pocket.OnlineCheck
import com.raiz.app.data.pocket.SavedPocket
import com.raiz.app.data.pocket.SentEnvelope
import com.raiz.app.data.pocket.Settlement
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

private fun at(millis: Long): ZonedDateTime = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault())

/** «17 ene». */
@Composable
internal fun dateText(millis: Long): String {
    val day = at(millis)
    return stringResource(R.string.pocket_date, day.dayOfMonth, stringArrayResource(R.array.pocket_months)[day.monthValue - 1])
}

/** «5:00», siempre con el reloj de 24 horas. */
internal fun clockText(millis: Long): String = at(millis).run { "$hour:${minute.toString().padStart(2, '0')}" }

/** «17 ene, 5:00». */
@Composable
internal fun dateTimeText(millis: Long): String = stringResource(R.string.pocket_date_time, dateText(millis), clockText(millis))

/** «las 5:00», para meterla en una frase. */
@Composable
internal fun theHourText(millis: Long): String =
    stringResource(if (at(millis).hour == 1) R.string.pocket_the_hour_one else R.string.pocket_the_hour, clockText(millis))

/** Cuántos días faltan para el de [millis]: 0 es hoy, 1 mañana y -1 ayer. */
internal fun daysUntil(millis: Long, nowMillis: Long): Long = ChronoUnit.DAYS.between(at(nowMillis).toLocalDate(), at(millis).toLocalDate())

/** «hoy a las 9:40», «ayer a las 9:40» o «el 12 ene a las 9:40». */
@Composable
internal fun sinceText(millis: Long, nowMillis: Long): String = when (daysUntil(millis, nowMillis)) {
    0L -> stringResource(R.string.pocket_since_today, theHourText(millis))
    -1L -> stringResource(R.string.pocket_since_yesterday, theHourText(millis))
    else -> stringResource(R.string.pocket_since_date, dateText(millis), theHourText(millis))
}

/** «14:32», «ayer» o «12 ene»: lo mismo donde no caben frases. */
@Composable
internal fun shortSinceText(millis: Long, nowMillis: Long): String = when (daysUntil(millis, nowMillis)) {
    0L -> clockText(millis)
    -1L -> stringResource(R.string.pocket_yesterday)
    else -> dateText(millis)
}

/** Cómo está un pago hecho sin señal: la etiqueta y lo que quiere decir. */
internal enum class SentState(@StringRes val label: Int, @StringRes val text: Int) {
    UNFINISHED(R.string.pocket_sent_unfinished, R.string.pocket_sent_unfinished_text),
    WAITING(R.string.pocket_sent_waiting, R.string.pocket_sent_waiting_text),

    /** Se acabó el plazo, y la red no ha dicho si se llegó a cobrar. */
    OVERDUE(R.string.pocket_sent_overdue, R.string.pocket_sent_overdue_text),

    /** Con su transacción a la vista. Sin ella no se dice que está cobrado. */
    COLLECTED(R.string.pocket_sent_collected, R.string.pocket_sent_collected_text),
    PAID(R.string.pocket_sent_paid, R.string.pocket_sent_paid_text),
    PAID_LOST(R.string.pocket_sent_paid, R.string.pocket_sent_paid_lost_text),
    EXPIRED(R.string.pocket_sent_not_collected, R.string.pocket_sent_expired_text),
    LOST(R.string.pocket_sent_not_collected, R.string.pocket_sent_lost_text),
    VOID(R.string.pocket_sent_not_collected, R.string.pocket_sent_void_text),
}

/** Cómo está ahora un pago que se hizo con [pocket]. */
internal fun SentEnvelope.state(pocket: SavedPocket?, now: Moment): SentState = when (val how = settlement) {
    is Settlement.Collected -> SentState.COLLECTED
    is Settlement.Paid -> if (how.lost) SentState.PAID_LOST else SentState.PAID
    is Settlement.Void -> when (how.reason) {
        OnlineCheck.Reason.EXPIRED, OnlineCheck.Reason.REFUNDED -> SentState.EXPIRED
        else -> SentState.VOID
    }
    null -> when {
        lost -> SentState.LOST
        unfinished -> SentState.UNFINISHED
        pocket != null && now.isOver(pocket) -> SentState.OVERDUE
        else -> SentState.WAITING
    }
}

/** El nombre del comercio, o su dirección abreviada si no se sabe. */
internal val SentEnvelope.merchantText: String get() = merchantName?.ifBlank { null } ?: envelope.merchant.abbreviated()
