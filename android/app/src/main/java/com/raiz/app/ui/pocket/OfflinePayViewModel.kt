package com.raiz.app.ui.pocket

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.raiz.app.R
import com.raiz.app.data.local.MerchantCache
import com.raiz.app.data.local.SavedMerchants
import com.raiz.app.data.model.MerchantCategory
import com.raiz.app.data.model.RaizConstants
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.model.abbreviated
import com.raiz.app.data.pocket.Contribution
import com.raiz.app.data.pocket.EnvelopeInbox
import com.raiz.app.data.pocket.EnvelopeSigner
import com.raiz.app.data.pocket.LedgerClock
import com.raiz.app.data.pocket.PhoneClock
import com.raiz.app.data.pocket.SavedPocket
import com.raiz.app.data.pocket.SentEnvelope
import com.raiz.app.ui.cobros.amountInputToStroops
import com.raiz.app.ui.cobros.sanitizeAmountInput
import com.raiz.app.ui.i18n.UiText
import com.raiz.app.ui.i18n.toUiText
import com.raiz.app.ui.pay.PayerWallet
import com.raiz.app.ui.qr.PayRequest
import dagger.hilt.android.lifecycle.HiltViewModel
import java.math.BigDecimal
import javax.inject.Inject
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** A quién se le puede pagar. */
internal data class Payee(
    val address: String,
    val name: String? = null,
    val category: MerchantCategory? = null,
    /** Cuándo leyó este teléfono la lista en la que está. `null` si no está en ninguna. */
    val listedAtMillis: Long? = null,
) {
    val title: String get() = name?.ifBlank { null } ?: address.abbreviated()
}

/** Lo que se va a firmar. */
internal data class OfflinePayment(val payee: Payee, val amount: Long, val contribute: Boolean)

internal enum class OfflinePayView {
    LOADING,
    BLOCKED,

    /** No hay con qué pagar. */
    NO_MONEY,

    /** Falta decir a quién. */
    PICK,
    PAY,
}

internal data class OfflinePayState(
    val loading: Boolean = true,
    /** Lo guardado no se puede leer. */
    val blocked: UiText? = null,
    /** El bolsillo con el que se paga, y cuántos pagos le quedan. */
    val pocket: SavedPocket? = null,
    val left: Int = 0,
    val now: Moment = Moment(),
    val merchants: List<Payee> = emptyList(),
    val payee: Payee? = null,
    /** Los pagos ya firmados que no constan como cobrados y todavía se pueden cobrar, a cualquier comercio. */
    val waiting: List<SentEnvelope> = emptyList(),
    /** Quien paga dijo que sí a un comercio que no está en la lista. */
    val acceptsUnknown: Boolean = false,
    val amountInput: String = "",
    val wantsToContribute: Boolean = true,
    /** El pago, ya guardado y con su llave apartada. Si la firma falla, se repite este y no otro. */
    val prepared: SentEnvelope? = null,
    val signing: Boolean = false,
    val problem: UiText? = null,
    /** Firmado y guardado: hay que enseñar su QR. */
    val signed: SentEnvelope? = null,
    val requireUnlock: Boolean = false,
) {
    val view: OfflinePayView
        get() = when {
            blocked != null -> OfflinePayView.BLOCKED
            loading -> OfflinePayView.LOADING
            // La última llave ya puede estar apartada para el pago que hay en la pantalla.
            prepared == null && !signing && !canPay -> OfflinePayView.NO_MONEY
            payee == null -> OfflinePayView.PICK
            else -> OfflinePayView.PAY
        }

    private val canPay: Boolean get() = pocket != null && now.canPay(pocket, left)

    val amount: Long get() = amountInputToStroops(amountInput)

    val overCap: Boolean get() = pocket != null && amount > pocket.terms.cap

    /** Con otro porcentaje en los contratos, la cifra de la app sería falsa: se paga sin aporte. */
    val canContribute: Boolean get() = pocket?.contributionChanged != true

    /** Con el pago ya apartado, lo que lleva él: es lo que se firmaría. */
    val contribute: Boolean get() = prepared?.envelope?.contribute ?: (wantsToContribute && canContribute)

    /** El aporte, calculado en el teléfono: sin señal no hay a quién preguntar. No se firma ni se guarda. */
    val contribution: Long? get() = amount.takeIf { it > 0 && !overCap }?.let { if (contribute) Contribution.of(it) else 0 }

    val total: Long? get() = contribution?.let { amount + it }

    /** Los que ya tiene el comercio elegido. El que se firma en esta pantalla no es otro. */
    val already: List<SentEnvelope> get() = waiting.filter { it.envelope.merchant == payee?.address && it.key != prepared?.key }

    /** Los datos del pago no se tocan mientras se firma, ni cuando ya está guardado sin firmar. */
    val editable: Boolean get() = !signing && prepared == null

    /** Lo que se firmaría ahora, o `null` si falta algo. */
    val payment: OfflinePayment?
        get() = payee
            ?.takeIf { amount > 0 && !overCap && (it.listedAtMillis != null || acceptsUnknown) }
            ?.let { OfflinePayment(it, amount, contribute) }
}

/**
 * Pagar sin señal: a quién, cuánto y con o sin aporte. Todo sale del teléfono. El sobre se guarda antes de firmarlo, y su QR no
 * aparece hasta que la firma está guardada también.
 */
