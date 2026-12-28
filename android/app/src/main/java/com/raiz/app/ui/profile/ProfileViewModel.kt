package com.raiz.app.ui.profile

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.model.RoleContext
import com.raiz.app.data.model.UserRole
import com.raiz.app.data.model.WalletState
import com.raiz.app.data.receipts.HistoryEntry
import com.raiz.app.data.receipts.PayerOverview
import com.raiz.app.data.security.AppLock
import com.raiz.app.data.stellar.DepositAccountManager
import com.raiz.app.data.stellar.HorizonStream
import com.raiz.app.data.stellar.RoleResolver
import com.raiz.app.data.stellar.SorobanClient
import com.raiz.app.data.stellar.WalletManager
import com.raiz.app.ui.i18n.UiText
import com.raiz.app.ui.i18n.toUiText
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * Estado de ProfileScreen.
 *
 * Las secciones de votación (residentes) y cobros (comerciantes) viven en sus propias pantallas:
 * ProposalsScreen y CobrosScreen. ProfileScreen gestiona el historial de pagos, el QR propio y la
 * configuración (seguridad, alta de comercio, salir).
 *
 * - [detectedRole]  : rol real on-chain del address del wallet. Null mientras resuelve.
 * - [savedRole]     : rol guardado en el teléfono, el que decide las pestañas de la barra inferior.
 * - [effectiveRole] : lo que la UI renderiza.
 * - [history]       : pagos a comercios del diario de recibos (solo los hechos desde este
 *                     teléfono), los cobros si la cuenta es un comercio, y pagos clásicos de
 *                     Horizon, del más reciente al más antiguo.
 */
data class ProfileUiState(
    val wallet: WalletState,
    val detectedRole: RoleContext? = null,
    val savedRole: UserRole? = null,
    val history: List<HistoryEntry> = emptyList(),
    val historyLoading: Boolean = true,
    /** Texto del error del historial, solo si no hay nada que enseñar; el detalle va al registro. */
    val historyError: UiText? = null,
    val appLockEnabled: Boolean = false,
    val appLockAvailable: Boolean = false,
    /**
     * Wallet passkey con un depósito a medio camino en su cuenta de depósito. Se decide solo
     * con datos locales (sirve sin red): antes de cerrar sesión se avisa, porque ese dinero se
     * queda guardado en el teléfono hasta que se vuelva a entrar con la misma passkey.
     */
    val depositInTransit: Boolean = false,
) {
    /**
     * El rol que dice la red. Mientras no conteste, quien tiene guardado el de comercio sigue siéndolo: solo se guarda
     * tras el registro o cuando lo dijo la red. El de residente no vale, porque se elige antes de tener la credencial.
     */
    val effectiveRole: UserRole
        get() = when {
            detectedRole?.confirmed == true -> detectedRole.role
            savedRole == UserRole.MERCHANT -> UserRole.MERCHANT
            else -> UserRole.TOURIST
        }
}

