package com.raiz.app.ui.cobros

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.raiz.app.R
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.network.ConnectivityMonitor
import com.raiz.app.data.pocket.EnvelopeInbox
import com.raiz.app.data.pocket.EnvelopeSettler
import com.raiz.app.data.pocket.PhoneClock
import com.raiz.app.data.pocket.ReceivedEnvelope
import com.raiz.app.data.pocket.Settlement
import com.raiz.app.ui.i18n.UiText
import com.raiz.app.ui.i18n.toUiText
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal enum class PromiseView {
    LOADING,

    /** Lo guardado no se puede leer, o el pago no es de esta wallet. */
    MISSING,

    /** Sin cobrar todavía. Se enseña su QR: lo puede cobrar cualquier teléfono con señal. */
    WAITING,

    /** Con su transacción a la vista. */
    COLLECTED,

    /** Pagado, y falta la transacción. O ya no se puede cobrar. */
    CLOSED,
}

internal data class PromiseUiState(
    val loading: Boolean = true,
    val blocked: UiText? = null,
    val promise: ReceivedEnvelope? = null,
    val nowMillis: Long = 0,
    /** Se está intentando cobrar, porque la persona lo pidió. */
    val working: Boolean = false,
    val problem: UiText? = null,
) {
    val view: PromiseView
        get() = when {
            blocked != null -> PromiseView.MISSING
            loading -> PromiseView.LOADING
            promise == null -> PromiseView.MISSING
            promise.settlement == null -> PromiseView.WAITING
            promise.settlement is Settlement.Collected -> PromiseView.COLLECTED
            else -> PromiseView.CLOSED
        }
}

/** Un pago que aceptó este teléfono: cómo va hasta que se cobra. Mientras se ve, se sigue intentando. */
@HiltViewModel
class PromiseViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val inbox: EnvelopeInbox,
    private val settler: EnvelopeSettler,
    private val connectivity: ConnectivityMonitor,
    private val phone: PhoneClock,
) : ViewModel() {
    private val pocketId = savedStateHandle.get<String>(ARG_POCKET).orEmpty()
    private val index = savedStateHandle.get<Int>(ARG_INDEX) ?: -1

    private val _state = MutableStateFlow(PromiseUiState())
    internal val state: StateFlow<PromiseUiState> = _state.asStateFlow()

    private val looking = Mutex()

    init {
        viewModelScope.launch { inbox.mine().collect { look() } }
    }

    private suspend fun look() = looking.withLock {
        when (val mine = inbox.now()) {
            is RaizResult.Error -> _state.update { it.copy(blocked = mine.code.toUiText()) }
            is RaizResult.Success -> {
                val promise = mine.data.received.find { it.container.pocketId == pocketId && it.container.envelope.keyIndex == index }
                _state.update {
                    // Lo que se dijo de cómo estaba ya no vale si ha cambiado.
                    val problem = it.problem.takeIf { _ -> it.promise == promise }
                    it.copy(loading = false, blocked = null, promise = promise, nowMillis = phone.nowMillis(), problem = problem)
                }
            }
        }
    }

    /** Intenta cobrarlo en seguida, y otra vez cada poco. Si alguien dijo que no, con más calma. Los demás, después de este. */
    suspend fun watch() {
        look()
        while (true) {
            settler.settleAll(first = _state.value.promise)
            look()
            val promise = _state.value.promise
            if (promise?.pending != true) return
            delay(if (promise.problem == null) WATCH_MILLIS else SLOW_MILLIS)
        }
    }

    /** Intenta cobrarlo ahora, porque la persona lo pide. Si no se consigue, se le dice siempre. */
    fun collect() {
        val shown = _state.value.promise ?: return
        if (_state.value.working) return
        _state.update { it.copy(working = true, problem = null) }
        viewModelScope.launch {
            val online = connectivity.online.first()
            val answered = online && settler.settle(shown)
            look()
            _state.update { now ->
                val still = now.promise?.takeIf { it.settlement == null && it.state(now.nowMillis) != PromiseState.SENDING }
                val problem = when {
                    still == null -> null
                    !online -> R.string.collect_now_no_signal
                    !answered -> R.string.collect_now_no_answer
                    else -> R.string.collect_now_same
                }
                now.copy(working = false, problem = problem?.let { UiText.Resource(it) })
            }
        }
    }

    companion object {
        const val ARG_POCKET = "pocket_id"
        const val ARG_INDEX = "key_index"
        private const val WATCH_MILLIS = 10_000L
        private const val SLOW_MILLIS = 60_000L
    }
}