@HiltViewModel
class OfflinePayViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val inbox: EnvelopeInbox,
    private val merchants: MerchantCache,
    private val signer: EnvelopeSigner,
    private val clock: LedgerClock,
    private val phone: PhoneClock,
    private val wallet: PayerWallet,
) : ViewModel() {
    private val _state = MutableStateFlow(OfflinePayState())
    internal val state: StateFlow<OfflinePayState> = _state.asStateFlow()

    private val looking = Mutex()

    init {
        val merchant = savedStateHandle.get<String>(ARG_MERCHANT).orEmpty()
        val amount = savedStateHandle.get<Long>(ARG_AMOUNT) ?: 0
        viewModelScope.launch {
            val listed = merchants.all().values.payees()
            _state.update { it.copy(merchants = listed) }
            if (merchant.isNotEmpty()) request(PayRequest(merchant, amount.takeIf { it > 0 }))
            inbox.mine().collect { look() }
        }
    }

    /** El bolsillo como está guardado ahora, con las llaves que le quedan y el ledger que se estima. */
    suspend fun look() = looking.withLock {
        when (val mine = inbox.now()) {
            is RaizResult.Error -> _state.update { it.copy(blocked = mine.code.toUiText()) }
            is RaizResult.Success -> {
                val pocket = mine.data.current
                val left = pocket?.let { signer.left(it).getOrNull() } ?: 0
                val now = Moment.of(clock, phone)
                val waiting = mine.data.sent.filter { it.state(mine.data.pocketOf(it), now) == SentState.WAITING }
                // Lo de la huella, a la vez que lo demás: hasta entonces la pantalla no deja firmar.
                _state.update {
                    it.copy(
                        loading = false, blocked = null, pocket = pocket, left = left, now = now, waiting = waiting,
                        requireUnlock = wallet.requiresUnlock(),
                    )
                }
            }
        }
    }

    /** Lo que pide el QR de un comercio, escaneado aquí o antes de llegar. */
    internal fun request(request: PayRequest) {
        choose(_state.value.merchants.find { it.address == request.merchant } ?: Payee(request.merchant))
        if (request.amount != null) updateAmount(BigDecimal.valueOf(request.amount, RaizConstants.USDC_DECIMALS).stripTrailingZeros().toPlainString())
    }

    /** Lo que leyó la cámara. */
    fun scanned(text: String) {
        val request = PayRequest.read(text)
        if (request != null) request(request) else _state.update { it.copy(problem = UiText.Resource(R.string.wallet_scan_invalid_qr)) }
    }

    /** `null` es volver a elegir. */
    internal fun choose(payee: Payee?) = edit { it.copy(payee = payee, acceptsUnknown = false) }

    fun acceptUnknown(accepts: Boolean) = edit { it.copy(acceptsUnknown = accepts) }

    fun updateAmount(text: String) = edit { it.copy(amountInput = sanitizeAmountInput(text, it.amountInput)) }

    fun toggleContribution() = edit { it.copy(wantsToContribute = !it.wantsToContribute) }

    private fun edit(change: (OfflinePayState) -> OfflinePayState) = _state.update { if (it.editable) change(it).copy(problem = null) else it }

    /**
     * Firma [shown], lo que enseñaba la pantalla al tocar el botón. Si entretanto cambió algo, no se firma: hay que verlo antes.
     * Lo que empieza termina aunque se cierre la pantalla, y queda en Mis sobres.
     */
    internal fun sign(shown: OfflinePayment) {
        val now = _state.value
        val pocket = now.pocket ?: return
        if (now.signing || now.payment != shown || now.view != OfflinePayView.PAY) return
        _state.update { it.copy(signing = true, problem = null) }
        viewModelScope.launch {
            withContext(NonCancellable) {
                val prepared = now.prepared?.let { RaizResult.Success(it) }
                    ?: signer.prepare(pocket, shown.payee.address, shown.payee.name, shown.amount, shown.contribute)
                when (prepared) {
                    is RaizResult.Error -> fail(prepared.code)
                    is RaizResult.Success -> sign(prepared.data)
                }
                look()
                _state.update { it.copy(signing = false) }
            }
        }
    }

    private suspend fun sign(prepared: SentEnvelope) {
        _state.update { it.copy(prepared = prepared) }
        when (val signed = signer.sign(prepared)) {
            is RaizResult.Error -> fail(signed.code)
            is RaizResult.Success -> _state.update {
                if (signed.data.signature != null) {
                    it.copy(signed = signed.data)
                } else {
                    // Su llave se gastó sin dejar firma. Si queda otra, se puede empezar de nuevo.
                    it.copy(prepared = null, problem = UiText.Resource(R.string.pocket_sent_lost_text))
                }
            }
        }
    }

    /** Olvida el pago que no se llegó a firmar, y se puede cambiar lo que haga falta. */
    fun discard() {
        val prepared = _state.value.prepared ?: return
        if (_state.value.signing) return
        viewModelScope.launch {
            when (val discarded = signer.discard(prepared)) {
                is RaizResult.Error -> fail(discarded.code)
                is RaizResult.Success -> _state.update { it.copy(prepared = null, problem = null) }
            }
            look()
        }
    }

    private fun fail(code: RaizErrorCode) = _state.update { it.copy(problem = code.toUiText()) }

    /** Los de todas las listas guardadas, por su nombre. Uno que esté en dos, con la más reciente. */
    private fun Collection<SavedMerchants>.payees(): List<Payee> =
        sortedByDescending { it.readAtMillis }
            .flatMap { list -> list.merchants.map { Payee(it.address, it.name, MerchantCategory.fromSymbol(it.category), list.readAtMillis) } }
            .distinctBy { it.address }
            .sortedBy { it.title.lowercase() }

    companion object {
        const val ARG_MERCHANT = "merchant_address"
        const val ARG_AMOUNT = "amount_stroops"
    }
}
