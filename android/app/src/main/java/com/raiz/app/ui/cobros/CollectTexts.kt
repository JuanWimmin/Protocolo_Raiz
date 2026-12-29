package com.raiz.app.ui.cobros

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.raiz.app.R
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.pocket.EnvelopeSettler
import com.raiz.app.data.pocket.OnlineCheck
import com.raiz.app.data.pocket.ReceivedEnvelope
import com.raiz.app.data.pocket.Refusal
import com.raiz.app.data.pocket.Settlement
import com.raiz.app.ui.i18n.UiText
import com.raiz.app.ui.i18n.textRes
import com.raiz.app.ui.pocket.clockText
import com.raiz.app.ui.pocket.dateText
import com.raiz.app.ui.pocket.dateTimeText
import com.raiz.app.ui.pocket.daysUntil
import com.raiz.app.ui.pocket.halfHourBefore
import com.raiz.app.ui.pocket.theHourText

/** Cómo va un pago que aceptó este teléfono. */
internal enum class PromiseState(@StringRes val label: Int) {
    /** Sin enviar, o se envió y se sabe que no entró. */
    WAITING(R.string.pocket_sent_waiting),
    SENDING(R.string.collect_state_sending),

    /** Se envió y nadie contestó, o hace rato que la red no dice cómo acabó. */
    UNANSWERED(R.string.collect_state_unanswered),

    /** Con su transacción a la vista. Sin ella no se dice que está cobrado. */
    COLLECTED(R.string.pocket_sent_collected),
    PAID(R.string.pocket_sent_paid),
    FAILED(R.string.collect_state_failed),
}

internal fun ReceivedEnvelope.state(nowMillis: Long): PromiseState = when (settlement) {
    is Settlement.Collected -> PromiseState.COLLECTED
    is Settlement.Paid -> PromiseState.PAID
    is Settlement.Void -> PromiseState.FAILED
    null -> when {
        sending == null -> PromiseState.WAITING
        !sending.unanswered && nowMillis - sending.atMillis in 0 until EnvelopeSettler.IN_FLIGHT_MILLIS -> PromiseState.SENDING
        else -> PromiseState.UNANSWERED
    }
}

/** Por la hora, se acabó el plazo para cobrarlo. No es seguro: se contó con la red más rápida, y el reloj se puede mover. */
internal fun ReceivedEnvelope.isLate(nowMillis: Long): Boolean = settlement == null && collectByMillis != null && nowMillis > collectByMillis

/** El problema es la cuenta del comercio, y no el camino. Se arregla aquí. */
private val OF_THE_ACCOUNT = mapOf(
    RaizErrorCode.NO_TRUSTLINE to R.string.collect_problem_no_usdc,
    RaizErrorCode.MERCHANT_NOT_FOUND to R.string.collect_problem_not_merchant,
)

/** Lo dice el servicio que los cobra, y a este teléfono tampoco le salió por su cuenta. */
private val OF_THE_SERVICE = setOf(RaizErrorCode.OUTCOME_UNKNOWN, RaizErrorCode.OFFLINE_PAYMENTS_OFF)

/** A otro teléfono le pasaría lo mismo: seguro si es la cuenta, y casi seguro si aquí fallaron el servicio y la reserva. */
internal val ReceivedEnvelope.failsAnywhere: Boolean get() = problem in OF_THE_ACCOUNT || problem in OF_THE_SERVICE

/** No se está pudiendo cobrar, y conviene mirar por qué. */
internal fun ReceivedEnvelope.isTroubled(nowMillis: Long): Boolean =
    state(nowMillis) == PromiseState.UNANSWERED || (settlement == null && problem != null)

/** Este teléfono solo no lo está consiguiendo, y otro quizá sí. */
internal fun ReceivedEnvelope.isStuck(nowMillis: Long): Boolean = isTroubled(nowMillis) && !failsAnywhere

/** Lo que quiere decir [state], y por qué. */
@Composable
internal fun ReceivedEnvelope.stateText(nowMillis: Long): String {
    val how = settlement
    return when (state(nowMillis)) {
        PromiseState.WAITING -> waitingText(nowMillis)
        PromiseState.SENDING -> stringResource(R.string.collect_sending_text)
        PromiseState.UNANSWERED -> stringResource(R.string.collect_unanswered_text)
        PromiseState.COLLECTED -> stringResource(R.string.collect_collected_text)
        PromiseState.PAID -> stringResource(
            if (how == Settlement.Paid(lost = true)) R.string.pocket_sent_paid_lost_text else R.string.pocket_sent_paid_text,
        )
        PromiseState.FAILED -> stringResource((how as Settlement.Void).text)
    }
}

/** Por qué ya no se puede cobrar. */
@get:StringRes
internal val Settlement.Void.text: Int
    get() = when (reason) {
        OnlineCheck.Reason.EXPIRED, OnlineCheck.Reason.REFUNDED -> R.string.collect_expired_text
        OnlineCheck.Reason.USED -> R.string.collect_used_text
        else -> R.string.collect_void_text
    }

