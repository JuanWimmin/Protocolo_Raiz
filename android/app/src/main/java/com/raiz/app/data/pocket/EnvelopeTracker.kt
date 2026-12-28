package com.raiz.app.data.pocket

import com.raiz.app.data.chain.PocketClient
import com.raiz.app.data.chain.PocketStatus
import com.raiz.app.data.chain.TxOutcome
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import javax.inject.Inject

/** Qué ha pasado con un sobre, según la red y nadie más. */
class EnvelopeTracker @Inject constructor(
    private val reader: OnlineReader,
    private val pocket: PocketClient,
    private val deployment: PocketDeploymentSource,
) {
    /**
     * Cómo acabó [container], o `null` si aún se puede cobrar. Si la red no contesta es un error, y no se sabe nada
     * nuevo. [txHash] es la transacción con la que quizá se cobró, si se conoce.
     */
    suspend fun look(container: EnvelopeContainer, txHash: String?): RaizResult<Settlement?> {
        val check = when (val read = reader.check(container, merchant = null)) {
            is RaizResult.Success -> read.data
            is RaizResult.Error -> return read
        }
        return when (check) {
            is OnlineCheck.Payable -> RaizResult.Success(null)
            is OnlineCheck.Paid -> RaizResult.Success(payment(container, check.pocket, txHash))
            is OnlineCheck.Rejected ->
                if (check.reason == OnlineCheck.Reason.CONTRACT) {
                    // Es de un contrato que esta versión de la app no conoce. Eso no quiere decir que no valga.
                    RaizResult.Error(RaizErrorCode.OFFLINE_PAYMENTS_OFF, "el sobre es de otro contrato")
                } else {
                    RaizResult.Success(Settlement.Void(check.reason))
                }
        }
    }

    /**
     * El contrato dice que está pagado. Falta leer con qué transacción, y que en ella esté el cobro de este sobre: el
     * hash lo puede haber dado el relayer, y puede ser de otra. Si no se sabe, o no era esa, se busca en los eventos.
     * Los plazos son los de la red. Los del recibo no: con señal nadie lo comprueba, y puede ser inventado.
     */
    private suspend fun payment(container: EnvelopeContainer, status: PocketStatus, txHash: String?): Settlement {
        val app = deployment.load().getOrNull() ?: return Settlement.Paid(lost = false)
        val digest = container.envelope.digest(PocketRef(app.networkPassphrase, app.contract, container.pocketId))
        txHash?.let { collected(it, digest) }?.let { return it }

        // El contrato no admite más ledgers entre abrir un bolsillo y el último para pagar: antes no pudo cobrarse nada.
        val since = (status.validUntil - MAX_WINDOW).coerceAtLeast(1)
        val sweep = pocket.redemptions(container.pocketId, container.envelope.merchant, since).getOrNull()
            ?: return Settlement.Paid(lost = false)
        val event = sweep.events.find { it.value.digest == digest }
        // Solo está perdido si la red ya no guarda ninguno de los ledgers en que se pudo cobrar.
            ?: return Settlement.Paid(lost = sweep.latestLedger - status.redeemUntil > EVENTS_KEPT)
        return collected(event.txHash, digest) ?: Settlement.Paid(lost = false)
    }

    private suspend fun collected(txHash: String, digest: String): Settlement.Collected? {
        val outcome = pocket.redemption(txHash, digest).getOrNull() as? TxOutcome.Confirmed ?: return null
        return outcome.value?.let { Settlement.Collected(txHash, outcome.ledger, it.contribution) }
    }

    private companion object {
        /** Los ledgers cuyos eventos guardan los servidores de la red: unos 7 días. */
        const val EVENTS_KEPT = 120_960L

        /** El `MAX_WINDOW` del contrato. */
        const val MAX_WINDOW = 120_960L
    }
}
