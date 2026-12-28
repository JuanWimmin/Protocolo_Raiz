package com.raiz.app.data.pocket

import com.raiz.app.data.chain.KeyState
import com.raiz.app.data.chain.PocketClient
import com.raiz.app.data.chain.PocketStatus
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.pocket.OnlineCheck.Paid
import com.raiz.app.data.pocket.OnlineCheck.Payable
import com.raiz.app.data.pocket.OnlineCheck.Reason
import com.raiz.app.data.pocket.OnlineCheck.Rejected
import javax.inject.Inject

/** Lo que resulta de mirar un sobre con señal. */
sealed interface OnlineCheck {
    /** Se puede cobrar ahora mismo. No hay dinero hasta que se confirma el cobro. [pocket] es el bolsillo como lo da la red. */
    data class Payable(val container: EnvelopeContainer, val pocket: PocketStatus) : OnlineCheck

    /** Este mismo sobre ya se cobró. Prueba un pago, no que sea de la venta de ahora: puede ser el QR de otro día. */
    data class Paid(val container: EnvelopeContainer, val pocket: PocketStatus) : OnlineCheck

    data class Rejected(val reason: Reason) : OnlineCheck

    /** En el orden en que se comprueban. Falta `seen`: con señal se mira al guardarlo, en [EnvelopeSettler.accept]. */
    enum class Reason {
        FORMAT, FIELD, CONTRACT, MERCHANT,

        /** El bolsillo no tiene una llave con ese índice. */
        KEY,
        SIGNATURE, CAP,

        /** Esa llave ya pagó otro sobre. */
        USED,

        /** Lo que quedaba en el bolsillo ya volvió a quien lo abrió. */
        REFUNDED,

        /** Se acabó el plazo para cobrar. */
        EXPIRED,
    }
}

/**
 * El comercio con señal: las comprobaciones de [OfflineReader], con la clave, el tope y los plazos que da la red. El
 * recibo no hace falta: solo suple a la red cuando no hay.
 */
class OnlineReader @Inject constructor(
    private val pocket: PocketClient,
    private val deployment: PocketDeploymentSource,
) {
    /**
     * Comprueba el texto de un QR y cuenta el primer motivo que falle. Si la red no contesta es un error, no un
     * rechazo. Sin [merchant] no se mira para quién es: es lo que hace quien ayuda a cobrar a otro.
     */
    suspend fun check(text: String, merchant: String?): RaizResult<OnlineCheck> {
        if (!EnvelopeContainer.hasFormat(text)) return rejected(Reason.FORMAT)
        val container = EnvelopeContainer.decode(text) ?: return rejected(Reason.FIELD)
        return check(container, merchant)
    }

    /** Lo mismo con un sobre ya leído. */
    suspend fun check(container: EnvelopeContainer, merchant: String?): RaizResult<OnlineCheck> {
        val app = when (val loaded = deployment.load()) {
            is RaizResult.Success -> loaded.data
            is RaizResult.Error -> return loaded
        }
        val envelope = container.envelope
        if (container.contract != app.contract) return rejected(Reason.CONTRACT)
        if (merchant != null && envelope.merchant != merchant) return rejected(Reason.MERCHANT)

        val status = when (val read = pocket.status(container.pocketId)) {
            is RaizResult.Success -> read.data
            is RaizResult.Error -> return read
        }
        val key = status.keys.getOrNull(envelope.keyIndex) ?: return rejected(Reason.KEY)
        val ref = PocketRef(app.networkPassphrase, app.contract, container.pocketId)
        if (!EnvelopeSignature.verify(key.publicKey, envelope.message(ref), container.signature)) return rejected(Reason.SIGNATURE)
        if (envelope.amount > status.cap) return rejected(Reason.CAP)
        return when (val state = key.state) {
            is KeyState.Redeemed -> if (state.digest == envelope.digest(ref)) RaizResult.Success(Paid(container, status)) else rejected(Reason.USED)
            KeyState.Refunded -> rejected(Reason.REFUNDED)
            // El cobro entraría, como pronto, en el ledger siguiente. El de la misma lectura, y no el último de la red: con
            // un servidor atrasado, un sobre cobrado a última hora parecería vencido.
            KeyState.Unused -> if (status.ledger >= status.redeemUntil) rejected(Reason.EXPIRED) else RaizResult.Success(Payable(container, status))
        }
    }

    private fun rejected(reason: Reason): RaizResult<OnlineCheck> = RaizResult.Success(Rejected(reason))
}
