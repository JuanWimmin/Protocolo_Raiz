package com.raiz.app.data.receipts

import com.raiz.app.data.model.PaymentRecord
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.stellar.HorizonStream
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * De dónde sale el historial de pagos a comercios de un pagador. Hoy, del diario del teléfono: la
 * red no deja buscar los pagos por pagador y la app no pide eventos filtrados por su dirección.
 * La decisión es provisional y la toma el dueño: si elige otra fuente (por ejemplo, los eventos del
 * token), solo cambia esta pieza.
 */
interface PayerHistory {
    suspend fun payments(payer: String): List<PayerPayment>
}

/** El historial que sale del diario de recibos: solo los pagos hechos desde este teléfono. */
class JournalPayerHistory @Inject constructor(private val journal: ReceiptJournal) : PayerHistory {
    override suspend fun payments(payer: String): List<PayerPayment> =
        withContext(Dispatchers.IO) { journal.payments(payer) }
}

/** Los pagos clásicos de una cuenta (Horizon): envíos y recepciones que no pasan por el Pool. */
fun interface ClassicPayments {
    suspend fun history(account: String, limit: Int): RaizResult<List<PaymentRecord>>
}

class HorizonClassicPayments @Inject constructor(private val horizon: HorizonStream) : ClassicPayments {
    override suspend fun history(account: String, limit: Int): RaizResult<List<PaymentRecord>> =
        horizon.paymentHistory(account, limit)
}
