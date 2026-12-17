package com.raiz.app.data.receipts

import android.util.Log
import com.raiz.app.data.model.v2.PaymentReceipt
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Un pago a un comercio hecho desde este teléfono: su recibo y la hora del teléfono al guardarlo. */
data class PayerPayment(val receipt: PaymentReceipt, val paidAtMillis: Long)

/**
 * El diario de recibos (C7): los recibos de los pagos a comercios que salieron de este teléfono,
 * por dirección del pagador. Es la fuente del historial del perfil y del pasaporte de la wallet,
 * porque la red no deja buscar los pagos de un pagador: el evento `payment_v2` no lo lleva (regla
 * de privacidad 3 del plan) y la app no pide eventos filtrados por su dirección.
 *
 * Solo entran pagos con recibo: un pago confirmado sin recibo legible, o pendiente, no se guarda.
 * Lo guardado se pierde al desinstalar la app y al cerrar sesión, con el resto de la wallet.
 */
interface ReceiptJournal {

    /** Guarda [receipt] en el diario de [payer]. Nunca lanza: si no puede guardarlo, lo registra. */
    fun record(payer: String, receipt: PaymentReceipt)

    /** Los pagos de [payer], del más reciente al más antiguo. Vacío si no hay o no se pueden leer. */
    fun payments(payer: String): List<PayerPayment>

    companion object {
        /** Un diario que no guarda nada. */
        val NONE: ReceiptJournal = object : ReceiptJournal {
            override fun record(payer: String, receipt: PaymentReceipt) = Unit
            override fun payments(payer: String): List<PayerPayment> = emptyList()
        }
    }
}

/** Dónde vive el diario: un texto por dirección, en el almacén cifrado (`SecureWalletStore`). */
interface ReceiptJournalStorage {
    fun readReceipts(address: String): String?
    fun writeReceipts(address: String, encoded: String)
}

/**
 * El diario sobre el almacén cifrado del teléfono. Guarda como mucho [MAX_PER_ADDRESS] recibos por
 * dirección: al pasar del tope sale el más antiguo. Un recibo con el hash de transacción de otro ya
 * guardado no se repite. Si lo guardado no se puede leer, se descarta y el diario sigue vacío.
 */
@Singleton
class DeviceReceiptJournal internal constructor(
    private val storage: ReceiptJournalStorage,
    private val clock: () -> Long,
) : ReceiptJournal {

    @Inject
    constructor(storage: ReceiptJournalStorage) : this(storage, System::currentTimeMillis)

    private val lock = Any()

    override fun record(payer: String, receipt: PaymentReceipt) {
        if (payer.isBlank()) return
        try {
            synchronized(lock) {
                val current = read(payer)
                if (current.any { it.receipt.txHash == receipt.txHash }) return
                val next = (listOf(PayerPayment(receipt, clock())) + current).take(MAX_PER_ADDRESS)
                storage.writeReceipts(payer, encode(next))
            }
        } catch (e: Exception) {
            Log.w(TAG, "diario: no se pudo guardar el recibo de ${receipt.txHash}: ${e.message}")
        }
    }

    override fun payments(payer: String): List<PayerPayment> =
        try {
            synchronized(lock) { read(payer) }
        } catch (e: Exception) {
            Log.w(TAG, "diario: no se pudo leer: ${e.message}")
            emptyList()
        }

    private fun read(payer: String): List<PayerPayment> {
        val encoded = storage.readReceipts(payer) ?: return emptyList()
        return try {
            json.decodeFromString(StoredJournal.serializer(), encoded).payments.map { it.toPayment() }
        } catch (e: Exception) {
            Log.w(TAG, "diario: datos ilegibles, se descartan: ${e.message}")
            emptyList()
        }
    }

    private fun encode(payments: List<PayerPayment>): String =
        json.encodeToString(StoredJournal.serializer(), StoredJournal(VERSION, payments.map(StoredPayment::of)))

    companion object {
        /** El tope de recibos por dirección: unos 400 bytes cada uno, unos 80 kB con el tope lleno. */
        const val MAX_PER_ADDRESS = 200
        private const val VERSION = 1
        private const val TAG = "RAIZ"
        private val json = Json { ignoreUnknownKeys = true }
    }
}

@Serializable
private data class StoredJournal(val version: Int, val payments: List<StoredPayment>)

@Serializable
private data class StoredPayment(
    val territoryId: String,
    val merchant: String,
    val asset: String,
    val price: Long,
    val contribution: Long,
    val contribute: Boolean,
    val txHash: String,
    val ledger: Long,
    val paidAtMillis: Long,
) {
    fun toPayment() = PayerPayment(
        PaymentReceipt(territoryId, merchant, asset, price, contribution, contribute, txHash, ledger),
        paidAtMillis,
    )

    companion object {
        fun of(payment: PayerPayment): StoredPayment = with(payment.receipt) {
            StoredPayment(territoryId, merchant, asset, price, contribution, contribute, txHash, ledger, payment.paidAtMillis)
        }
    }
}
