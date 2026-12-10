package com.raiz.app.ui.rewards

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.raiz.app.R
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.model.Reward
import com.raiz.app.data.stellar.SorobanClient
import com.raiz.app.data.stellar.WalletManager
import com.raiz.app.ui.i18n.UiText
import com.raiz.app.ui.i18n.toUiText
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Nombres propios de los territorios sembrados en testnet (`scripts/seed_testnet.sh`), que titulan
 * las secciones de premios. Son datos de demostración, no textos de la interfaz: se muestran tal
 * cual en los dos idiomas (excepciones `const` en `android/i18n-exceptions.txt`).
 */
private object RewardsTerritoryNames {
    const val CENTRO_HISTORICO = "Centro Histórico"
    const val BARRIO_NORTE = "Barrio Norte"
    const val COSTA_VIEJA = "Costa Vieja"
}

/** Estado de un canje individual (id → estado). */
sealed interface RedeemStatus {
    data object Submitting : RedeemStatus
    data class Ok(val redemptionId: Long) : RedeemStatus

    /** [text] es lo que se muestra: por defecto, el de [code]; el `message` técnico queda en el registro. */
    data class Failed(val code: RaizErrorCode, val text: UiText = code.toUiText()) : RedeemStatus
}

/** [error] es lo que se muestra. */
data class RewardsUiState(
    val loading: Boolean = true,
    val error: UiText? = null,
    /** Rewards agrupados por barrio para listar por sección. */
    val rewardsByBarrio: List<Pair<String, List<Reward>>> = emptyList(),
    /** Puntos del turista on-chain. -1 si aún no se cargó. */
    val points: Long = -1L,
    /** Estado de redeems en curso o resueltos. */
    val redeemState: Map<Long, RedeemStatus> = emptyMap(),
)

@HiltViewModel
class RewardsViewModel @Inject constructor(
    private val sorobanClient: SorobanClient,
    private val walletManager: WalletManager,
) : ViewModel() {

    private val _state = MutableStateFlow(RewardsUiState())
    val state: StateFlow<RewardsUiState> = _state.asStateFlow()

    init {
        loadAll()
    }

    /** Carga rewards de los 3 barrios + puntos del turista en paralelo. */
    fun loadAll() {
        viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null) }
            val accountId = walletManager.mockWallet().publicKey

            // Carga paralela de rewards por barrio.
            val barrios = BARRIOS.entries.toList()
            val deferred = barrios.map { (id, name) ->
                async {
                    name to sorobanClient.listRewards(id)
                }
            }
            val results = deferred.awaitAll()
            val combined = mutableListOf<Pair<String, List<Reward>>>()
            results.forEach { (name, r) ->
                when (r) {
                    is RaizResult.Success -> if (r.data.isNotEmpty()) combined += name to r.data
                    is RaizResult.Error -> Log.w(TAG, "listRewards($name): ${r.message}")
                }
            }

            // Puntos del turista
            val points = when (val r = sorobanClient.getPoints(accountId)) {
                is RaizResult.Success -> r.data
                is RaizResult.Error -> {
                    Log.w(TAG, "getPoints: ${r.message}")
                    0L
                }
            }
            Log.i(TAG, "Rewards cargados: ${combined.sumOf { it.second.size }} en ${combined.size} barrios · puntos=$points")

            _state.update {
                it.copy(
                    loading = false,
                    rewardsByBarrio = combined,
                    points = points,
                )
            }
        }
    }

    /** Canje firmado de un reward. Refresca tras OK. */
    fun redeem(reward: Reward) {
        viewModelScope.launch {
            _state.update { it.copy(redeemState = it.redeemState + (reward.id to RedeemStatus.Submitting)) }

            val keyPair = walletManager.currentKeyPair()
            if (keyPair == null) {
                _state.update {
                    it.copy(
                        redeemState = it.redeemState + (reward.id to RedeemStatus.Failed(
                            RaizErrorCode.UNAUTHORIZED,
                            UiText.Resource(R.string.rewards_card_error_no_wallet),
                        )),
                    )
                }
                return@launch
            }

            Log.i(TAG, "Canjeando reward ${reward.id} (${reward.name})")
            when (val r = sorobanClient.redeem(keyPair, reward.id)) {
                is RaizResult.Success -> {
                    Log.i(TAG, "Canje OK · redemption_id=${r.data}")
                    _state.update {
                        it.copy(redeemState = it.redeemState + (reward.id to RedeemStatus.Ok(r.data)))
                    }
                    // Refrescar puntos + stock
                    loadAll()
                }
                // El texto de su código (strings_errors.xml): INSUFFICIENT_POINTS, OUT_OF_STOCK,
                // NOT_FOUND y UNAUTHORIZED ya tenían el suyo; los demás también.
                is RaizResult.Error -> {
                    Log.e(TAG, "Canje falló: ${r.code} — ${r.message}")
                    _state.update {
                        it.copy(redeemState = it.redeemState + (reward.id to RedeemStatus.Failed(r.code)))
                    }
                }
            }
        }
    }

    /** Limpia el feedback de un canje tras mostrarlo. */
    fun dismissRedeem(rewardId: Long) {
        _state.update { it.copy(redeemState = it.redeemState - rewardId) }
    }

    private companion object {
        const val TAG = "RAIZ"
        val BARRIOS: LinkedHashMap<String, String> = linkedMapOf(
            "ce47120000000000000000000000000000000000000000000000000000000001" to RewardsTerritoryNames.CENTRO_HISTORICO,
            "bba17e0000000000000000000000000000000000000000000000000000000002" to RewardsTerritoryNames.BARRIO_NORTE,
            "c057a9000000000000000000000000000000000000000000000000000000000a" to RewardsTerritoryNames.COSTA_VIEJA,
        )
    }
}
