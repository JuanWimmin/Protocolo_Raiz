package com.raiz.app.ui.pay

import android.app.Activity
import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.raiz.app.R
import com.raiz.app.data.chain.PoolClient
import com.raiz.app.data.chain.TxOutcome
import com.raiz.app.data.model.MerchantCategory
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.model.abbreviated
import com.raiz.app.data.model.v2.PaymentQuote
import com.raiz.app.data.model.v2.PaymentReceipt
import com.raiz.app.data.model.v2.PaymentResult
import com.raiz.app.data.receipts.ReceiptJournal
import com.raiz.app.ui.cobros.amountInputToStroops
import com.raiz.app.ui.cobros.sanitizeAmountInput
import com.raiz.app.ui.i18n.UiText
import com.raiz.app.ui.i18n.toUiText
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

sealed interface PayUiState {
    data object Loading : PayUiState

    /**
     * Antes de pagar. El aporte y el total que se muestran son los de [validQuote]: la simulación de
     * `pay_merchant` con este precio, este interruptor y este comercio. La pantalla no calcula nada.
     *
     * El precio viene de la orden de cobro del comercio o lo escribe quien paga. Es 0 mientras no lo haya.
     */
    data class Editing(
        val merchantName: String,
        val merchantAddress: String,
        val category: MerchantCategory,
        val price: Long,
        /** El interruptor del aporte: encendido por defecto. */
        val contribute: Boolean,
        val quote: QuoteState,
        val submitting: Boolean = false,
        /** Si true, confirmar el pago exige biometría/PIN (lock activado). */
        val requireBiometric: Boolean = false,
        /** Si true, el monto vino pre-llenado desde un QR de orden de cobro. */
        val esOrdenDeCobro: Boolean = false,
        /** Lo escrito en el campo del monto, que solo sale si no es una orden de cobro. */
        val amountInput: String = "",
    ) : PayUiState {
        /** La simulación del estado actual; `null` mientras no la hay o si es de otro estado. */
        val validQuote: PaymentQuote?
            get() = (quote as? QuoteState.Ready)?.quote
                ?.takeIf { it.price == price && it.contribute == contribute && it.merchant == merchantAddress }

        /** El aporte que devolvió el contrato. */
        val contribution: Long? get() = validQuote?.contribution

        /** Lo que saldrá de la wallet: el precio más ese aporte. */
        val total: Long? get() = validQuote?.total

        /** Sin simulación válida no se puede autorizar. */
        val canConfirm: Boolean get() = validQuote != null && !submitting
    }

    /** Pago hecho, con el recibo del evento `payment_v2` de la transacción. */
    data class Paid(
        val receipt: PaymentReceipt,
        /** Precio + aporte del recibo. */
        val total: Long,
        val merchantName: String,
        /** El nombre del territorio del recibo; `null` mientras no se lee o si no se pudo leer. */
        val territoryName: String?,
    ) : PayUiState

    /** La transacción entró, pero su recibo no se pudo leer. El pago está hecho: no se repite. */
    data class PaidWithoutReceipt(val txHash: String) : PayUiState

    /** La transacción salió y no hay veredicto: puede entrar todavía. No se repite. */
    data class Pending(val txHash: String) : PayUiState

    /** No se sabe si la transacción salió, y no hay hash con el que comprobarlo. No se invita a repetirla. */
    data object OutcomeUnknown : PayUiState

    /**
     * El pago no se hizo o no se puede empezar. [text] es lo que se muestra: por defecto, el texto
     * del código. El `message` técnico del error no llega aquí; queda en el registro.
     */
    data class Error(
        val code: RaizErrorCode,
        val text: UiText = code.toUiText(),
        /** No se llegó a la red ni para empezar. Solo entonces se puede ofrecer pagar sin señal: nada ha podido salir. */
        val neverStarted: Boolean = false,
    ) : PayUiState
}

/** La simulación de `pay_merchant` que da el aporte antes de autorizar. */
sealed interface QuoteState {
    /** Aún no hay un monto que simular. */
    data object NoAmount : QuoteState

    data object Quoting : QuoteState

    data class Ready(val quote: PaymentQuote) : QuoteState

    data class Failed(val code: RaizErrorCode, val text: UiText = code.toUiText()) : QuoteState
}

/**
 * El pago v2 (C2): el comercio y el pagador, la simulación de `pay_merchant` con el interruptor del
 * aporte, el pago y su recibo. El aporte nunca se calcula aquí: es el que devuelve el contrato, en la
 * simulación y en el evento. Una cuenta `G…` firma por la puerta de C1; una wallet passkey paga por
 * el kit de smart accounts, con su `C…` como `payer`.
 */
