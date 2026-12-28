package com.raiz.app.ui.cobros

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.model.abbreviated
import com.raiz.app.data.network.ConnectivityMonitor
import com.raiz.app.data.pocket.EnvelopeContainer
import com.raiz.app.data.pocket.EnvelopeReceiver
import com.raiz.app.data.pocket.EnvelopeSettler
import com.raiz.app.data.pocket.IncomingEnvelope
import com.raiz.app.data.pocket.PhoneClock
import com.raiz.app.data.pocket.Reading
import com.raiz.app.data.pocket.ReceivedEnvelope
import com.raiz.app.data.pocket.Settlement
import com.raiz.app.data.receipts.PoolNames
import com.raiz.app.data.wallet.SignerWallet
import com.raiz.app.ui.i18n.UiText
import com.raiz.app.ui.i18n.toUiText
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class ReceiveView {
    /** Se está comprobando. */
    READING,

    /** No se pudo comprobar: lo guardado no se lee, o a la app le falta algo. */
    BLOCKED,

    /** Es para este comercio, y se puede cobrar. */
    MINE,

    /** Es para otro, y hay señal para cobrarlo por él. */
    ANOTHER,

    /** Se cobró para otro, o se intentó. */
    HELPED,

    /** Este teléfono ya lo aceptó. */
    KNOWN,

    /** Ya se cobró. */
    PAID,
    REFUSED,
}

internal data class ReceiveState(
    val reading: Reading? = null,
    val blocked: UiText? = null,
    /** La cuenta de este teléfono. */
    val address: String = "",
    /** Lo que se había puesto en Cobros antes de escanear, o 0. */
    val expected: Long = 0,
    /** Cómo se llama el comercio al que se ayuda, si la red lo dice. */
    val merchantName: String? = null,
    val nowMillis: Long = 0,
    val working: Boolean = false,
    val problem: UiText? = null,
    /** Aceptado y guardado: hay que enseñar cómo va. */
    val accepted: ReceivedEnvelope? = null,
    /** Se mandó cobrar para otro comercio, y cómo acabó. Sin [outcome], la red aún no lo muestra. */
    val helped: Boolean = false,
    val outcome: Settlement? = null,
) {
    val view: ReceiveView
        get() = when {
            blocked != null -> ReceiveView.BLOCKED
            helped -> ReceiveView.HELPED
            else -> when (reading) {
                null -> ReceiveView.READING
                is Reading.Mine -> ReceiveView.MINE
                is Reading.Another -> ReceiveView.ANOTHER
                is Reading.Known -> ReceiveView.KNOWN
                is Reading.Paid -> ReceiveView.PAID
                is Reading.Refused -> ReceiveView.REFUSED
            }
        }

    /** Lo que se puso en Cobros, si este pago es de otro monto. */
    val otherAmount: Long?
        get() = (reading as? Reading.Mine)?.envelope?.container?.envelope?.let { expected.takeIf { typed -> typed > 0 && typed != it.amount } }

    /** El otro comercio: su nombre, o su dirección abreviada. */
    val merchantText: String
        get() = merchantName ?: (reading as? Reading.Another)?.envelope?.container?.envelope?.merchant?.abbreviated().orEmpty()
}

/**
 * Lo que sale al escanear el QR de un pago sin señal. Nada se guarda hasta que la persona dice que el monto es el de la venta
 * ([accept]). El pago de otro comercio no se guarda nunca: si hay señal, se cobra por él ([help]).
 */
@HiltViewModel
class ReceiveEnvelopeViewModel @Inject constructor(
    private val saved: SavedStateHandle,
    private val receiver: EnvelopeReceiver,
    private val settler: EnvelopeSettler,
    private val wallet: SignerWallet,
    private val names: PoolNames,
    private val connectivity: ConnectivityMonitor,
    private val phone: PhoneClock,
) : ViewModel() {
    private val _state = MutableStateFlow(ReceiveState())
    internal val state: StateFlow<ReceiveState> = _state.asStateFlow()

    private var reading: Job? = null

    init {
        check()
    }

    /** Lo que leyó la cámara, escaneado otra vez desde aquí. */
    fun scanned(text: String) {
        if (_state.value.working) return
        saved[ARG_ENVELOPE] = text
        check()
    }

    /** Comprueba el QR. Otra vez, si ha podido volver la señal. */
    fun check() {
        if (_state.value.working) return
        reading?.cancel()
        _state.value = ReceiveState(expected = saved.get<Long>(ARG_AMOUNT) ?: 0)
        reading = viewModelScope.launch {
            val address = wallet.address().orEmpty()
            val read = receiver.read(saved.get<String>(ARG_ENVELOPE).orEmpty(), address, hasSignal = connectivity.online.first())
            _state.update { it.copy(address = address, nowMillis = phone.nowMillis()) }
            when (read) {
                is RaizResult.Error -> _state.update { it.copy(blocked = read.code.toUiText()) }
                is RaizResult.Success -> {
                    _state.update { it.copy(reading = read.data) }
                    val another = (read.data as? Reading.Another)?.envelope?.container?.envelope ?: return@launch
                    val name = names.merchant(another.merchant)
                    _state.update { it.copy(merchantName = name) }
                }
            }
        }
    }

    /** La persona dice que [shown], lo que enseñaba la pantalla, es la venta. Lo que empieza termina aunque se cierre la pantalla. */
    internal fun accept(shown: IncomingEnvelope) {
        if (_state.value.run { working || accepted != null || reading != Reading.Mine(shown) }) return
        _state.update { it.copy(working = true, problem = null) }
        viewModelScope.launch {
            withContext(NonCancellable) {
                when (val accepted = settler.accept(shown.container, shown.level, shown.collectByMillis)) {
                    is RaizResult.Error -> _state.update { it.copy(working = false, problem = accepted.code.toUiText()) }
                    is RaizResult.Success -> _state.update { it.copy(working = false, accepted = accepted.data) }
                }
            }
        }
    }

    /** Cobra [shown] para el comercio al que se le pagó. Se puede repetir: no se cobra dos veces. */
    internal fun help(shown: IncomingEnvelope) {
        if (_state.value.run { working || reading != Reading.Another(shown) }) return
        _state.update { it.copy(working = true, problem = null) }
        viewModelScope.launch {
            when (val done = collect(shown.container)) {
                is RaizResult.Error -> _state.update { it.copy(working = false, problem = done.code.helpText()) }
                is RaizResult.Success -> _state.update { it.copy(working = false, helped = true, outcome = done.data) }
            }
        }
    }

    /** Un cobro recién enviado puede tardar unos segundos en verse. */
    private suspend fun collect(container: EnvelopeContainer): RaizResult<Settlement?> {
        repeat(LOOKS - 1) {
            val done = settler.settleForAnother(container)
            if (done is RaizResult.Error || done.getOrNull() != null) return done
            delay(LOOK_MILLIS)
        }
        return settler.settleForAnother(container)
    }

    companion object {
        const val ARG_ENVELOPE = "signed_envelope"
        const val ARG_AMOUNT = "amount_stroops"
        private const val LOOKS = 3
        private const val LOOK_MILLIS = 4_000L
    }
}