@HiltViewModel
class ProfileViewModel @Inject constructor(
    private val walletManager: WalletManager,
    private val horizonStream: HorizonStream,
    private val sorobanClient: SorobanClient,   // saldo SAC de las wallets passkey
    private val roleResolver: RoleResolver,
    private val appLock: AppLock,
    private val depositAccounts: DepositAccountManager,
    // C7: puntos de Rewards v2 e historial (diario de recibos + Horizon).
    private val payerOverview: PayerOverview,
) : ViewModel() {

    private val _state = MutableStateFlow(
        ProfileUiState(wallet = walletManager.currentWallet(), savedRole = walletManager.preferredRole()),
    )
    val state: StateFlow<ProfileUiState> = _state.asStateFlow()

    private var historyJob: Job? = null

    init {
        observeBalance()
        loadPoints()
        loadHistory()
        resolveRole()
        refreshDepositInTransit()
        _state.update {
            it.copy(appLockEnabled = appLock.enabled, appLockAvailable = appLock.canAuthenticate())
        }
        // Auto-refresco periódico — un solo loop para no duplicar coroutines.
        viewModelScope.launch {
            while (true) {
                delay(AUTO_REFRESH_INTERVAL_MS)
                refresh()
            }
        }
    }

    /** Activa/desactiva el bloqueo biométrico de la app. */
    fun setAppLockEnabled(enabled: Boolean) {
        appLock.enabled = enabled
        _state.update { it.copy(appLockEnabled = enabled) }
    }

    /**
     * Suscribe al balance USDC:
     *   - Passkey (C...): lectura puntual inicial — las actualizaciones se delegan
     *     al loop de auto-refresco periódico (un solo loop activo por ViewModel).
     *   - Clásica (G...): Horizon cada pocos segundos. Sin red se queda el último saldo leído.
     */
    private fun observeBalance() {
        viewModelScope.launch {
            val accountId = walletManager.currentAccountId() ?: return@launch

            if (walletManager.isPasskeyWallet()) {
                // Solo lectura inicial — refresh() llama refreshBalanceOnce()
                // para no tener dos loops infinitos activos.
                refreshBalanceOnce()
                return@launch
            }

            horizonStream.accountFlow(accountId).collect { account ->
                _state.update { it.copy(wallet = it.wallet.copy(usdcBalanceStroops = account?.fundUsdcStroops ?: 0L)) }
            }
        }
    }

    /**
     * Una sola lectura del saldo USDC para wallets passkey (smart accounts C...).
     * Para wallets clásicas no hace nada: su saldo ya se lee cada pocos segundos.
     * Se invoca en la carga inicial y en cada ciclo de refresh().
     */
    private suspend fun refreshBalanceOnce() {
        if (!walletManager.isPasskeyWallet()) return
        val accountId = walletManager.currentAccountId() ?: return
        when (val r = sorobanClient.usdcBalanceOfContract(accountId)) {
            is RaizResult.Success -> {
                Log.i(TAG, "Saldo SAC (refresco): ${r.data} stroops")
                _state.update { it.copy(wallet = it.wallet.copy(usdcBalanceStroops = r.data)) }
            }
            is RaizResult.Error -> Log.w(TAG, "refreshBalanceOnce: ${r.message}")
        }
    }

    /**
     * Los puntos del pagador en Rewards v2. Hasta 3 intentos con pausa, porque el RPC de Soroban
     * a veces tarda en propagar ledgers recientes. BalancesRow los muestra al llegar.
     */
    private fun loadPoints() {
        viewModelScope.launch {
            val accountId = walletManager.currentAccountId() ?: return@launch
            repeat(MAX_POINTS_RETRIES) { intento ->
                when (val r = payerOverview.points(accountId)) {
                    is RaizResult.Success -> {
                        Log.i(TAG, "Puntos v2 en perfil: ${r.data} pts")
                        _state.update { it.copy(wallet = it.wallet.copy(points = r.data)) }
                        return@launch   // éxito — no seguir reintentando
                    }
                    is RaizResult.Error -> {
                        Log.w(TAG, "puntos v2 intento ${intento + 1}/$MAX_POINTS_RETRIES: ${r.code} — ${r.message}")
                        if (intento < MAX_POINTS_RETRIES - 1) delay(RETRY_DELAY_MS)
                    }
                }
            }
        }
    }

    /**
     * Historial fusionado ([PayerOverview.history]):
     *  1. Los pagos a comercios del diario de recibos: solo los hechos desde este teléfono. La red
     *     no deja buscar los pagos de un pagador y la app no pide eventos filtrados por su dirección.
     *  2. Los pagos clásicos de Horizon, entrantes y salientes (el faucet de una wallet semilla,
     *     por ejemplo). Las transferencias de un pago a comercio que ya está en el diario no se repiten.
     *  3. Los cobros, solo si el rol ya resuelto es el de un comercio: [resolveRole] recarga al saberlo.
     *
     * Lo que ya se ve se queda hasta que llega lo nuevo.
     */
    fun loadHistory() {
        historyJob?.cancel()
        historyJob = viewModelScope.launch {
            val accountId = walletManager.currentAccountId()
            if (accountId == null) {
                _state.update { it.copy(history = emptyList(), historyLoading = false) }
                return@launch
            }
            val page = payerOverview.history(accountId, isMerchant = _state.value.detectedRole?.role == UserRole.MERCHANT)
            // Solo hay error si NO hay nada que enseñar y falló una lectura.
            val error = page.error?.let {
                Log.e(TAG, "historial: falló la lectura ($it) y no hay pagos que enseñar")
                it.toUiText()
            }
            _state.update { it.copy(history = page.entries, historyLoading = false, historyError = error) }
        }
    }

    /**
     * Recarga historial, puntos y saldo (one-shot para passkey).
     * Llamado desde ON_RESUME y desde el loop de auto-refresco periódico.
     */
    fun refresh() {
        // Una lectura que tarda más que el refresco no se corta: si no, no acabaría nunca.
        if (historyJob?.isActive != true) loadHistory()
        loadPoints()
        resolveRole()
        viewModelScope.launch { refreshBalanceOnce() }
        refreshDepositInTransit()
    }

    /**
     * ¿La wallet passkey activa tiene un depósito a medio camino? Lectura local (archivo
     * cifrado, sin red) fuera del hilo principal. En wallets de semilla siempre es `false`.
     */
    private fun refreshDepositInTransit() {
        viewModelScope.launch {
            val inTransit = withContext(Dispatchers.IO) { depositAccounts.hasPendingDeposit() }
            _state.update { if (it.depositInTransit == inTransit) it else it.copy(depositInTransit = inTransit) }
        }
    }

    private fun resolveRole() {
        viewModelScope.launch {
            val accountId = walletManager.currentAccountId() ?: return@launch
            val role = roleResolver.resolve(accountId)
            val before = _state.value.detectedRole
            if (role == before || (before != null && !role.confirmed)) return@launch
            Log.i(TAG, "Rol detectado en perfil: ${role.role}")
            _state.update { it.copy(detectedRole = role) }
            if (role.role == UserRole.MERCHANT) loadHistory()
        }
    }

    private companion object {
        const val TAG = "RAIZ"
        /** Intervalo del loop de auto-refresco periódico (20 s). Mismo valor que WalletViewModel. */
        const val AUTO_REFRESH_INTERVAL_MS = 20_000L
        /** Pausa entre reintentos de los puntos. */
        const val RETRY_DELAY_MS = 2_000L
        /** Número máximo de intentos para cargar puntos. */
        const val MAX_POINTS_RETRIES = 3
    }
}
