package com.raiz.app.ui.rewards

import android.app.Activity
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.raiz.app.R
import com.raiz.app.data.chain.PoolClient
import com.raiz.app.data.chain.RewardsClient
import com.raiz.app.data.chain.TxOutcome
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.model.v2.Reward
import com.raiz.app.data.wallet.SignerWallet
import com.raiz.app.data.wallet.authorize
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

sealed interface RedeemStatus {
    data object Submitting : RedeemStatus
    data class Ok(val redemptionId: Long?, val txHash: String) : RedeemStatus
    data class Pending(val txHash: String) : RedeemStatus
    data class Failed(val code: RaizErrorCode, val text: UiText = code.toUiText()) : RedeemStatus
}

data class RewardSection(val territoryId: String, val territoryName: String?, val rewards: List<Reward>)

data class RewardsUiState(
    val loading: Boolean = true,
    val error: UiText? = null,
    val sections: List<RewardSection> = emptyList(),
    val points: Long? = null,
    val redeemState: Map<Long, RedeemStatus> = emptyMap(),
)

@HiltViewModel
class RewardsViewModel @Inject constructor(
    private val rewards: RewardsClient,
    private val pool: PoolClient,
    private val wallet: SignerWallet,
) : ViewModel() {

    private val _state = MutableStateFlow(RewardsUiState())
    val state: StateFlow<RewardsUiState> = _state.asStateFlow()

    private var loadJob: Job? = null

    init {
        refresh()
    }

    /**
     * Relee los premios y los puntos, salvo que ya lo esté haciendo: al abrir la pantalla, al volver a ella y con "Reintentar".
     * La pestaña se conserva al cambiar a otra, y mientras tanto se pudo pagar y ganar puntos.
     */
    fun refresh() {
        if (loadJob?.isActive != true) load(quiet = _state.value.sections.isNotEmpty())
    }

    /**
     * Canjea [reward] con los puntos de la wallet (Rewards v2, `redeem`): la cuenta `G…` firma; una
     * wallet passkey autoriza por su kit. Mientras se envía, o si ya entró o quedó pendiente, no se
     * ofrece otra vez.
     */
    fun redeem(reward: Reward, activity: Activity? = null) {
        when (_state.value.redeemState[reward.id]) {
            RedeemStatus.Submitting, is RedeemStatus.Ok, is RedeemStatus.Pending -> return
            is RedeemStatus.Failed, null -> Unit
        }
        setRedeem(reward.id, RedeemStatus.Submitting)
        viewModelScope.launch {
            val signer = wallet.signer()
            if (signer == null) {
                setRedeem(reward.id, RedeemStatus.Failed(RaizErrorCode.UNAUTHORIZED, UiText.Resource(R.string.rewards_card_error_no_wallet)))
                return@launch
            }
            val result = signer.authorize(
                activity,
                byAccount = { rewards.redeem(it, reward.id) },
                bySmartAccount = { rewards.redeem(it, reward.id) },
            )
            val status = when (result) {
                is RaizResult.Success -> when (val outcome = result.data) {
                    is TxOutcome.Confirmed -> RedeemStatus.Ok(outcome.value, outcome.txHash)
                    is TxOutcome.ConfirmedUnreadable -> RedeemStatus.Ok(null, outcome.txHash)
                    is TxOutcome.Pending -> RedeemStatus.Pending(outcome.txHash)
                }
                is RaizResult.Error -> RedeemStatus.Failed(result.code)
            }
            setRedeem(reward.id, status)
            // Entró: los puntos y las unidades cambiaron.
            if (status is RedeemStatus.Ok) load(quiet = true)
        }
    }

    fun dismissRedeem(rewardId: Long) = _state.update { it.copy(redeemState = it.redeemState - rewardId) }

    private fun setRedeem(rewardId: Long, status: RedeemStatus) =
        _state.update { it.copy(redeemState = it.redeemState + (rewardId to status)) }

    /**
     * Lee los puntos de la wallet y los premios de cada territorio. Con [quiet], sin la pantalla de carga: si algo no se puede
     * leer, queda lo que ya se veía.
     */
    private fun load(quiet: Boolean) {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            if (!quiet) _state.update { it.copy(loading = true, error = null) }
            val address = wallet.signer()?.address
            val points = address?.let { readPoints(it) } ?: _state.value.points
            when (val read = readSections()) {
                is RaizResult.Success -> _state.update { it.copy(loading = false, error = null, sections = read.data, points = points) }
                is RaizResult.Error -> {
                    Log.w(TAG, "no se pudieron leer los premios: ${read.code}")
                    _state.update { it.copy(loading = false, error = if (quiet) null else read.code.toUiText(), points = points) }
                }
            }
        }
    }

    /** Los territorios que tienen premios. Es un error si no se pudo leer la lista de territorios, ni los premios de ninguno. */
    private suspend fun readSections(): RaizResult<List<RewardSection>> {
        val territories = when (val listed = pool.listTerritories()) {
            is RaizResult.Success -> listed.data
            is RaizResult.Error -> return listed
        }
        var failure: RaizResult.Error? = null
        val sections = territories.mapNotNull { territoryId ->
            when (val read = section(territoryId)) {
                is RaizResult.Success -> read.data
                is RaizResult.Error -> {
                    failure = read
                    _state.value.sections.firstOrNull { it.territoryId == territoryId }
                }
            }
        }
        return failure?.takeIf { sections.isEmpty() } ?: RaizResult.Success(sections)
    }

    /** Los puntos de [address]; `null` si no se pudieron leer (no se muestran como cero). */
    private suspend fun readPoints(address: String): Long? = when (val read = rewards.getPoints(address)) {
        is RaizResult.Success -> read.data
        is RaizResult.Error -> {
            Log.w(TAG, "no se pudieron leer los puntos: ${read.code}")
            null
        }
    }

    /** Los premios de un territorio; `null` si no tiene. */
    private suspend fun section(territoryId: String): RaizResult<RewardSection?> {
        val listed = when (val read = rewards.listRewards(territoryId)) {
            is RaizResult.Success -> read.data
            is RaizResult.Error -> {
                Log.w(TAG, "no se pudieron leer los premios de un territorio: ${read.code}")
                return read
            }
        }
        if (listed.isEmpty()) return RaizResult.Success(null)
        val name = when (val territory = pool.getTerritory(territoryId)) {
            is RaizResult.Success -> territory.data.name
            is RaizResult.Error -> null
        }
        return RaizResult.Success(RewardSection(territoryId, name, listed))
    }

    private companion object {
        const val TAG = "RAIZ"
    }
}

// ── Reglas de la tarjeta de un premio (antes en el `Reward` de v1) ──────────────────────────────

/** Sin unidades: el contrato lo lista igual (`list_rewards` incluye los agotados). */
internal val Reward.outOfStock: Boolean get() = stock <= 0L

/**
 * Si se ofrece canjearlo con [points]. Con los puntos sin leer (`null`) se ofrece si hay unidades:
 * decide el contrato (`InsufficientPoints`, 403, con su texto).
 */
internal fun Reward.canAffordWith(points: Long?): Boolean = !outOfStock && (points == null || points >= pointsCost)

/** Puntos que faltan para este premio (≥ 0). */
internal fun Reward.shortfallFrom(points: Long): Long = (pointsCost - points).coerceAtLeast(0L)

/** Fracción 0..1 de la barra "tus puntos / costo"; vacía con los puntos sin leer. */
internal fun Reward.progressFrom(points: Long?): Float = when {
    points == null -> 0f
    pointsCost <= 0L -> 1f
    else -> (points.toFloat() / pointsCost).coerceIn(0f, 1f)
}
