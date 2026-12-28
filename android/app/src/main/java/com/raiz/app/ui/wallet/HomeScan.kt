package com.raiz.app.ui.wallet

import com.raiz.app.data.pocket.EnvelopeContainer
import com.raiz.app.ui.qr.PayRequest

/**
 * Abre lo que se escaneó desde Inicio, y dice si lo reconoce. Un pago sin señal va a su pantalla aunque sea para otro: con señal lo
 * puede cobrar cualquier teléfono. Al comercio de un QR se le paga; si [paysOffline], con un pago sin señal.
 */
internal fun openScanned(
    text: String,
    paysOffline: Boolean,
    onEnvelope: (text: String) -> Unit,
    onPayOffline: (merchant: String, amount: Long?) -> Unit,
    onPay: (merchant: String, amount: Long?) -> Unit,
): Boolean {
    if (EnvelopeContainer.hasFormat(text)) {
        onEnvelope(text)
        return true
    }
    val request = PayRequest.read(text) ?: return false
    val pay = if (paysOffline) onPayOffline else onPay
    pay(request.merchant, request.amount)
    return true
}
