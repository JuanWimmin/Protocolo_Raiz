package com.raiz.app.ui.pocket

import android.app.Activity
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.raiz.app.R
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.pocket.EnvelopeInbox
import com.raiz.app.data.pocket.EnvelopeKeys
import com.raiz.app.data.pocket.EnvelopeSigner
import com.raiz.app.data.pocket.LedgerClock
import com.raiz.app.data.pocket.OfflineMoney
import com.raiz.app.data.pocket.OpeningQuote
import com.raiz.app.data.pocket.PhoneClock
import com.raiz.app.data.pocket.PocketKeeper
import com.raiz.app.data.pocket.PocketOpener
import com.raiz.app.data.pocket.PocketStage
import com.raiz.app.data.pocket.SavedPocket
import com.raiz.app.data.pocket.SentEnvelope
import com.raiz.app.data.wallet.SignerWallet
import com.raiz.app.data.wallet.WalletSigner
import com.raiz.app.ui.cobros.amountInputToStroops
import com.raiz.app.ui.cobros.sanitizeAmountInput
import com.raiz.app.ui.i18n.UiText
import com.raiz.app.ui.i18n.toUiText
import com.raiz.app.ui.pay.PayerWallet
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Lo que enseña la pantalla. */
internal enum class PocketView {
    LOADING,

    /** No hay wallet, o lo guardado no se puede leer. */
    BLOCKED,
    UNSUPPORTED,

    /** Separar dinero. */
    FORM,

    /** Se mandó separar y no se sabe si entró. */
    DOUBTFUL,
    NO_RECEIPTS,
    READY,
    REJECTED,

    /** Ya no se puede pagar con él: queda ver qué pasó con sus pagos y recuperar lo que sobre. */
    SPENT,
}

/**
 * Lo que se está haciendo. Hasta que acabe no se empieza otra cosa. [noSignal] es lo que se dice si se corta la red: el texto de
 * siempre manda comprobar si la operación salió, y aquí se sabe. [noAnswer], si se mandó y no se supo más.
 */
internal enum class PocketWork(@StringRes val noSignal: Int?, @StringRes val noAnswer: Int? = null) {
    OPENING(R.string.pocket_open_interrupted),
    RESUMING(R.string.pocket_doubtful_still, noAnswer = R.string.pocket_doubtful_still),
    RECEIPTS(R.string.pocket_no_receipts_no_signal),
    REFUNDING(R.string.pocket_refund_no_signal, noAnswer = R.string.pocket_refund_unknown),
    SIGNING(null),
}

/** Lo que costaría separar lo que dice el formulario. Lo dice el contrato, y no la app. */
internal sealed interface Cost {
    data object NoCap : Cost
    data object Asking : Cost
    data class Known(val quote: OpeningQuote) : Cost
    data class Failed(val code: RaizErrorCode) : Cost
}

internal data class OpenForm(
    /** Con un pago de hasta 26 USDC se separan 26,52: caben en los 30 de un pedido. */
    val capInput: String = "26",
    val count: Int = 1,
    val cost: Cost = Cost.Asking,
    /** Se está comprobando que lo que se separe vaya a servir para pagar. */
    val checking: Boolean = true,
    /** Por qué no serviría. */
    val obstacle: RaizErrorCode? = null,
) {
    val cap: Long get() = amountInputToStroops(capInput)

    /** La cifra que se puede separar ahora mismo, o `null`. */
    val ready: Long? get() = (cost as? Cost.Known)?.quote?.takeIf { it.enough && !checking && obstacle == null }?.locked

    /** Lo que impide separarlo. */
    val problem: UiText?
        get() = when {
            obstacle != null -> problemText(obstacle)
            cost is Cost.Failed -> problemText(cost.code)
            cost is Cost.Known && !cost.quote.enough -> problemText(RaizErrorCode.INSUFFICIENT_BALANCE)
            else -> null
        }

    /** ¿Sirve de algo volver a preguntar sin cambiar nada? */
    val canRetry: Boolean get() = obstacle != null || cost is Cost.Failed && cost.code != RaizErrorCode.INSUFFICIENT_BALANCE

    private fun problemText(code: RaizErrorCode): UiText = when (code) {
        RaizErrorCode.NETWORK_ERROR -> UiText.Resource(R.string.pocket_open_no_signal)
        RaizErrorCode.INSUFFICIENT_BALANCE -> UiText.Resource(R.string.pocket_open_not_enough)
        else -> code.toUiText()
    }
}

