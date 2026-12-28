package com.raiz.app.data.pocket

import com.raiz.app.data.chain.toHex
import com.raiz.app.data.pocket.EnvelopeCheck.Accepted
import com.raiz.app.data.pocket.EnvelopeCheck.Reason
import com.raiz.app.data.pocket.EnvelopeCheck.Rejected
import com.soneso.stellar.sdk.KeyPair
import com.soneso.stellar.sdk.StrKey

/** Lo que resulta de leer un sobre sin señal. */
sealed interface EnvelopeCheck {
    /** Una promesa firmada, no dinero confirmado. */
    data class Accepted(val container: EnvelopeContainer) : EnvelopeCheck

    data class Rejected(val reason: Reason) : EnvelopeCheck

    /** Los motivos de la especificación, en el orden en que se comprueban. */
    enum class Reason {
        FORMAT, FIELD, CONTRACT, MERCHANT, OPERATOR_KEY, RECEIPT, SIGNATURE, CAP, WINDOW,

        /** Se acabó el plazo para pagar con él, o este teléfono no puede estimar en qué ledger va la red. */
        EXPIRED,

        /** Este teléfono ya aceptó un sobre de la misma llave. */
        SEEN,
    }
}

/** El comercio sin señal: su dirección y lo que trae la app. */
class OfflineReader(
    private val networkPassphrase: String,
    private val contract: String,
    private val asset: String,
    private val merchant: String,
    private val operatorKeys: List<String>,
) {
    /**
     * Comprueba el texto de un QR, sin red, y cuenta el primer motivo que falle. [ledger] es el de ahora según
     * [LedgerClock], o `null` si no se puede estimar. [seen] dice si este teléfono ya aceptó un sobre de esa llave.
     */
    suspend fun check(text: String, ledger: Long?, seen: (EnvelopeContainer) -> Boolean): EnvelopeCheck {
        if (!EnvelopeContainer.hasFormat(text)) return Rejected(Reason.FORMAT)
        val container = EnvelopeContainer.decode(text) ?: return Rejected(Reason.FIELD)
        val envelope = container.envelope
        val receipt = container.receipt
        // key_id son 4 bytes, y dos claves del operador pueden compartirlo: vale el recibo de cualquiera de ellas.
        val operators = operatorKeys.filter { keyId(it) == container.operatorKeyId }
        val pocket = PocketRef(networkPassphrase, container.contract, container.pocketId)
        val statement = receipt.statement(pocket, asset, envelope.keyIndex)
        val receiptSignature = bytes(container.receiptSignature, 64)
        val reason = when {
            container.contract != contract -> Reason.CONTRACT
            envelope.merchant != merchant -> Reason.MERCHANT
            operators.isEmpty() -> Reason.OPERATOR_KEY
            operators.none { KeyPair.fromAccountId(it).verify(statement, receiptSignature) } -> Reason.RECEIPT
            !EnvelopeSignature.verify(receipt.publicKey, envelope.message(pocket), container.signature) -> Reason.SIGNATURE
            envelope.amount > receipt.cap -> Reason.CAP
            receipt.redeemUntil - receipt.validUntil < MIN_REDEEM_WINDOW -> Reason.WINDOW
            ledger == null || ledger > receipt.validUntil -> Reason.EXPIRED
            seen(container) -> Reason.SEEN
            else -> return Accepted(container)
        }
        return Rejected(reason)
    }

    companion object {
        /** Los ledgers que se exigen entre los dos plazos del bolsillo: unas 48 horas para volver a tener señal y cobrar. */
        const val MIN_REDEEM_WINDOW = 34_560L

        /** Cómo dice un recibo qué clave del operador lo firmó: los últimos 4 bytes. */
        fun keyId(operatorKey: String): String = StrKey.decodeEd25519PublicKey(operatorKey).toHex().takeLast(8)
    }
}
