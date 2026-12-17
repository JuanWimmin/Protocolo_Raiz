package com.raiz.app.ui.treasury

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.raiz.app.data.chain.PoolClient
import com.raiz.app.data.chain.YieldSourceClient
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.model.v2.BlendReserve
import com.raiz.app.ui.i18n.UiText
import com.raiz.app.ui.i18n.toUiText
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Lo que muestra un territorio en YieldScreen, leído del Pool v2: su fondo líquido (`pool_balance`
 * de `get_territory`), las participaciones del vault (`get_vault_shares`, que no son USDC) y lo que
 * valen (`get_vault_value`). `null`: no se pudo leer (no se muestra como cero).
 */
data class TerritoryYield(
    val territoryId: String,
    val name: String?,
    val fundStroops: Long?,
    val shares: Long?,
    val valueStroops: Long?,
)

data class YieldUiState(
    val loading: Boolean = true,
    val error: UiText? = null,
    val territories: List<TerritoryYield> = emptyList(),
    /** El pool de Blend entero; `null`: no se pudo leer (no se muestra como cero). */
    val blend: BlendReserve? = null,
    /** El APY que estima el adaptador, en puntos básicos; `null`: no se pudo leer. */
    val apyBps: Long? = null,
)

/**
 * ViewModel de YieldScreen (C5): solo lectura. En v2, depositar en el vault y rescatar de él lo
 * firman el operador o el Treasury (`Pool.deposit_idle_to_vault`, `redeem_from_vault`), no la wallet,
 * y el relayer 0.5.0 documenta esos endpoints solo para v1: la pantalla no ofrece ninguna acción.
 *
 * El pool de Blend y el APY se leen aparte de los territorios: si fallan, la pantalla sigue.
 */
@HiltViewModel
class YieldViewModel @Inject constructor(
    private val pool: PoolClient,
    private val source: YieldSourceClient,
) : ViewModel() {

    private val _state = MutableStateFlow(YieldUiState())
    val state: StateFlow<YieldUiState> = _state.asStateFlow()

    private var loadJob: Job? = null

    init {
        refresh()
    }

    fun refresh() {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null) }
            launch {
                val blend = valueOrNull("get_reserve", source.blendReserve())
                _state.update { it.copy(blend = blend) }
            }
            launch {
                val apyBps = valueOrNull("apy_hint", source.apyHintBps())
                _state.update { it.copy(apyBps = apyBps) }
            }
            val ids = when (val listed = pool.listTerritories()) {
                is RaizResult.Success -> listed.data
                is RaizResult.Error -> {
                    _state.update { it.copy(loading = false, error = listed.code.toUiText()) }
                    return@launch
                }
            }
            val territories = ids.map { id ->
                val territory = valueOrNull("get_territory", pool.getTerritory(id))
                TerritoryYield(
                    territoryId = id,
                    name = territory?.name,
                    fundStroops = territory?.poolBalance,
                    shares = valueOrNull("get_vault_shares", pool.getVaultShares(id)),
                    valueStroops = valueOrNull("get_vault_value", pool.getVaultValue(id)),
                )
            }
            _state.update { it.copy(loading = false, error = null, territories = territories) }
        }
    }

    private fun <T> valueOrNull(label: String, read: RaizResult<T>): T? = when (read) {
        is RaizResult.Success -> read.data
        is RaizResult.Error -> {
            Log.w(TAG, "$label: ${read.code}")
            null
        }
    }

    private companion object {
        const val TAG = "RAIZ"
    }
}