internal data class PocketUiState(
    /** Lo guardado de esta wallet. `null` mientras se lee. */
    val money: OfflineMoney? = null,
    val blocked: UiText? = null,
    val supported: Boolean = true,
    /** Cuántos pagos quedan en [pocket]. */
    val left: Int = 0,
    val now: Moment = Moment(),
    /** Se va a separar más dinero, aunque haya un bolsillo. */
    val opensAnother: Boolean = false,
    val form: OpenForm = OpenForm(),
    val work: PocketWork? = null,
    /** Cómo acabó lo último que se hizo: mal, o bien. */
    val problem: UiText? = null,
    val done: UiText? = null,
    /** Un pago que se acaba de firmar aquí: hay que enseñar su QR. */
    val signed: SentEnvelope? = null,
    val requireUnlock: Boolean = false,
) {
    val pocket: SavedPocket? get() = money?.current

    val view: PocketView
        get() {
            val pocket = pocket
            return when {
                blocked != null -> PocketView.BLOCKED
                money == null -> PocketView.LOADING
                // El bolsillo ya está guardado, pero todavía se está mandando.
                work == PocketWork.OPENING -> PocketView.FORM
                pocket == null || opensAnother -> if (supported) PocketView.FORM else PocketView.UNSUPPORTED
                else -> when (pocket.stage) {
                    PocketStage.OPENING -> PocketView.DOUBTFUL
                    PocketStage.OPEN -> PocketView.NO_RECEIPTS
                    PocketStage.REJECTED -> PocketView.REJECTED
                    PocketStage.READY -> if (now.canPay(pocket, left)) PocketView.READY else PocketView.SPENT
                    PocketStage.REFUNDED -> PocketView.SPENT
                }
            }
        }

    /** Un bolsillo a la vez: otro, solo cuando con este ya no se puede pagar porque se gastó o se acabó su plazo. */
    val canOpenAnother: Boolean get() = supported && view == PocketView.SPENT

    /** ¿Se ofrece mandar otra vez el que quedó en duda? Conserva sus plazos: con muy poco para pagar, el dinero se pararía para nada. */
    val canResume: Boolean get() = pocket?.let { it.times.payUntil - now.millis >= WORTH_OPENING_MILLIS } ?: false

    /** ¿Se acabó el plazo para pagar con [pocket]? Con llaves sin usar o sin ellas. */
    val late: Boolean get() = pocket?.let { it.stage == PocketStage.READY && !now.canPay(it, left = 1) } ?: false

    /** Lo que volverá de [pocket]. */
    fun leftover(pocket: SavedPocket): Long = money?.leftover(pocket) ?: 0

    fun stateOf(payment: SentEnvelope): SentState = payment.state(pocketOf(payment), now)

    /** ¿Tiene sentido firmar ahora [payment], que quedó a medias? Pasado el plazo, ningún comercio lo aceptaría. */
    fun canSign(payment: SentEnvelope): Boolean = pocketOf(payment)?.let { now.canPay(it, left = 1) } ?: false

    private fun pocketOf(payment: SentEnvelope): SavedPocket? =
        money?.pockets?.find { it.contract == payment.contract && it.terms.pocketId == payment.pocketId }

    private companion object {
        const val WORTH_OPENING_MILLIS = 60 * 60 * 1_000L
    }
}

/**
 * La pantalla de «Pagar sin señal · Mis sobres»: separar dinero, ver cómo está el bolsillo y qué pasó con cada pago, y recuperar
 * lo que sobre. Lo que enseña sale siempre de lo guardado, que cambia solo cuando lo dice la red o el teléfono.
 */
