package com.raiz.app.data.pocket

import com.raiz.app.data.chain.isContract
import com.raiz.app.data.chain.toHex
import com.soneso.stellar.sdk.StrKey
import java.nio.ByteBuffer
import java.util.Base64

/**
 * Lo que viaja en el QR: un sobre y su recibo, sin repetir campos. No lleva los mensajes firmados, y quien lo lee los
 * rearma: si los llevara, alguien podría dar por buena la firma de unos bytes y mostrar otros datos.
 */
data class EnvelopeContainer(
    val contract: String,
    val pocketId: String,
    val envelope: Envelope,
    val signature: String,
    val receipt: Receipt,
    /** Los últimos 4 bytes de la clave con la que el operador firmó el recibo. */
    val operatorKeyId: String,
    val receiptSignature: String,
) {
    /** El texto del QR. */
    fun encode(): String {
        require(envelope.keyIndex in 0..MAX_KEY_INDEX) { "índice de llave ${envelope.keyIndex}" }
        require(receipt.publicKey.startsWith(UNCOMPRESSED)) { "la clave pública no está sin comprimir" }
        val toContract = isContract(envelope.merchant)
        val merchant = when {
            toContract -> StrKey.decodeContract(envelope.merchant)
            else -> StrKey.decodeEd25519PublicKey(envelope.merchant)
        }
        val fields = StrKey.decodeContract(contract) +
            bytes(pocketId, 32) +
            envelope.keyIndex.toByte() +
            flag(toContract) +
            merchant +
            i64(envelope.amount) +
            flag(envelope.contribute) +
            bytes(signature, 64) +
            bytes(receipt.publicKey.removePrefix(UNCOMPRESSED), 64) +
            i64(receipt.cap) +
            u32(receipt.validUntil) +
            u32(receipt.redeemUntil) +
            receipt.level.code +
            u32(receipt.observedLedger) +
            bytes(operatorKeyId, 4) +
            bytes(receiptSignature, 64)
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(fields)
    }

    companion object {
        private const val PREFIX = "raiz:sobre:2:"

        /** El primer byte de toda clave pública sin comprimir. No viaja. */
        private const val UNCOMPRESSED = "04"

        /** 432 caracteres son justo 324 bytes, sin relleno ni bits de sobra: cada contenedor tiene un solo texto. */
        private val FORMAT = Regex("$PREFIX[A-Za-z0-9_-]{432}")

        /** Un bolsillo tiene como mucho 16 llaves. */
        const val MAX_KEY_INDEX = 15

        /** ¿Tiene [text] la forma de un sobre? Lo que diga dentro puede no valer. */
        fun hasFormat(text: String): Boolean = FORMAT.matches(text)

        /** Lo que dice [text], o `null` si no tiene la forma de un sobre o algún campo no vale. No mira ninguna firma. */
        fun decode(text: String): EnvelopeContainer? {
            if (!hasFormat(text)) return null
            val fields = ByteBuffer.wrap(Base64.getUrlDecoder().decode(text.removePrefix(PREFIX)))
            fun take(size: Int): ByteArray = ByteArray(size).also { fields.get(it) }
            fun hex(size: Int): String = take(size).toHex()
            fun ledger(): Long = fields.getInt().toUInt().toLong()

            val contract = StrKey.encodeContract(take(32))
            val pocketId = hex(32)
            val keyIndex = fields.get().toInt()
            val merchantKind = fields.get().toInt()
            val merchantKey = take(32)
            val amount = fields.getLong()
            val contribute = fields.get().toInt()
            val signature = hex(64)
            val publicKey = UNCOMPRESSED + hex(64)
            val cap = fields.getLong()
            val validUntil = ledger()
            val redeemUntil = ledger()
            val levelCode = fields.get()
            val observedLedger = ledger()
            val operatorKeyId = hex(4)
            val receiptSignature = hex(64)

            val level = AttestationLevel.entries.find { it.code == levelCode } ?: return null
            val valid = keyIndex in 0..MAX_KEY_INDEX && merchantKind in 0..1 && amount > 0 && contribute in 0..1 && cap > 0
            if (!valid) return null
            val merchant = when (merchantKind) {
                1 -> StrKey.encodeContract(merchantKey)
                else -> StrKey.encodeEd25519PublicKey(merchantKey)
            }
            return EnvelopeContainer(
                contract = contract,
                pocketId = pocketId,
                envelope = Envelope(keyIndex, merchant, amount, contribute == 1),
                signature = signature,
                receipt = Receipt(publicKey, cap, validUntil, redeemUntil, level, observedLedger),
                operatorKeyId = operatorKeyId,
                receiptSignature = receiptSignature,
            )
        }
    }
}
