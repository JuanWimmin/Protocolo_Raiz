package com.raiz.app.ui.pocket

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.network.ConnectivityMonitor
import com.raiz.app.data.pocket.EnvelopeInbox
import com.raiz.app.data.pocket.EnvelopeSigner
import com.raiz.app.data.pocket.LedgerClock
import com.raiz.app.data.pocket.PhoneClock
import com.raiz.app.data.pocket.PocketStage
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Lo que dice Inicio del pago sin señal. */
internal sealed interface HomeLine {
    /** No hay bolsillo. */
    data object None : HomeLine

    /** Quedan [count] pagos de hasta [cap]. Con [mayBeLate], el teléfono no sabe si siguen en plazo. */
    data class Ready(val count: Int, val cap: Long, val mayBeLate: Boolean = false) : HomeLine

    /** Se puede recuperar [amount]. */
    data class Refund(val amount: Long) : HomeLine
    data object Doubtful : HomeLine
    data object NoReceipts : HomeLine
    data object Rejected : HomeLine

    /** Quedan pagos, y se acabó el plazo para hacerlos. */
    data object Late : HomeLine
    data object Spent : HomeLine
}

/** El dinero que aún se está moviendo. */
internal data class Unfinished(
    /** Los bolsillos de los que volverá dinero, y cuánto. */
    val pockets: Int = 0,
    val inPockets: Long = 0,
    /** Lo que se mandó separar sin saber si entró. */
    val doubtful: Long = 0,
    /** Los pagos hechos sin señal que no consta que se cobraran. */
    val sent: Int = 0,
    val promised: Long = 0,
    /** Los que aceptó esta wallet y le faltan por cobrar. */
    val received: Int = 0,
    val toCollect: Long = 0,
)

internal data class OfflineHome(
    val line: HomeLine = HomeLine.None,
    val online: Boolean = true,
    /** Lo que hay que contar antes de cerrar la sesión. `null` si no hay nada. */
    val unfinished: Unfinished? = null,
) {
    /** ¿Hay con qué pagar sin señal? */
    val canPay: Boolean get() = line is HomeLine.Ready

    /** Sin señal, el QR de un comercio se paga con un sobre. */
    val paysOffline: Boolean get() = canPay && !online
}

/** El pago sin señal visto desde las demás pantallas: Inicio, Pagar cuando no hay red y Perfil al cerrar la sesión. */
@HiltViewModel
class OfflineHomeViewModel @Inject constructor(
    private val inbox: EnvelopeInbox,
    private val signer: EnvelopeSigner,
    private val clock: LedgerClock,
    private val phone: PhoneClock,
    private val connectivity: ConnectivityMonitor,
) : ViewModel() {
    private val _state = MutableStateFlow(OfflineHome())
    internal val state: StateFlow<OfflineHome> = _state.asStateFlow()

    private val looking = Mutex()

    init {
        viewModelScope.launch { connectivity.online.collect { online -> _state.update { it.copy(online = online) } } }
        viewModelScope.launch { inbox.mine().collect { look() } }
    }

    /** Lo que hay ahora. Los plazos pasan solos: se mira también al volver a la pantalla. */
    suspend fun look() = looking.withLock {
        // Si lo guardado no se puede leer, lo cuenta la pantalla del bolsillo.
        val money = (inbox.now() as? RaizResult.Success)?.data ?: return@withLock
        val now = Moment.of(clock, phone)
        val pocket = money.current
        val left = pocket?.let { signer.left(it).getOrNull() } ?: 0
        val (doubtful, opened) = money.pockets.partition { it.stage == PocketStage.OPENING }
        val leftovers = opened.associateWith { money.leftover(it) }.filterValues { it > 0 }
        val back = leftovers.filterKeys { now.canRefund(it) }.values.sum()
        val line = when {
            pocket != null && now.canPay(pocket, left) -> HomeLine.Ready(left, pocket.terms.cap, now.mayBeLate(pocket))
            back > 0 -> HomeLine.Refund(back)
            else -> when (pocket?.stage) {
                null, PocketStage.REFUNDED -> HomeLine.None
                PocketStage.OPENING -> HomeLine.Doubtful
                PocketStage.OPEN -> HomeLine.NoReceipts
                PocketStage.REJECTED -> HomeLine.Rejected
                PocketStage.READY -> if (left > 0) HomeLine.Late else HomeLine.Spent
            }
        }
        val promised = money.sent.filter { it.promised }.map { it.envelope.amount }
        // Uno que el contrato ya pagó no falta por cobrar, aunque aún se busque su transacción.
        val toCollect = money.received.filter { it.settlement == null }.map { it.container.envelope.amount }
        val unfinished = Unfinished(
            pockets = leftovers.size,
            inPockets = leftovers.values.sum(),
            doubtful = doubtful.sumOf { it.locked },
            sent = promised.size,
            promised = promised.sum(),
            received = toCollect.size,
            toCollect = toCollect.sum(),
        )
        _state.update { it.copy(line = line, unfinished = unfinished.takeIf { all -> all != Unfinished() }) }
    }
}
