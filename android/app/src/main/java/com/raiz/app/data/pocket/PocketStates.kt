package com.raiz.app.data.pocket

import com.raiz.app.data.chain.PocketState
import com.raiz.app.data.chain.PocketStatus
import com.raiz.app.data.chain.PocketTerms
import com.raiz.app.data.model.RaizErrorCode
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Lo último que se sabe de un bolsillo, siempre por la red. Los plazos no están aquí: pasan solos. */
@Serializable
enum class PocketStage {
    /** Se iba a abrir, o se mandó abrir y no se sabe si entró. */
    OPENING,

    /** Abierto, sin los recibos: ningún comercio sin señal lo aceptaría. */
    OPEN,

    /** Con sus recibos: se puede pagar sin señal. */
    READY,

    /** Abierto, pero el operador no dio por buenas sus llaves. El dinero vuelve con el reembolso. */
    REJECTED,

    /** Lo que sobraba ya volvió. */
    REFUNDED,
}

/** Un bolsillo de una wallet de este teléfono. */
@Serializable
@SerialName("pocket")
data class SavedPocket(
    /** La wallet que lo abrió, y a la que vuelve lo que sobre. */
    val owner: String,
    val contract: String,
    val terms: PocketTerms,
    /** Lo que sigue separado, la última vez que lo dijo la red. Hasta que se abre, lo que se aceptó separar. */
    val locked: Long,
    val createdAtMillis: Long,
    val stage: PocketStage = PocketStage.OPENING,
    /** Uno por llave, en su orden. */
    val receipts: List<SignedReceipt> = emptyList(),
    /** Los contratos ya no cobran el aporte que calcula la app: con él solo se paga sin aporte. */
    val contributionChanged: Boolean = false,
) : PocketRecord {
    override val key: String get() = pocketKey(contract, terms.pocketId)

    /** El nivel que se enseña: el más bajo de sus llaves. */
    val level: AttestationLevel? get() = receipts.maxOfOrNull { it.receipt.level }

    /** En los demás hay dinero, o lo hubo. Y de este solo cuando se sabe que no entró ni puede entrar ya. */
    override val disposable: Boolean get() = stage == PocketStage.OPENING

    /** La red dice que está abierto, y que lo abrió [owner]. */
    fun opened(): SavedPocket = if (stage == PocketStage.OPENING) copy(stage = PocketStage.OPEN) else this

    /** Llegaron sus recibos, ya comprobados. Pueden llegar después de un rechazo. */
    fun withReceipts(checked: List<SignedReceipt>): SavedPocket = when (stage) {
        PocketStage.OPEN, PocketStage.REJECTED -> copy(stage = PocketStage.READY, receipts = checked)
        else -> this
    }

    fun rejected(): SavedPocket = if (stage == PocketStage.OPEN) copy(stage = PocketStage.REJECTED) else this

    /** La red dice que se reembolsó. Que haya pasado el plazo no basta. */
    fun refunded(): SavedPocket = copy(stage = PocketStage.REFUNDED, locked = 0)

    /** Cómo está en la red. De uno que no se sabe si se abrió no dice nada: con ese identificador pudo abrirlo otra cuenta. */
    fun seen(status: PocketStatus): SavedPocket = when {
        stage == PocketStage.OPENING || stage == PocketStage.REFUNDED -> this
        status.state == PocketState.REFUNDED -> refunded()
        else -> copy(locked = status.remaining)
    }

    /** Lo que lleva el QR de [payment], que se hizo con este bolsillo. `null` si no está firmado. */
    fun container(payment: SentEnvelope): EnvelopeContainer? {
        val signature = payment.signature ?: return null
        val receipt = receipts.getOrNull(payment.envelope.keyIndex) ?: return null
        return EnvelopeContainer(contract, terms.pocketId, payment.envelope, signature, receipt.receipt, receipt.operatorKeyId, receipt.signature)
    }

    /**
     * ¿Se puede pagar con él en el ledger [ledger]? Si no se sabe cuál es, sí: el que comprueba el plazo es el
     * comercio, y aquí solo cabe avisar.
     */
    fun canPay(ledger: Long?): Boolean = stage == PocketStage.READY && (ledger == null || ledger <= terms.validUntil)

    /** ¿Admite ya el reembolso? Los sobres se cobran hasta `redeem_until`, incluido. */
    fun canRefund(ledger: Long): Boolean =
        stage != PocketStage.OPENING && stage != PocketStage.REFUNDED && ledger > terms.redeemUntil
}

/** Un pago sin señal de una wallet de este teléfono. Se guarda antes de firmarlo. */
@Serializable
@SerialName("sent")
data class SentEnvelope(
    val owner: String,
    val contract: String,
    val pocketId: String,
    val envelope: Envelope,
    /** El nombre que tenía el comercio en la pantalla, si se conocía. */
    val merchantName: String?,
    val createdAtMillis: Long,
    /** `null` hasta que se guarda la firma. Sin ella no hay QR. */
    val signature: String? = null,
    /** La llave se gastó y su firma no llegó a guardarse: nadie podrá cobrarlo. */
    val lost: Boolean = false,
    val settlement: Settlement? = null,
) : PocketRecord {
    override val key: String get() = sentKey(contract, pocketId, envelope.keyIndex)

    /** Guardado y sin firmar. La persona dice si lo firma o lo descarta. */
    val unfinished: Boolean get() = signature == null && !lost && settlement == null

    /** Firmado, y la red aún no ha dicho ni que se cobrara ni que ya no se pueda. */
    val promised: Boolean get() = signature != null && settlement == null

    /** ¿Falta saber algo de él? Si se cobró, o con qué transacción. */
    val pending: Boolean get() = promised || settlement == Settlement.Paid(lost = false)

    /** Uno firmado lo puede tener ya el comercio. Uno perdido recuerda que su llave no sirve. */
    override val disposable: Boolean get() = signature == null && !lost

    fun signed(signature: String): SentEnvelope =
        if (this.signature == null && !lost && settlement == null) copy(signature = signature) else this

    fun keyGone(): SentEnvelope = if (signature == null && settlement == null) copy(lost = true) else this

    fun settled(news: Settlement): SentEnvelope = copy(settlement = settlement.updatedBy(news))
}

