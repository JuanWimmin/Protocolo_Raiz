package com.raiz.app.ui.cobros

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.raiz.app.data.model.RaizConstants
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.pocket.EnvelopeInbox
import com.raiz.app.data.receipts.Cobro
import com.raiz.app.data.receipts.MerchantSalesLoader
import com.raiz.app.data.stellar.WalletManager
import com.raiz.app.ui.i18n.UiText
import com.raiz.app.ui.i18n.toUiText
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.math.RoundingMode
import javax.inject.Inject

/**
 * Estado de CobrosScreen.
 *
 * [accountId] es la Stellar address del comerciante — se usa para generar el QR.
 * [ultimosCobros] son sus cobros v2 (eventos `payment_v2`), del más reciente al más antiguo.
 * [totalReceivedStroops] suma de los precios de esos cobros: el aporte va al territorio y no suma.
 * [incomplete] el barrido no llegó al principio de la ventana del RPC: la lista puede estar incompleta.
 * [montoCobro] texto USDC que teclea el comerciante (vacío = cobro abierto).
 * [montoStroops] conversión de [montoCobro] a stroops; 0 = monto abierto.
 * [qrContent] contenido del QR: incluye monto si se especificó, si no solo la dirección.
 * [error] lo que se muestra si no se pudieron leer los cobros; el `message` técnico queda en el registro.
 * [sales] las transacciones de la lista, o `null` si no se pudo leer: con ellas se cruzan los pagos sin señal.
 */
data class CobrosUiState(
    val accountId: String = "",
    val totalReceivedStroops: Long = 0L,
    val cobroCount: Int = 0,
    val ultimosCobros: List<Cobro> = emptyList(),
    val incomplete: Boolean = false,
    val loading: Boolean = true,
    val error: UiText? = null,
    // Orden de cobro por monto fijo
    val montoCobro: String = "",    // texto tal como lo escribe el comerciante (USDC)
    val montoStroops: Long = 0L,    // 0 = monto abierto; >0 = orden de cobro fija
) {
    /**
     * Contenido que se codifica en el QR.
     *
     * - Con monto: `raiz:pay?to=<address>&amount=<stroops>` (orden de cobro fija)
     * - Sin monto: solo la Stellar address (cobro abierto — comportamiento anterior)
     */
    val qrContent: String
        get() = if (montoStroops > 0L && accountId.isNotBlank())
            "raiz:pay?to=$accountId&amount=$montoStroops"
        else
            accountId

    val sales: Set<String>? get() = ultimosCobros.map { it.txHash }.toSet().takeIf { error == null }
}

/**
 * ViewModel de CobrosScreen — pantalla exclusiva del rol MERCHANT.
 *
 * Lee los cobros del comercio en el Pool de v2 ([MerchantSalesLoader]): los eventos `payment_v2`
 * filtrados por su dirección. El evento no lleva al pagador. Horizon no sirve aquí: los pagos a
 * comercio son llamadas Soroban, y un comerciante passkey es un contrato C… que Horizon no indexa.
 *
 * Cuando se cobra un pago sin señal ([EnvelopeInbox]), la lista se vuelve a leer: ya tiene una venta más.
 */
@HiltViewModel
class CobrosViewModel @Inject constructor(
    private val walletManager: WalletManager,
    private val sales: MerchantSalesLoader,
    private val inbox: EnvelopeInbox,
) : ViewModel() {

    private val _state = MutableStateFlow(
        CobrosUiState(accountId = walletManager.currentAccountId() ?: ""),
    )
    val state: StateFlow<CobrosUiState> = _state.asStateFlow()

    private var loadJob: Job? = null

    init {
        load()
        viewModelScope.launch { inbox.collections().collect { load() } }
    }

    fun load() {
        val accountId = walletManager.currentAccountId() ?: return
        _state.update { it.copy(accountId = accountId, loading = true, error = null) }
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            when (val r = sales.load(accountId)) {
                is RaizResult.Success -> {
                    val cobros = r.data.cobros
                    Log.i(TAG, "Cobros v2: ${cobros.size}, total=${r.data.totalStroops} stroops, incompleta=${r.data.incomplete}")
                    _state.update {
                        it.copy(
                            loading = false,
                            ultimosCobros = cobros,
                            cobroCount = cobros.size,
                            totalReceivedStroops = r.data.totalStroops,
                            incomplete = r.data.incomplete,
                        )
                    }
                }
                is RaizResult.Error -> {
                    Log.e(TAG, "No se pudieron cargar los cobros: ${r.code} — ${r.message}")
                    _state.update { it.copy(loading = false, error = r.code.toUiText()) }
                }
            }
        }
    }

    /**
     * Actualiza el monto que quiere cobrar el comerciante.
     *
     * Sanea el texto ([sanitizeAmountInput]: dígitos y un separador decimal, coma o punto; con
     * dos, se queda el monto anterior), convierte a stroops ([amountInputToStroops]) y actualiza
     * el estado. El QR en la UI se regenera automáticamente vía [CobrosUiState.qrContent].
     *
     * @param texto Texto tal como lo escribe el usuario en el TextField (USDC).
     */
    fun onMontoCambiado(texto: String) {
        _state.update {
            val monto = sanitizeAmountInput(texto, anterior = it.montoCobro)
            it.copy(montoCobro = monto, montoStroops = amountInputToStroops(monto))
        }
    }

    private companion object {
        const val TAG = "RAIZ"
    }
}

/**
 * El monto tecleado, con solo dígitos y a lo sumo un separador decimal, que queda como punto.
 *
 * Un separador, coma o punto, es el decimal, como en `DepositViewModel.onAmountChange`: con
 * `KeyboardType.Decimal`, los teclados es-CO/es-ES (Gboard, Samsung) emiten ',' y Compose no la
 * traduce; descartarla convertía "4,5" en un cobro de 45 USDC. Con dos separadores o más
 * ("1,234.5", "1.234,5") no se adivina cuál es el decimal ni se funden: vuelve [anterior], así que
 * la tecla no cambia nada. En inglés, una coma de miles se lee como decimal ("1,000" es 1 USDC);
 * la pantalla enseña el monto ya formateado ("Cobro · 1 USDC") antes de cobrar.
 */
internal fun sanitizeAmountInput(texto: String, anterior: String): String {
    val filtrado = texto.replace(',', '.').filter { it.isDigit() || it == '.' }
    return if (filtrado.count { it == '.' } > 1) anterior else filtrado
}

/**
 * Stroops del texto ya saneado; 0 si no hay número (cobro abierto). Con `BigDecimal`, no con
 * `Double`: 0.57 daba 5 699 999 stroops. Lo que pasa de siete decimales se trunca, y un monto que
 * no cabe en un `Long` se queda en el máximo, como hacía la conversión de antes.
 */
internal fun amountInputToStroops(sanitizado: String): Long {
    val usdc = sanitizado.toBigDecimalOrNull() ?: return 0L
    val stroops = usdc.movePointRight(RaizConstants.USDC_DECIMALS).setScale(0, RoundingMode.DOWN)
    return if (stroops > Long.MAX_VALUE.toBigDecimal()) Long.MAX_VALUE else stroops.toLong()
}