@Composable
private fun ReceivedEnvelope.waitingText(nowMillis: Long): String {
    val pausedUntil = pause?.let { it.sinceMillis + it.millis }?.takeIf { it > nowMillis }
    return when {
        // Si hay algo que arreglar, eso va antes: en cuanto se arregle lo cobra este teléfono, sin esperar al servicio.
        problem != null && problem !in OF_THE_ACCOUNT && pausedUntil != null ->
            stringResource(R.string.collect_paused_text, untilText(pausedUntil, nowMillis))
        // Va antes que la hora: casi todos se pueden arreglar, y la hora es una estimación.
        problem != null -> stringResource(R.string.collect_problem_text, stringResource(problem.collectTextRes()))
        isLate(nowMillis) -> stringResource(R.string.collect_late_text)
        else -> stringResource(R.string.collect_waiting_text)
    }
}

/** El motivo de que no se cobrara. Que no conteste nadie no se guarda como un problema. */
@StringRes
private fun RaizErrorCode.collectTextRes(): Int = when (this) {
    in OF_THE_SERVICE -> R.string.collect_problem_service
    else -> OF_THE_ACCOUNT[this] ?: textRes()
}

/** Por qué no se cobró el pago de otro comercio. Repetirlo no lo cobra dos veces, y no siempre sirve. */
internal fun RaizErrorCode.helpText(): UiText = UiText.Resource(
    when (this) {
        RaizErrorCode.NETWORK_ERROR -> R.string.collect_help_no_answer
        in OF_THE_SERVICE -> R.string.collect_problem_service
        else -> textRes()
    },
)

/** «hoy, 14:32», «ayer, 14:32» o «12 ene, 14:32». */
@Composable
internal fun whenText(millis: Long, nowMillis: Long): String = when (daysUntil(millis, nowMillis)) {
    0L -> stringResource(R.string.collect_when_today, clockText(millis))
    -1L -> stringResource(R.string.collect_when_yesterday, clockText(millis))
    else -> dateTimeText(millis)
}

/** «hoy a las 9:40», «mañana a las 9:40» o «el 12 ene a las 9:40». */
@Composable
internal fun untilText(millis: Long, nowMillis: Long): String = when (daysUntil(millis, nowMillis)) {
    0L -> stringResource(R.string.pocket_since_today, theHourText(millis))
    1L -> stringResource(R.string.collect_until_tomorrow, theHourText(millis))
    else -> stringResource(R.string.pocket_since_date, dateText(millis), theHourText(millis))
}

/** Hasta cuándo se puede cobrar: a la media hora de antes, si no ha pasado ya. Es una estimación, y así no promete de más. */
@Composable
internal fun deadlineText(millis: Long, nowMillis: Long): String =
    dateTimeText(halfHourBefore(millis).takeIf { it > nowMillis } ?: millis)

/** Qué hacer con un pago que no se acepta. Con [checksAgain], comprobarlo otra vez cuando haya internet. */
internal enum class Advice(@StringRes val title: Int, @StringRes val text: Int?, val checksAgain: Boolean = false) {
    /** No es un pago: seguramente se escaneó otra cosa. */
    SCAN_AGAIN(R.string.collect_format_title, text = null),

    /** Puede valer, pero este teléfono solo no lo sabe. */
    CHECK_ONLINE(R.string.collect_online_title, R.string.collect_online_advice, checksAgain = true),
    ANOTHER_MERCHANT(R.string.collect_help_title, text = null, checksAgain = true),

    /** El problema es la cuenta de este teléfono, y no el pago. */
    FIX_ACCOUNT(R.string.collect_account_title, R.string.collect_online_advice),
    REFUSE(R.string.collect_refuse_title, R.string.collect_refuse_advice),
}

internal val Refusal.advice: Advice
    get() = when (this) {
        Refusal.FORMAT -> Advice.SCAN_AGAIN
        Refusal.NO_ESTIMATE, Refusal.UNCONFIRMED, Refusal.EXPIRED -> Advice.CHECK_ONLINE
        Refusal.MERCHANT -> Advice.ANOTHER_MERCHANT
        Refusal.NOT_A_MERCHANT, Refusal.CANNOT_RECEIVE -> Advice.FIX_ACCOUNT
        else -> Advice.REFUSE
    }

@get:StringRes
internal val Refusal.text: Int
    get() = when (this) {
        Refusal.FORMAT -> R.string.collect_format_text
        Refusal.FIELD -> R.string.collect_refuse_field
        Refusal.CONTRACT -> R.string.collect_refuse_contract
        Refusal.MERCHANT -> R.string.collect_online_another
        Refusal.OPERATOR_KEY -> R.string.collect_refuse_operator_key
        Refusal.RECEIPT -> R.string.collect_refuse_receipt
        Refusal.SIGNATURE -> R.string.collect_refuse_signature
        Refusal.CAP -> R.string.collect_refuse_cap
        Refusal.WINDOW -> R.string.collect_refuse_window
        Refusal.EXPIRED -> R.string.collect_online_expired
        Refusal.SEEN -> R.string.collect_refuse_seen
        Refusal.NO_ESTIMATE -> R.string.collect_online_no_estimate
        Refusal.KEY -> R.string.collect_refuse_key
        Refusal.USED -> R.string.collect_refuse_used
        Refusal.REFUNDED -> R.string.collect_refuse_refunded
        Refusal.TOO_LATE -> R.string.collect_refuse_too_late
        Refusal.NOT_A_MERCHANT -> R.string.collect_account_not_merchant
        Refusal.CANNOT_RECEIVE -> R.string.collect_account_no_usdc
        Refusal.UNCONFIRMED -> R.string.collect_online_unconfirmed
    }
