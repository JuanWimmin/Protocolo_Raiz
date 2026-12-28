package com.raiz.app.a11y

import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.model.MerchantCategory
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.v2.PaymentQuote
import com.raiz.app.data.model.v2.PaymentReceipt
import com.raiz.app.ui.pay.PayContent
import com.raiz.app.ui.pay.PayUiState
import com.raiz.app.ui.pay.QuoteState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.ParameterizedRobolectricTestRunner.Parameters

/** El pago (C2). Su estado de carga no tiene nada que pulsar. */
@RunWith(ParameterizedRobolectricTestRunner::class)
class PayA11yTest(private val sample: Sample<PayUiState>, language: AppLanguage) {

    @get:Rule
    val screen = ScreenRule(language)

    @Test
    fun `lo que se puede pulsar tiene texto o descripcion`() = screen.assertLabeled("pago", sample) { state ->
        PayContent(
            state = state,
            onAmountChange = {},
            onToggleContribution = {},
            onRetryQuote = {},
            onConfirm = {},
            onDone = {},
            onHome = {},
            onPayOffline = {},
        )
    }

    companion object {
        private const val PRICE = 100_000_000L
        private val TX_HASH = "ab".repeat(32)

        /** Antes de pagar, con la cotización del precio y del interruptor que se muestran. */
        private fun quoted(contribution: Long) = PayUiState.Editing(
            merchantName = "Tienda de prueba",
            merchantAddress = V2Fixtures.MERCHANT,
            category = MerchantCategory.CAFE,
            price = PRICE,
            amountInput = "10",
            contribute = contribution > 0L,
            quote = QuoteState.Ready(
                PaymentQuote(
                    merchant = V2Fixtures.MERCHANT,
                    price = PRICE,
                    contribution = contribution,
                    total = PRICE + contribution,
                    contribute = contribution > 0L,
                ),
            ),
        )

        private val on = quoted(contribution = 2_000_000L)

        private val paid = PayUiState.Paid(
            receipt = PaymentReceipt(
                territoryId = V2Fixtures.TERRITORY,
                merchant = V2Fixtures.MERCHANT,
                asset = V2Fixtures.POOL,
                price = PRICE,
                contribution = 2_000_000L,
                contribute = true,
                txHash = TX_HASH,
                ledger = 42L,
            ),
            total = PRICE + 2_000_000L,
            merchantName = "Tienda de prueba",
            territoryName = "Territorio de prueba",
        )

        private val STATES = listOf<Sample<PayUiState>>(
            Sample("sin monto", controls = 3, on.copy(price = 0L, amountInput = "", quote = QuoteState.NoAmount)),
            Sample("consultando el aporte", controls = 3, on.copy(quote = QuoteState.Quoting)),
            Sample("cotizado con aporte", controls = 3, on),
            Sample("cotizado sin aporte", controls = 3, quoted(contribution = 0L)),
            Sample("cotizado desde una orden de cobro", controls = 2, on.copy(esOrdenDeCobro = true)),
            Sample("cotización fallida", controls = 4, on.copy(quote = QuoteState.Failed(RaizErrorCode.NETWORK_ERROR))),
            Sample("enviando el pago", controls = 3, on.copy(submitting = true)),
            Sample("pagado", controls = 2, paid),
            Sample("pagado sin recibo", controls = 2, PayUiState.PaidWithoutReceipt(TX_HASH)),
            Sample("pendiente de confirmar", controls = 2, PayUiState.Pending(TX_HASH)),
            Sample("no se sabe si salió", controls = 1, PayUiState.OutcomeUnknown),
            Sample("error", controls = 1, PayUiState.Error(RaizErrorCode.INSUFFICIENT_BALANCE)),
            Sample("sin red para empezar", controls = 2, PayUiState.Error(RaizErrorCode.NETWORK_ERROR, neverStarted = true)),
        )

        @JvmStatic
        @Parameters(name = "{0} · {1}")
        fun parameters(): List<Array<Any>> = STATES.inBothLanguages()
    }
}