/** Un pago sin señal que aceptó una wallet de este teléfono. */
@Serializable
@SerialName("received")
data class ReceivedEnvelope(
    /** Lleva todo lo que hace falta para cobrarlo. */
    @Serializable(with = ContainerText::class)
    val container: EnvelopeContainer,
    val acceptedAtMillis: Long,
    /** El nivel del teléfono de quien paga, si se comprobó el recibo. */
    val level: AttestationLevel? = null,
    /** Hasta cuándo se puede cobrar, como se calculó al aceptarlo. */
    val collectByMillis: Long? = null,
    /** El último envío. Mientras no se sepa cómo acabó, puede seguir en camino. */
    val sending: Sending? = null,
    /** Por qué no se cobró la última vez. */
    val problem: RaizErrorCode? = null,
    /** Lo que pidió esperar el relayer antes de volver a mandárselo. */
    val pause: Pause? = null,
    val settlement: Settlement? = null,
) : PocketRecord {
    override val key: String get() = receivedKey(container)

    /** Ninguno: además de una promesa de pago, es lo que recuerda que esa llave ya se vio. */
    override val disposable: Boolean get() = false

    val merchant: String get() = container.envelope.merchant

    /** ¿Queda algo que hacer con él? Cobrarlo, o encontrar la transacción que lo cobró. */
    val pending: Boolean get() = settlement == null || settlement == Settlement.Paid(lost = false)

    /** Se manda otra vez. [unanswered]: al anterior no contestó nadie. */
    fun sent(atMillis: Long, txHash: String?, unanswered: Boolean = false): ReceivedEnvelope =
        if (settlement == null) copy(sending = Sending(atMillis, txHash, unanswered), problem = null) else this

    /** A ese envío no contestó nadie. */
    fun unanswered(): ReceivedEnvelope = copy(sending = sending?.copy(unanswered = true))

    /** Se sabe que ese envío no lo cobró. Se puede intentar otra vez; por el relayer, cuando pase [pause]. */
    fun failed(why: RaizErrorCode): ReceivedEnvelope =
        if (settlement == null) copy(sending = null, problem = why) else this

    fun settled(news: Settlement): ReceivedEnvelope = copy(settlement = settlement.updatedBy(news))
}

/**
 * Una llave que ya había pagado, según la red, cuando este teléfono leyó un pago suyo con señal. El QR no lo dice, y sin señal
 * parecería un pago bueno. [digest] es el del pago que se leyó, si fue ese el que se cobró.
 */
@Serializable
@SerialName("spent")
data class SpentKey(val contract: String, val pocketId: String, val keyIndex: Int, val digest: String? = null) : PocketRecord {
    override val key: String get() = receivedKey(contract, pocketId, keyIndex)

    /** Es lo único que recuerda que esa llave ya pagó. */
    override val disposable: Boolean get() = false
}

/**
 * Un sobre enviado a cobrar. Sin [txHash], quien lo envió no ha contestado y no se sabe si entró. [unanswered]: ya se envió una vez
 * sin respuesta, y repetirlo no lo arregla. Se olvida al saber qué pasó.
 */
@Serializable
data class Sending(val atMillis: Long, val txHash: String?, val unanswered: Boolean = false)

/** [millis] desde [sinceMillis]. Con la hora del final sola, un teléfono adelantado que se pone en hora esperaría de más. */
@Serializable
data class Pause(val sinceMillis: Long, val millis: Long)

/** Cómo acabó un sobre, según la red. Ni una estimación ni lo que diga el relayer valen para esto ([EnvelopeTracker]). */
@Serializable
sealed interface Settlement {
    /** Cobrado: se leyeron la transacción y, en ella, el cobro de este sobre. [contribution] es la cifra que manda. */
    @Serializable
    @SerialName("collected")
    data class Collected(val txHash: String, val ledger: Long, val contribution: Long) : Settlement

    /** El contrato dice que está pagado, pero no se encontró en qué transacción. Con [lost], la red ya no la guarda. */
    @Serializable
    @SerialName("paid")
    data class Paid(val lost: Boolean) : Settlement

    /** Ya no se podrá cobrar. */
    @Serializable
    @SerialName("void")
    data class Void(val reason: OnlineCheck.Reason) : Settlement
}

/**
 * Lo que queda al llegar otra noticia. Un sobre pagado no deja de estarlo aunque un servidor atrasado diga otra cosa:
 * solo puede aparecer su transacción, o perderse. Y uno que ya no valía no se cobra después.
 */
private fun Settlement?.updatedBy(news: Settlement): Settlement = when {
    this == null -> news
    this is Settlement.Paid && (news is Settlement.Collected || !lost && news is Settlement.Paid) -> news
    else -> this
}