@HiltViewModel
class PayViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val pool: PoolClient,
    private val wallet: PayerWallet,
    // C7: cada pago con recibo queda en el diario del teléfono, por dirección del pagador.
    private val receipts: ReceiptJournal = ReceiptJournal.NONE,
) : ViewModel() {

    // Dirección del comercio, vía nav arg `merchant_address`.
    private val merchantAddress: String = savedStateHandle.get<String>(ARG_MERCHANT).orEmpty()

    // Monto del QR de orden de cobro (stroops). 0 = no vino en la ruta: lo escribe quien paga.
    private val prefilledPrice: Long = savedStateHandle.get<Long>(ARG_AMOUNT)?.takeIf { it > 0L } ?: 0L

    private val _state = MutableStateFlow<PayUiState>(PayUiState.Loading)
    val state: StateFlow<PayUiState> = _state.asStateFlow()

    private var payer: Payer? = null
    private var quoteJob: Job? = null

    init {
        load()
    }

    private fun load() {
        viewModelScope.launch {
            val merchant = when (val loaded = pool.getMerchant(merchantAddress)) {
                is RaizResult.Success -> loaded.data
                is RaizResult.Error -> {
                    Log.w(TAG, "pago: no se pudo cargar el comercio ${merchantAddress.abbreviated()}: ${loaded.code} (${loaded.message})")
                    _state.value = PayUiState.Error(loaded.code, neverStarted = loaded.code == RaizErrorCode.NETWORK_ERROR)
                    return@launch
                }
            }
            val payer = wallet.payer()
            if (payer == null) {
                _state.value = PayUiState.Error(RaizErrorCode.UNAUTHORIZED, UiText.Resource(R.string.pay_error_no_wallet))
                return@launch
            }
            this@PayViewModel.payer = payer
            _state.value = PayUiState.Editing(
                merchantName = merchant.name,
                merchantAddress = merchantAddress,
                category = MerchantCategory.fromSymbol(merchant.category),
                price = prefilledPrice,
                contribute = true,
                quote = QuoteState.NoAmount,
                requireBiometric = wallet.requiresUnlock(),
                esOrdenDeCobro = prefilledPrice > 0L,
            )
            quote()
        }
    }

    /**
     * Simula `pay_merchant` con el estado actual (precio e interruptor) y la dirección del pagador,
     * `G…` o `C…`. Una simulación anterior se cancela: su respuesta ya no es la de la pantalla. Sin monto
     * no hay nada que simular. [waitMs] es lo que se espera antes, por si llega otro cambio.
     */
    private fun quote(waitMs: Long = 0L) {
        val editing = _state.value as? PayUiState.Editing ?: return
        val payer = payer ?: return
        quoteJob?.cancel()
        if (editing.price <= 0L) {
            _state.value = editing.copy(quote = QuoteState.NoAmount)
            return
        }
        _state.value = editing.copy(quote = QuoteState.Quoting)
        val price = editing.price
        val contribute = editing.contribute
        quoteJob = viewModelScope.launch {
            delay(waitMs)
            val result = pool.quotePayMerchant(payer.address, merchantAddress, price, contribute)
            if (result is RaizResult.Error) {
                Log.w(TAG, "pago: la simulación de pay_merchant falló: ${result.code} (${result.message})")
            }
            _state.update { current ->
                // Solo la respuesta del estado que se simuló; si cambió entretanto, se descarta.
                if (current !is PayUiState.Editing || current.price != price || current.contribute != contribute) {
                    current
                } else {
                    when (result) {
                        is RaizResult.Success -> current.copy(quote = QuoteState.Ready(result.data))
                        is RaizResult.Error -> current.copy(quote = QuoteState.Failed(result.code))
                    }
                }
            }
        }
    }

    /**
     * El monto que escribe quien paga, cuando el comercio no lo fijó en su QR. Se simula cuando deja de
     * escribir, no en cada tecla. No cambia mientras se envía el pago.
     */
    fun updateAmount(text: String) {
        val editing = _state.value as? PayUiState.Editing ?: return
        if (editing.submitting || editing.esOrdenDeCobro) return
        val amount = sanitizeAmountInput(text, editing.amountInput)
        val price = amountInputToStroops(amount)
        _state.value = editing.copy(amountInput = amount, price = price)
        if (price != editing.price) quote(waitMs = TYPING_PAUSE_MS)
    }

    /** Cambia el interruptor del aporte y vuelve a simular. No mientras se envía el pago. */
    fun toggleContribution() {
        val editing = _state.value as? PayUiState.Editing ?: return
        if (editing.submitting) return
        _state.value = editing.copy(contribute = !editing.contribute)
        quote()
    }

    /** Vuelve a simular tras una simulación fallida. */
    fun retryQuote() {
        val editing = _state.value as? PayUiState.Editing ?: return
        if (editing.submitting || editing.quote !is QuoteState.Failed) return
        quote()
    }

    /**
     * Paga con el estado de la simulación válida: sin ella no hace nada. El [activity] es obligatorio
     * para la wallet passkey (el Credential Manager necesita un Activity para pedir la passkey); sin
     * él, o sin el kit de su cuenta, el pago no sale y nunca se firma con otra clave. Una cuenta `G…`
     * lo ignora.
     *
     * Un pago que ya salió entra aunque la pantalla se cierre. Por eso ni la espera ni el recibo se
     * cancelan con ella: si no, el pago no quedaría en el historial.
     */
    fun confirm(activity: Activity? = null) {
        val editing = _state.value as? PayUiState.Editing ?: return
        val quote = editing.validQuote ?: return
        if (editing.submitting) return
        val payer = payer ?: return
        _state.value = editing.copy(submitting = true)

        viewModelScope.launch {
            withContext(NonCancellable) { pay(payer, activity, quote, editing) }
        }
    }

    private suspend fun pay(payer: Payer, activity: Activity?, quote: PaymentQuote, editing: PayUiState.Editing) {
        val result = when (payer) {
            is Payer.Account -> pool.payMerchant(payer.signer, quote)
            is Payer.SmartAccount -> {
                val kit = payer.caller(activity)?.takeIf { it.accountId == payer.address }
                if (kit == null) {
                    Log.w(TAG, "pago con passkey: no hay kit para ${payer.address.abbreviated()} (Activity: ${activity != null})")
                    _state.value = PayUiState.Error(RaizErrorCode.UNAUTHORIZED)
                    return
                }
                pool.payMerchant(kit, quote)
            }
        }
        when (result) {
            is RaizResult.Error -> {
                Log.w(TAG, "pago: no se completó: ${result.code} (${result.message})")
                _state.value = when (result.code) {
                    RaizErrorCode.OUTCOME_UNKNOWN -> PayUiState.OutcomeUnknown
                    // No se firmó nada. El total de la pantalla ya no vale: hay que pedir otro, y verlo, antes de pagar.
                    RaizErrorCode.PAYMENT_CHANGED -> editing.copy(quote = QuoteState.Failed(result.code))
                    else -> PayUiState.Error(result.code)
                }
            }
            is RaizResult.Success -> settle(result.data, editing.merchantName)
        }
    }

    /** El resultado de un pago que salió: con recibo, sin recibo o pendiente. Ninguno se repite. */
    private fun settle(outcome: TxOutcome<PaymentResult>, merchantName: String) {
        when (outcome) {
            is TxOutcome.Confirmed -> {
                val receipt = outcome.value.receipt
                val total = receipt?.let { PoolClient.totalOf(it.price, it.contribution) }
                if (receipt == null || total == null) {
                    Log.w(TAG, "pago: ${outcome.txHash} confirmado sin recibo legible")
                    _state.value = PayUiState.PaidWithoutReceipt(outcome.txHash)
                } else {
                    _state.value = PayUiState.Paid(receipt, total, merchantName, territoryName = null)
                    payer?.let { receipts.record(it.address, receipt) }
                    nameTerritory(receipt)
                }
            }
            is TxOutcome.ConfirmedUnreadable -> {
                Log.w(TAG, "pago: ${outcome.txHash} confirmado, sin valor legible")
                _state.value = PayUiState.PaidWithoutReceipt(outcome.txHash)
            }
            is TxOutcome.Pending -> {
                Log.w(TAG, "pago: ${outcome.txHash} enviado sin veredicto")
                _state.value = PayUiState.Pending(outcome.txHash)
            }
        }
    }

    /**
     * El nombre del territorio del recibo, leído después de mostrarlo: el pago ya está hecho y no
     * espera a esta lectura. Si falla, el recibo se queda con el identificador.
     */
    private fun nameTerritory(receipt: PaymentReceipt) {
        viewModelScope.launch {
            val name = when (val territory = pool.getTerritory(receipt.territoryId)) {
                is RaizResult.Success -> territory.data.name.ifBlank { null }
                is RaizResult.Error -> {
                    Log.w(TAG, "pago: no se pudo leer el territorio ${receipt.territoryId}: ${territory.code}")
                    null
                }
            } ?: return@launch
            _state.update { current ->
                if (current is PayUiState.Paid && current.receipt == receipt) current.copy(territoryName = name) else current
            }
        }
    }

    private companion object {
        const val TAG = "RAIZ"
        const val ARG_MERCHANT = "merchant_address"
        const val ARG_AMOUNT = "amount_stroops"

        /** Lo que se espera tras la última tecla del monto antes de simular el pago. */
        const val TYPING_PAUSE_MS = 400L
    }
}
