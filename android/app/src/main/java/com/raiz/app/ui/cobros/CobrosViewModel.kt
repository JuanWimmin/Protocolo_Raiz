package com.raiz.app.ui.cobros

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.raiz.app.data.model.PaymentRecord
import com.raiz.app.data.model.RaizConstants
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.stellar.SorobanClient
import com.raiz.app.data.stellar.WalletManager
import com.raiz.app.ui.i18n.UiText
import com.raiz.app.ui.i18n.toUiText
import dagger.hilt.android.lifecycle.HiltViewModel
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
 * [ultimosCobros] son los últimos pagos ENTRANTES (isOutgoing = false).
 * [totalReceivedStroops] suma de todos los cobros cargados.
 * [montoCobro] texto USDC que teclea el comerciante (vacío = cobro abierto).
 * [montoStroops] conversión de [montoCobro] a stroops; 0 = monto abierto.
 * [qrContent] contenido del QR: incluye monto si se especificó, si no solo la dirección.
 * [error] lo que se muestra si no se pudo leer el historial; el `message` técnico queda en el registro.
 */
data class CobrosUiState(
    val accountId: String = "",
    val totalReceivedStroops: Long = 0L,
    val cobroCount: Int = 0,
    val ultimosCobros: List<PaymentRecord> = emptyList(),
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
}

/**
 * ViewModel de CobrosScreen — pantalla exclusiva del rol MERCHANT.
 *
 * Lee las VENTAS RECIBIDAS vía [SorobanClient.tourPaymentEvents] (eventos
 * `payment` del Pool donde este comerciante es el destinatario) y filtra los
 * entrantes. Horizon NO sirve aquí: los pagos a comercio son llamadas Soroban
 * (no pagos clásicos), y un comerciante passkey es un contrato C… que Horizon
 * tampoco indexa — por eso antes salía siempre 0.
 */
@HiltViewModel
class CobrosViewModel @Inject constructor(
    private val walletManager: WalletManager,
    private val sorobanClient: SorobanClient,
) : ViewModel() {

    private val _state = MutableStateFlow(
        CobrosUiState(accountId = walletManager.currentAccountId() ?: ""),
    )
    val state: StateFlow<CobrosUiState> = _state.asStateFlow()

    init {
        load()
    }

    fun load() {
        val accountId = walletManager.currentAccountId() ?: return
        _state.update { it.copy(accountId = accountId, loading = true, error = null) }
        viewModelScope.launch {
            when (val r = sorobanClient.tourPaymentEvents(accountId)) {
                is RaizResult.Success -> {
                    // Ventas recibidas = eventos del Pool donde este comerciante es
                    // el destinatario (isOutgoing = false). Los salientes (compras
                    // propias del comerciante) se excluyen.
                    val incoming = r.data.filter { !it.isOutgoing }
                    val total = incoming.sumOf { it.amountStroops }
                    Log.i(TAG, "Ventas recibidas: ${incoming.size}, total=$total stroops")
                    _state.update {
                        it.copy(
                            loading = false,
                            ultimosCobros = incoming,
                            cobroCount = incoming.size,
                            totalReceivedStroops = total,
                        )
                    }
                }
                is RaizResult.Error -> {
                    Log.e(TAG, "No se pudieron cargar las ventas: ${r.code} — ${r.message}")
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
