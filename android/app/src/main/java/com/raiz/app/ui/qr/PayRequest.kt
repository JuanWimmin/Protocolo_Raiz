package com.raiz.app.ui.qr

import com.raiz.app.data.chain.isAccount
import com.raiz.app.data.chain.isContract

/** Lo que pide el QR de un comercio: a quién se le paga y, si lo fijó, cuánto. Puede ser una cuenta (`G…`) o una wallet passkey (`C…`). */
internal data class PayRequest(val merchant: String, val amount: Long? = null) {
    companion object {
        /**
         * Lee una orden de cobro, `raiz:pay?to=<dirección>&amount=<stroops>`, o una dirección sola. `null` si no es ninguna. La
         * dirección se comprueba entera, con su suma de control: sin señal no hay nadie más que diga que está mal.
         */
        fun read(text: String): PayRequest? {
            val content = text.trim()
            if (!content.startsWith(PayRequestQr.PREFIX)) return content.takeIf(::isAddress)?.let { PayRequest(it) }
            val params = content.removePrefix(PayRequestQr.PREFIX).split("&").associate {
                it.substringBefore("=") to it.substringAfter("=", missingDelimiterValue = "")
            }
            val merchant = params[PayRequestQr.PARAM_TO]?.takeIf(::isAddress) ?: return null
            val amount = params[PayRequestQr.PARAM_AMOUNT]?.toLongOrNull()?.takeIf { it > 0 } ?: return null
            return PayRequest(merchant, amount)
        }

        private fun isAddress(text: String) = isAccount(text) || isContract(text)
    }
}

/** El prefijo y los parámetros de una orden de cobro. La escribe `CobrosUiState.qrContent` y no se muestra. */
private object PayRequestQr {
    const val PREFIX = "raiz:pay?"
    const val PARAM_TO = "to"
    const val PARAM_AMOUNT = "amount"
}
