package com.raiz.app.data.pocket

import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.pocket.MerchantStanding.CANNOT_RECEIVE
import com.raiz.app.data.pocket.MerchantStanding.CONFIRMED
import com.raiz.app.data.pocket.MerchantStanding.NOT_A_MERCHANT
import com.raiz.app.data.pocket.MerchantStanding.UNKNOWN
import javax.inject.Inject
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

/** Un sobre recién leído y comprobado. Aún no lo ha aceptado nadie. */
data class IncomingEnvelope(
    val container: EnvelopeContainer,
    /** El de su recibo, si el recibo vale. Con señal no hace falta ninguno, y el que traiga puede ser inventado. */
    val level: AttestationLevel?,
    /** Hasta cuándo se puede cobrar, en la hora de este teléfono ([LedgerClock.hourOf]). */
    val collectByMillis: Long,
    /** ¿Lo comprobó la red? Si no, lo comprobó este teléfono solo. */
    val online: Boolean,
)

/** Lo que resulta de escanear un pago sin señal. */
sealed interface Reading {
    /** Para este comercio. Falta que la persona diga que el monto es el de la venta. */
    data class Mine(val envelope: IncomingEnvelope) : Reading

    /** Para otro comercio. Como hay señal, se puede cobrar por él. */
    data class Another(val envelope: IncomingEnvelope) : Reading

    /** Este teléfono ya aceptó ese mismo pago. No es otro: se enseña cómo va el que hay. */
    data class Known(val envelope: ReceivedEnvelope) : Reading

    /** Ya se cobró. Prueba un pago, no que sea de la venta de ahora: puede ser el QR de otro día. */
    data class Paid(val container: EnvelopeContainer) : Reading

    data class Refused(val reason: Refusal) : Reading
}

/** Por qué no se acepta un pago sin señal. Los once primeros son los de la especificación (9.1), en su orden. */
enum class Refusal {
    FORMAT, FIELD, CONTRACT, MERCHANT, OPERATOR_KEY, RECEIPT, SIGNATURE, CAP, WINDOW, EXPIRED, SEEN,

    /** Este teléfono no puede decir si sigue en plazo: se reinició, o lleva más de un día sin señal. */
    NO_ESTIMATE,

    /** El bolsillo no tiene una llave con ese índice. */
    KEY,

    /** Esa llave ya pagó otro sobre. */
    USED,

    /** Lo que quedaba en el bolsillo ya volvió a quien lo abrió. */
    REFUNDED,

    /** Se acabó el plazo para cobrarlo. */
    TOO_LATE,

    /** La cuenta de este teléfono no es de un comercio, o no puede recibir el USDC, o no se sabe. */
    NOT_A_MERCHANT, CANNOT_RECEIVE, UNCONFIRMED,
}

