package com.raiz.app.ui.pocket

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.pocket.EnvelopeInbox
import com.raiz.app.data.pocket.LedgerClock
import com.raiz.app.data.pocket.PhoneClock
import com.raiz.app.data.pocket.PocketKeeper
import com.raiz.app.data.pocket.SavedPocket
import com.raiz.app.data.pocket.SentEnvelope
import com.raiz.app.data.pocket.Settlement
import com.raiz.app.data.pocket.estimatedContribution
import com.raiz.app.ui.i18n.UiText
import com.raiz.app.ui.i18n.toUiText
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal enum class EnvelopeView {
    LOADING,

    /** Lo guardado no se puede leer, o el pago no es de esta wallet. */
    MISSING,

    /** Firmado y sin cobrar: se enseña mientras alguien lo pueda cobrar. */
    QR,

    /** Con su transacción a la vista. */
    COLLECTED,

    /** Acabó de otra manera, no se llegó a firmar, o se acabó el plazo y no se sabe si se cobró. */
    CLOSED,
}

internal data class EnvelopeUiState(
    val loading: Boolean = true,
    val blocked: UiText? = null,
    val payment: SentEnvelope? = null,
    val pocket: SavedPocket? = null,
    /** Lo que lleva el QR. */
    val content: String? = null,
    /** Lo que volverá del bolsillo con el que se pagó. */
    val leftover: Long = 0,
    val now: Moment = Moment(),
) {
    val view: EnvelopeView
        get() = when {
            blocked != null -> EnvelopeView.MISSING
            loading -> EnvelopeView.LOADING
            payment == null -> EnvelopeView.MISSING
            how == SentState.COLLECTED -> EnvelopeView.COLLECTED
            how == SentState.WAITING && content != null -> EnvelopeView.QR
            else -> EnvelopeView.CLOSED
        }

    val how: SentState? get() = payment?.state(pocket, now)

    /** ¿Se acabó el plazo para pagar? Un comercio sin señal ya no aceptaría el QR, y uno con señal todavía sí. */
    val late: Boolean get() = pocket != null && !now.canPay(pocket, left = 1)

    /** El aporte que calculó este teléfono, si no es el que cobró el contrato. */
    val otherContribution: Long?
        get() = (payment?.settlement as? Settlement.Collected)?.let { collected ->
            payment.envelope.estimatedContribution.takeIf { it != collected.contribution }
        }
}

/** Un pago ya firmado: su QR mientras nadie lo haya cobrado, y después las cifras del contrato. */
@HiltViewModel
class EnvelopeViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val inbox: EnvelopeInbox,
    private val keeper: PocketKeeper,
    private val clock: LedgerClock,
    private val phone: PhoneClock,
) : ViewModel() {
    private val pocketId = savedStateHandle.get<String>(ARG_POCKET).orEmpty()
    private val index = savedStateHandle.get<Int>(ARG_INDEX) ?: -1

    private val _state = MutableStateFlow(EnvelopeUiState())
    internal val state: StateFlow<EnvelopeUiState> = _state.asStateFlow()

    private val looking = Mutex()

    init {
        viewModelScope.launch { inbox.mine().collect { look() } }
    }

    private suspend fun look() = looking.withLock {
        when (val mine = inbox.now()) {
            is RaizResult.Error -> _state.update { it.copy(blocked = mine.code.toUiText()) }
            is RaizResult.Success -> {
                val payment = mine.data.sent.find { it.pocketId == pocketId && it.envelope.keyIndex == index }
                val pocket = payment?.let { mine.data.pockets.find { saved -> payment in mine.data.sentWith(saved) } }
                _state.update {
                    it.copy(
                        loading = false,
                        blocked = null,
                        payment = payment,
                        pocket = pocket,
                        content = payment?.let { pocket?.container(payment)?.encode() },
                        leftover = pocket?.let { saved -> mine.data.leftover(saved) } ?: 0,
                        now = Moment.of(clock, phone),
                    )
                }
            }
        }
    }

    /** Mientras se ve: si el pago sigue en camino y hay señal, pregunta cada poco si ya se cobró. */
    suspend fun watch() {
        while (true) {
            keeper.refresh()
            look()
            if (_state.value.payment?.pending != true) return
            delay(WATCH_MILLIS)
        }
    }

    companion object {
        const val ARG_POCKET = "pocket_id"
        const val ARG_INDEX = "key_index"
        private const val WATCH_MILLIS = 20_000L
    }
}
