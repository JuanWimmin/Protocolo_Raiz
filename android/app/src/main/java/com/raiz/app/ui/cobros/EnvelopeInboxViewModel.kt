package com.raiz.app.ui.cobros

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.pocket.EnvelopeInbox
import com.raiz.app.data.pocket.EnvelopeSettler
import com.raiz.app.data.pocket.LedgerClock
import com.raiz.app.data.pocket.MerchantCheck
import com.raiz.app.data.pocket.MerchantStanding
import com.raiz.app.data.pocket.OfflineMoney
import com.raiz.app.data.pocket.PhoneClock
import com.raiz.app.data.pocket.ReceivedEnvelope
import com.raiz.app.data.pocket.Settlement
import com.raiz.app.data.wallet.SignerWallet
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

/** Lo que Cobros enseña de los pagos sin señal, encima de las ventas. */
internal data class InboxBlock(val kind: Kind, val envelopes: List<ReceivedEnvelope>) {
    enum class Kind {
        /** Promesas. No son ventas todavía. */
        WAITING,

        /** Pagados, y la lista de ventas aún no los enseña. */
        PAID,
        FAILED,
    }

    val total: Long get() = envelopes.sumOf { it.container.envelope.amount }
}

internal data class InboxState(
    val loading: Boolean = true,
    /** Lo guardado no se puede leer. */
    val blocked: UiText? = null,
    val money: OfflineMoney = OfflineMoney(),
    /** Si la cuenta de este teléfono puede cobrar. */
    val standing: MerchantStanding = MerchantStanding.UNKNOWN,
    /** Hasta cuándo puede este teléfono comprobar un pago él solo, o `null` si ahora no puede. */
    val checksUntil: Long? = null,
    val nowMillis: Long = 0,
) {
    /**
     * Lo que hay que enseñar encima de las ventas. [sales] son las transacciones de esa lista, o `null` si no se pudo leer: lo que
     * ya sale en ella no se cuenta otra vez.
     */
    fun blocks(sales: Set<String>?): List<InboxBlock> {
        val shown = sales.orEmpty()
        val paid = lately(SALES_MILLIS).filter {
            when (val how = it.settlement) {
                is Settlement.Collected -> how.txHash !in shown
                // Sin su transacción no se puede buscar en la lista. Al saberse que se pagó se vuelve a leer: ya está en ella.
                is Settlement.Paid -> sales == null
                else -> false
            }
        }
        return listOf(
            InboxBlock(InboxBlock.Kind.WAITING, money.promises(shown)),
            InboxBlock(InboxBlock.Kind.PAID, paid),
            InboxBlock(InboxBlock.Kind.FAILED, failed),
        ).filter { it.envelopes.isNotEmpty() }
    }

    /** Lo que sigue en el aire. */
    val waiting: List<ReceivedEnvelope> get() = money.promises()

    /** Lo que ya acabó, bien o mal. */
    val finished: List<ReceivedEnvelope> get() = lately(EnvelopeSettler.GIVE_UP_MILLIS).filter { it.settlement != null }

    private val failed: List<ReceivedEnvelope> get() = finished.filter { it.settlement is Settlement.Void }

    /** Se cuenta desde que se aceptó: cuándo acabó no se guarda. */
    private fun lately(millis: Long): List<ReceivedEnvelope> = money.received.filter { nowMillis - it.acceptedAtMillis < millis }

    private companion object {
        /** Lo que abarca la lista de ventas: la red guarda unos siete días. */
        const val SALES_MILLIS = 7 * 24 * 60 * 60 * 1_000L
    }
}

/** Los pagos sin señal que aceptó este teléfono, para Cobros y para la lista. */
@HiltViewModel
class EnvelopeInboxViewModel @Inject constructor(
    private val inbox: EnvelopeInbox,
    private val settler: EnvelopeSettler,
    private val merchants: MerchantCheck,
    private val wallet: SignerWallet,
    private val clock: LedgerClock,
    private val phone: PhoneClock,
) : ViewModel() {
    private val _state = MutableStateFlow(InboxState())
    internal val state: StateFlow<InboxState> = _state.asStateFlow()

    private val looking = Mutex()

    init {
        viewModelScope.launch {
            wallet.address()?.let { standing(merchants.saved(it)) }
            inbox.mine().collect { look() }
        }
    }

    private fun standing(standing: MerchantStanding) = _state.update { it.copy(standing = standing) }

    private suspend fun look() = looking.withLock {
        when (val mine = inbox.now()) {
            is RaizResult.Error -> _state.update { it.copy(blocked = mine.code.toUiText()) }
            is RaizResult.Success -> {
                // Al escanear un pago, o al volver la señal, se pudo saber que la cuenta ya no puede cobrar.
                val confirmed = wallet.address()?.let { merchants.saved(it) } == MerchantStanding.CONFIRMED
                _state.update {
                    val standing = if (it.standing == MerchantStanding.CONFIRMED && !confirmed) MerchantStanding.UNKNOWN else it.standing
                    it.copy(
                        loading = false,
                        blocked = null,
                        money = mine.data,
                        standing = standing,
                        checksUntil = clock.estimatesUntil().takeIf { standing == MerchantStanding.CONFIRMED },
                        nowMillis = phone.nowMillis(),
                    )
                }
            }
        }
    }

    /**
     * Mientras se ve: intenta cobrar lo pendiente cada poco. Y si no se sabía que la cuenta puede cobrar, lo pregunta, por si se
     * acaba de registrar.
     */
    suspend fun watch() {
        // Un «no» de la red vale mientras se sigue mirando. Al volver a la pantalla puede haber cambiado.
        if (_state.value.standing != MerchantStanding.CONFIRMED) standing(MerchantStanding.UNKNOWN)
        while (true) {
            val address = wallet.address()
            if (address != null && _state.value.standing == MerchantStanding.UNKNOWN) standing(merchants.ask(address))
            settler.settleAll()
            look()
            // Si alguien dijo que no a alguno, con más calma.
            delay(if (_state.value.waiting.all { it.problem == null }) WATCH_MILLIS else SLOW_MILLIS)
        }
    }

    private companion object {
        const val WATCH_MILLIS = 20_000L
        const val SLOW_MILLIS = 60_000L
    }
}