/** Comprueba el QR de un pago sin señal en el teléfono de un comercio. No acepta ni guarda nada. */
class EnvelopeReceiver @Inject constructor(
    private val deployment: PocketDeploymentSource,
    private val store: PocketStore,
    private val clock: LedgerClock,
    private val network: OnlineReader,
    private val merchants: MerchantCheck,
) {
    /**
     * Lee [text] para la cuenta [address]. Con señal manda lo que diga la red. Si no contesta en [PATIENCE_MILLIS], se decide como
     * sin ella: con mala cobertura, quien paga está esperando en el mostrador.
     */
    suspend fun read(text: String, address: String, hasSignal: Boolean): RaizResult<Reading> {
        val app = when (val loaded = deployment.load()) {
            is RaizResult.Success -> loaded.data
            is RaizResult.Error -> return loaded
        }
        // Sin saber qué llaves ya se vieron no se acepta nada.
        val records = when (val read = store.read()) {
            is RaizResult.Success -> read.data
            is RaizResult.Error -> return read
        }
        val ledger = clock.estimate()
        val reader = OfflineReader(app.networkPassphrase, app.contract, app.asset, address, app.receiptKeys)
        val reason = (reader.check(text, ledger, records::hasSeen) as? EnvelopeCheck.Rejected)?.reason
        val container = EnvelopeContainer.decode(text)
        // Eso se ve en el propio QR: no hay nada que preguntar.
        if (container == null || reason == EnvelopeCheck.Reason.CONTRACT) return refused(Refusal.valueOf(checkNotNull(reason).name))

        val mine = reason != EnvelopeCheck.Reason.MERCHANT
        // El mismo pago, y no otro de la misma llave: eso es que alguien intenta pagar dos veces con ella.
        if (mine) records.received(container)?.takeIf { it.container.envelope == container.envelope }?.let { return RaizResult.Success(Reading.Known(it)) }
        if (hasSignal) {
            val level = container.receipt.level.takeIf { mine && (reason == null || reason > EnvelopeCheck.Reason.RECEIPT) }
            withTimeoutOrNull(PATIENCE_MILLIS) { ask(container, address.takeIf { mine }, level, records) }?.let { return it }
        }
        return when {
            !mine -> refused(Refusal.MERCHANT)
            merchants.saved(address) != CONFIRMED -> refused(Refusal.UNCONFIRMED)
            reason == EnvelopeCheck.Reason.EXPIRED && ledger == null -> refused(Refusal.NO_ESTIMATE)
            reason != null -> refused(Refusal.valueOf(reason.name))
            else -> {
                val collectBy = clock.hourOf(container.receipt.redeemUntil, from = checkNotNull(ledger))
                RaizResult.Success(Reading.Mine(IncomingEnvelope(container, container.receipt.level, collectBy, online = false)))
            }
        }
    }

    /**
     * Lo que dice la red, o `null` si no contesta o no se entiende lo que contesta: eso no es un problema del pago. Sin [address],
     * el sobre es para otro comercio.
     */
    private suspend fun ask(
        container: EnvelopeContainer,
        address: String?,
        level: AttestationLevel?,
        records: PocketRecords,
    ): RaizResult<Reading>? = coroutineScope {
        // Las dos preguntas a la vez: quien paga está esperando.
        val payment = async { network.check(container, address) }
        val standing = address?.let { standing(it) }
        if (standing == NOT_A_MERCHANT || standing == CANNOT_RECEIVE) {
            payment.cancel()
            return@coroutineScope refused(Refusal.valueOf(standing.name))
        }
        when (val read = payment.await()) {
            is RaizResult.Success -> answer(read.data, container, standing, level, records)
            is RaizResult.Error -> read.takeIf { it.code == RaizErrorCode.POCKET_NOT_FOUND }
        }
    }

    /**
     * Si la cuenta puede cobrar. Se pregunta con cada pago, porque pudo cambiar. Si la red ya dijo que sí y ahora tarda en
     * repetirlo, vale lo que dijo.
     */
    private suspend fun standing(address: String): MerchantStanding {
        if (merchants.saved(address) != CONFIRMED) return merchants.ask(address)
        return withTimeoutOrNull(ACCOUNT_MILLIS) { merchants.ask(address) } ?: CONFIRMED
    }

    /** Lo que quiere decir [check] para una cuenta en [standing], o para la de otro si no se da. */
    private fun answer(
        check: OnlineCheck,
        container: EnvelopeContainer,
        standing: MerchantStanding?,
        level: AttestationLevel?,
        records: PocketRecords,
    ): RaizResult<Reading> = when (check) {
        is OnlineCheck.Paid -> RaizResult.Success(Reading.Paid(container))
        is OnlineCheck.Rejected -> refused(
            if (check.reason == OnlineCheck.Reason.EXPIRED) Refusal.TOO_LATE else Refusal.valueOf(check.reason.name),
        )
        is OnlineCheck.Payable -> {
            val collectBy = clock.hourOf(check.pocket.redeemUntil, from = check.pocket.ledger)
            val envelope = IncomingEnvelope(container, level, collectBy, online = true)
            when {
                standing == null -> RaizResult.Success(Reading.Another(envelope))
                standing == UNKNOWN -> refused(Refusal.UNCONFIRMED)
                records.hasSeen(container) -> refused(Refusal.SEEN)
                else -> RaizResult.Success(Reading.Mine(envelope))
            }
        }
    }

    private fun refused(reason: Refusal): RaizResult<Reading> = RaizResult.Success(Reading.Refused(reason))

    companion object {
        const val PATIENCE_MILLIS = 12_000L

        /** Lo que se espera a que la red repita que la cuenta puede cobrar. Menos que lo anterior, para no perder lo que diga del pago. */
        const val ACCOUNT_MILLIS = 5_000L
    }
}