@HiltViewModel
class PocketViewModel @Inject constructor(
    private val inbox: EnvelopeInbox,
    private val wallet: SignerWallet,
    private val payer: PayerWallet,
    private val opener: PocketOpener,
    private val keeper: PocketKeeper,
    private val signer: EnvelopeSigner,
    private val keys: EnvelopeKeys,
    private val clock: LedgerClock,
    private val phone: PhoneClock,
) : ViewModel() {
    private val _state = MutableStateFlow(PocketUiState())
    internal val state: StateFlow<PocketUiState> = _state.asStateFlow()

    private val looking = Mutex()
    private var quoting: Job? = null

    /** ¿Ya se preguntó por el formulario que se ve? */
    private var asked = false

    init {
        viewModelScope.launch {
            if (wallet.address() == null) {
                _state.update { it.copy(blocked = UiText.Resource(R.string.pay_error_no_wallet)) }
            } else {
                inbox.mine().collect { look() }
            }
        }
    }

    /**
     * Lo guardado, con lo que cambia solo: la hora, el ledger y las llaves que quedan. Se lee aquí, y por turnos: si cada aviso
     * trajera su copia, una vieja podría quedar encima de la nueva, y con ella el formulario volvería a ofrecer separar dinero.
     */
    private suspend fun look() = looking.withLock {
        when (val mine = inbox.now()) {
            is RaizResult.Error -> _state.update { it.copy(blocked = mine.code.toUiText()) }
            is RaizResult.Success -> {
                val left = mine.data.current?.let { signer.left(it).getOrNull() } ?: 0
                val supported = keys.supported()
                _state.update {
                    it.copy(
                        money = mine.data,
                        blocked = null,
                        supported = supported,
                        left = left,
                        now = Moment.of(clock, phone),
                        requireUnlock = payer.requiresUnlock(),
                    )
                }
                if (_state.value.view == PocketView.FORM && !asked) askAll()
            }
        }
    }

    /**
     * Mientras se ve la pantalla: pregunta a la red al llegar y, si hay pagos en camino, cada poco. Así «Cobrado» aparece sin
     * salir y volver a entrar.
     */
    suspend fun watch() {
        while (true) {
            keeper.refresh()
            look()
            if (_state.value.money?.sent.orEmpty().none { it.pending }) return
            delay(WATCH_MILLIS)
        }
    }

    // ── Separar dinero ──────────────────────────────────────────────────────────────────────

    fun updateCap(text: String) {
        if (_state.value.work != null) return
        _state.update { it.copy(form = it.form.copy(capInput = sanitizeAmountInput(text, it.form.capInput)), problem = null) }
        quote(waitMillis = TYPING_PAUSE_MILLIS)
    }

    fun updateCount(count: Int) {
        if (_state.value.work != null || count !in 1..MAX_COUNT) return
        _state.update { it.copy(form = it.form.copy(count = count), problem = null) }
        quote(waitMillis = TYPING_PAUSE_MILLIS)
    }

    /** Vuelve a preguntar lo que no se pudo saber. */
    fun retry() {
        if (_state.value.work == null) askAll()
    }

    fun openAnother() {
        if (!_state.value.canOpenAnother || _state.value.work != null) return
        _state.update { it.copy(opensAnother = true, form = OpenForm(), problem = null, done = null) }
        askAll()
    }

    /** Deja el formulario y vuelve al bolsillo que había. */
    fun backToPocket() = _state.update { it.copy(opensAnother = false, problem = null) }

    private fun askAll() {
        asked = true
        quote()
        _state.update { it.copy(form = it.form.copy(checking = true, obstacle = null)) }
        viewModelScope.launch {
            val owner = wallet.address() ?: return@launch
            val checked = opener.check(owner, _state.value.form.cap.takeIf { it > 1 } ?: OpenForm().cap)
            // Si el saldo no llega ya lo dice la cifra, que es la de este formulario. Al separarlo se comprueba todo otra vez.
            val obstacle = (checked as? RaizResult.Error)?.code?.takeIf { it != RaizErrorCode.INSUFFICIENT_BALANCE }
            _state.update { it.copy(form = it.form.copy(checking = false, obstacle = obstacle)) }
        }
    }

    /** Pregunta lo que se separaría. Una pregunta anterior se deja: su respuesta ya no es la de la pantalla. */
    private fun quote(waitMillis: Long = 0) {
        quoting?.cancel()
        val (cap, count) = _state.value.form.run { cap to count }
        _state.update { it.copy(form = it.form.copy(cost = if (cap > 0) Cost.Asking else Cost.NoCap)) }
        if (cap <= 0) return
        quoting = viewModelScope.launch {
            delay(waitMillis)
            val owner = wallet.address() ?: return@launch
            val cost = when (val quote = opener.quote(owner, cap, count)) {
                is RaizResult.Success -> Cost.Known(quote.data)
                is RaizResult.Error -> Cost.Failed(quote.code)
            }
            _state.update { it.copy(form = it.form.copy(cost = cost)) }
        }
    }

    /** Separa el dinero que enseña la pantalla, y pide los recibos. La [activity] la necesita la passkey. */
    fun open(activity: Activity? = null) {
        val (form, view) = _state.value.run { form to view }
        val locked = form.ready ?: return
        if (view != PocketView.FORM) return
        work(PocketWork.OPENING) { signer ->
            when (val opened = opener.open(signer, activity, form.cap, form.count, locked)) {
                is RaizResult.Error -> {
                    fail(opened.code)
                    // Puede que la cifra ya no sea esa.
                    quote()
                }
                is RaizResult.Success -> {
                    look()
                    asked = false
                    _state.update { it.copy(opensAnother = false, form = OpenForm()) }
                    if (opened.data.stage == PocketStage.OPEN) firstReceipts(opened.data)
                }
            }
        }
    }

    /** Otra vez con el bolsillo del que no se supo. Si ya estaba abierto, no se manda nada. */
    fun resume(activity: Activity? = null) {
        val saved = _state.value.pocket?.takeIf { it.stage == PocketStage.OPENING } ?: return
        // La pantalla puede llevar un rato abierta.
        _state.update { it.copy(now = Moment.of(clock, phone)) }
        if (!_state.value.canResume) return
        work(PocketWork.RESUMING) { signer ->
            when (val opened = opener.resume(signer, activity, saved)) {
                is RaizResult.Error -> fail(opened.code)
                is RaizResult.Success -> {
                    look()
                    if (opened.data.stage == PocketStage.OPEN) firstReceipts(opened.data) else fail(RaizErrorCode.NETWORK_ERROR)
                }
            }
        }
    }

    fun askReceipts() {
        val saved = _state.value.pocket?.takeIf { it.stage == PocketStage.OPEN } ?: return
        work(PocketWork.RECEIPTS) { report(keeper.receipts(saved)) }
    }

    private suspend fun firstReceipts(saved: SavedPocket) {
        _state.update { it.copy(work = PocketWork.RECEIPTS) }
        report(keeper.firstReceipts(saved))
    }

    // ── Después ─────────────────────────────────────────────────────────────────────────────

    /** Recupera lo que sobra en [saved]. No se pide la huella: el dinero solo puede volver a su dueño. */
    fun refund(saved: SavedPocket, activity: Activity? = null) {
        if (!_state.value.now.canRefund(saved)) return
        work(PocketWork.REFUNDING) { signer ->
            when (val refunded = keeper.refund(signer, activity, saved)) {
                is RaizResult.Error -> fail(refunded.code)
                is RaizResult.Success -> {
                    val text = refunded.data?.let { UiText.Resource(R.string.pocket_refund_done, listOf(UiText.ExactUsdc(it))) }
                    _state.update { it.copy(done = text ?: RaizErrorCode.POCKET_REFUNDED.toUiText()) }
                }
            }
        }
    }

    /** Firma un pago que se quedó sin terminar. */
    fun sign(payment: SentEnvelope) {
        if (!_state.value.canSign(payment)) return
        work(PocketWork.SIGNING) {
            when (val signed = signer.sign(payment)) {
                is RaizResult.Error -> fail(signed.code)
                // Si se perdió la firma, lo dice la lista.
                is RaizResult.Success -> if (signed.data.signature != null) _state.update { it.copy(signed = signed.data) }
            }
        }
    }

    fun discard(payment: SentEnvelope) = work(PocketWork.SIGNING) { report(signer.discard(payment)) }

    /** Ya se está enseñando el QR de [PocketUiState.signed]. */
    fun shown() = _state.update { it.copy(signed = null) }

    /** Una cosa a la vez, y lo que empieza termina aunque se cierre la pantalla: puede haber dinero en camino. */
    private fun work(what: PocketWork, block: suspend (WalletSigner) -> Unit) {
        if (_state.value.work != null) return
        _state.update { it.copy(work = what, problem = null, done = null) }
        viewModelScope.launch {
            withContext(NonCancellable) {
                val signer = wallet.signer()
                if (signer == null) fail(RaizErrorCode.UNAUTHORIZED) else block(signer)
                look()
                _state.update { it.copy(work = null) }
            }
        }
    }

    private fun fail(code: RaizErrorCode) = _state.update {
        val special = when (code) {
            RaizErrorCode.NETWORK_ERROR -> it.work?.noSignal
            RaizErrorCode.OUTCOME_UNKNOWN -> it.work?.noAnswer
            else -> null
        }
        it.copy(problem = special?.let { text -> UiText.Resource(text) } ?: code.toUiText())
    }

    private fun report(result: RaizResult<*>) {
        if (result is RaizResult.Error) fail(result.code)
    }

    private companion object {
        /** Lo que se espera tras el último cambio antes de preguntar al contrato. */
        const val TYPING_PAUSE_MILLIS = 400L

        const val WATCH_MILLIS = 20_000L
    }
}
