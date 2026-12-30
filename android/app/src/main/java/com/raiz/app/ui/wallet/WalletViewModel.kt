package com.raiz.app.ui.wallet

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.raiz.app.R
import com.raiz.app.data.model.PassportData
import com.raiz.app.data.model.PassportLevel
import com.raiz.app.data.model.RaizConstants
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.model.WalletState
import com.raiz.app.data.model.abbreviated
import com.raiz.app.data.receipts.PassportStats
import com.raiz.app.data.receipts.PayerOverview
import com.raiz.app.data.relayer.RelayerClient
import com.raiz.app.data.stellar.ClassicAccountSnapshot
import com.raiz.app.data.stellar.DeploymentsLoader
import com.raiz.app.data.stellar.DepositAccountManager
import com.raiz.app.data.stellar.HorizonStream
import com.raiz.app.data.stellar.SorobanClient
import com.raiz.app.data.stellar.WalletManager
import com.raiz.app.ui.i18n.UiText
import com.raiz.app.ui.i18n.toUiText
import com.soneso.stellar.sdk.KeyPair
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * Estado del onboarding on-chain del wallet activo. Una wallet recién creada
 * tiene que pasar por estos 3 pasos antes de poder operar como turista o
 * comerciante. El banner de WalletScreen muestra uno solo a la vez según el
 * step actual; al completarse todos se oculta.
 */
enum class AccountSetupStep {
    FUND_XLM,           // La cuenta no existe en Stellar todavía (falta XLM).
    ACTIVATE_TRUSTLINE, // Cuenta existe pero no tiene trustline USDC.
    REQUEST_USDC,       // Trustline OK pero balance USDC = 0 (demo faucet).
    DONE,               // Lista para usar.
}

/** El paso que le falta a una cuenta clásica leída en Horizon; `null`: no existe en la red. */
internal fun setupStep(account: ClassicAccountSnapshot?): AccountSetupStep = when {
    account == null -> AccountSetupStep.FUND_XLM
    account.fundUsdcStroops == null -> AccountSetupStep.ACTIVATE_TRUSTLINE
    account.fundUsdcStroops == 0L -> AccountSetupStep.REQUEST_USDC
    else -> AccountSetupStep.DONE
}

sealed interface WalletUiState {
    data object Loading : WalletUiState
    data class Ready(
        val wallet: WalletState,
        /** Estado del pool del territorio: conectando, su saldo, sin territorio o sin red. */
        val poolBalanceLabel: UiText,
        /** Aporte al territorio: la suma de los recibos del diario de este teléfono; `null` = aún no se leyó. */
        val contributionStroops: Long? = null,
        val passport: PassportData? = null,
        val setupStep: AccountSetupStep = AccountSetupStep.DONE,
        val setupInProgress: Boolean = false,
        /** Texto del último fallo del alta on-chain; el detalle va al registro. */
        val setupError: UiText? = null,
        /** false si falta `raiz.relayer.url` en local.properties. */
        val relayerConfigured: Boolean = true,
        /**
         * `idempotency-key` del intento de faucet en curso (H1): se conserva en
         * los reintentos (misma key → el relayer devuelve el mismo `txHash`, no
         * paga dos veces) y se descarta al llegar el éxito.
         */
        val faucetAttemptKey: String? = null,
        /** Address (body del faucet) con la que se generó [faucetAttemptKey]; si cambia, key nueva. */
        val faucetAttemptFingerprint: String? = null,
        /**
         * Saldo del USDC del anchor de prueba (D3, SEP-24), NUNCA sumado al
         * BalanceCard: es un asset distinto al USDC (Blend) que usa el fondo
         * del barrio. Solo lo tienen las wallets G… (en passkey ese saldo
         * vive en la cuenta de depósito: ver [depositInTransit]).
         */
        val anchorUsdcBalanceStroops: Long = 0L,
        /**
         * Wallet passkey: hay un depósito a medio camino en su cuenta de depósito
         * (USDC del anchor sin convertir, USDC del fondo sin enviar al smart
         * account, o una transacción sin confirmar). Inicio muestra una fila
         * tocable que lleva a Depositar, donde se termina solo. Sin monto: son
         * dos activos distintos y no se suman.
         */
        val depositInTransit: Boolean = false,
    ) : WalletUiState {
        /** Con lo que se leyó de la cuenta. Con una acción del alta en marcha, el paso no cambia hasta que termina. */
        fun withAccount(balanceStroops: Long, anchorBalanceStroops: Long, step: AccountSetupStep): Ready {
            val shown = if (setupInProgress) setupStep else step
            return copy(
                wallet = wallet.copy(usdcBalanceStroops = balanceStroops),
                anchorUsdcBalanceStroops = anchorBalanceStroops,
                setupStep = shown,
                setupError = setupError.takeIf { shown == setupStep },
            )
        }

        /** Con lo que dice el diario del teléfono. El aporte se sabe sin red; el pasaporte no, porque enseña los puntos. */
        fun withPassport(accountId: String, stats: PassportStats): Ready {
            val points = wallet.points ?: return copy(contributionStroops = stats.contributionStroops)
            val level = PassportLevel.fromPoints(points)
            return copy(
                contributionStroops = stats.contributionStroops,
                passport = PassportData(
                    // Solo la seña de la cuenta: PassportCard le antepone "Viajer@" en el idioma de la app.
                    accountTag = accountId.takeLast(4),
                    level = level,
                    points = points,
                    pointsToNextLevel = level.ptsToNext(points),
                    contributionStroops = stats.contributionStroops,
                    merchantsPaid = stats.merchantsPaid,
                    territories = stats.territories,
                ),
            )
        }
    }
    data class Error(val message: UiText) : WalletUiState
}

@HiltViewModel
class WalletViewModel @Inject constructor(
    private val walletManager: WalletManager,
    private val sorobanClient: SorobanClient,
    private val horizonStream: HorizonStream,
    private val deploymentsLoader: DeploymentsLoader,
    private val relayerClient: RelayerClient,
    private val depositAccounts: DepositAccountManager,
    // C7: puntos de Rewards v2, pool del territorio y pasaporte del diario de recibos.
    private val payerOverview: PayerOverview,
) : ViewModel() {

    private val deployments by lazy { deploymentsLoader.load() }

    private val _state = MutableStateFlow<WalletUiState>(
        WalletUiState.Ready(
            wallet = walletManager.currentWallet(),
            poolBalanceLabel = UiText.Resource(R.string.wallet_pool_connecting),
            relayerConfigured = relayerClient.isConfigured(),
        ),
    )
    val state: StateFlow<WalletUiState> = _state.asStateFlow()

    /** La acción del alta en marcha. Va de una en una: el botón se apaga al repintar, y el segundo de dos toques seguidos llega antes. */
    private var setupJob: Job? = null

    init {
        observeAccount()
        loadPoolLine()
        loadPassport()
        refreshDepositInTransit()
        // Auto-refresco periódico — un solo loop para no duplicar coroutines.
        viewModelScope.launch {
            while (true) {
                kotlinx.coroutines.delay(AUTO_REFRESH_INTERVAL_MS)
                refresh()
            }
        }
    }

    /**
     * El saldo y el paso del alta que falta, que salen de la misma lectura. Una wallet clásica (`G…`) se lee en Horizon cada pocos
     * segundos. Una passkey (`C…`), que Horizon no conoce, se lee al abrir y en cada [refresh].
     */
    private fun observeAccount() {
        viewModelScope.launch {
            val accountId = walletManager.currentAccountId() ?: return@launch
            if (walletManager.isPasskeyWallet()) readAccount() else horizonStream.accountFlow(accountId).collect(::showAccount)
        }
    }

    /** Lee la cuenta ahora. Si no se puede, queda lo que ya se veía. */
    private suspend fun readAccount() {
        val accountId = walletManager.currentAccountId() ?: return
        if (walletManager.isPasskeyWallet()) {
            // Las wallets passkey son smart accounts: el servicio de Soneso ya las crea con XLM y no necesitan friendbot ni
            // trustline. Lo único que les puede faltar es el USDC, que guarda su SAC.
            when (val read = sorobanClient.usdcBalanceOfContract(accountId)) {
                is RaizResult.Success -> show(
                    balanceStroops = read.data,
                    anchorBalanceStroops = 0L,
                    step = if (read.data > 0L) AccountSetupStep.DONE else AccountSetupStep.REQUEST_USDC,
                )
                is RaizResult.Error -> Log.w(TAG, "saldo de la wallet passkey sin leer: ${read.code} — ${read.message}")
            }
        } else {
            when (val read = horizonStream.accountSnapshot(accountId, RaizConstants.ANCHOR_USDC_ISSUER)) {
                is RaizResult.Success -> showAccount(read.data)
                is RaizResult.Error -> Unit // ya está en el registro
            }
        }
    }

    private fun showAccount(account: ClassicAccountSnapshot?) = show(
        balanceStroops = account?.fundUsdcStroops ?: 0L,
        anchorBalanceStroops = account?.anchorUsdcStroops ?: 0L,
        step = setupStep(account),
    )

    private fun show(balanceStroops: Long, anchorBalanceStroops: Long, step: AccountSetupStep) {
        _state.update { current ->
            if (current is WalletUiState.Ready) current.withAccount(balanceStroops, anchorBalanceStroops, step) else current
        }
    }

    /** Step 1: friendbot. */
    fun fundWithFriendbot() {
        runSetupAction { signer, accountId ->
            // friendbot no requiere firma; el signer lo ignoramos aquí.
            horizonStream.fundWithFriendbot(accountId)
        }
    }

    /** Step 2: activar trustline USDC. Sin wallet activa que firme, la acción no devuelve resultado. */
    fun activateUsdcTrustline() {
        runSetupAction { signer, _ ->
            signer?.let { horizonStream.enableUsdcTrustline(it) }
        }
    }

    /**
     * Step 3: pedir USDC de prueba (faucet demo, ahora vía `raiz-relayer`).
     *
     * El relayer decide server-side el método de entrega según el prefijo de
     * la dirección: `payment` clásico para G… o `sac_transfer` para C… (smart
     * account passkey, solo si ya está desplegada). La app ya no firma nada
     * como admin — solo pide el faucet, sin credenciales (el relayer es público
     * y limita con cupos del lado del servidor).
     */
    fun requestUsdcFaucet() {
        if (setupJob?.isActive == true) return
        setupJob = viewModelScope.launch {
            val accountId = walletManager.currentAccountId() ?: return@launch
            if (!relayerClient.isConfigured()) {
                _state.update { current ->
                    if (current is WalletUiState.Ready) current.copy(
                        setupInProgress = false,
                        setupError = UiText.Resource(R.string.common_relayer_missing),
                    ) else current
                }
                return@launch
            }
            // H1: idempotency-key por INTENTO. Volver a pulsar "Pedir USDC de prueba"
            // tras un error (timeout, red) reutiliza la key → el relayer devuelve el
            // mismo resultado (10 min de caché) en vez de pagar un segundo faucet.
            val ready = _state.value as? WalletUiState.Ready
            val attemptKey = ready?.let { r -> r.faucetAttemptKey?.takeIf { r.faucetAttemptFingerprint == accountId } }
                ?: RelayerClient.newIdempotencyKey()
            _state.update { current ->
                if (current is WalletUiState.Ready) {
                    current.copy(faucetAttemptKey = attemptKey, faucetAttemptFingerprint = accountId)
                } else current
            }
            beginSetupAction()

            Log.i(TAG, "Faucet vía relayer → ${accountId.abbreviated()} attempt=${attemptKey.take(8)}")
            val result = relayerClient.faucet(accountId, idempotencyKey = attemptKey)
            if (result is RaizResult.Success) {
                Log.i(
                    TAG,
                    "Faucet OK: tx=${result.data.txHash} amount=${result.data.amountStroops} " +
                        "method=${result.data.method}",
                )
                // Éxito definitivo: la key no se reutiliza más (el próximo faucet es otro intento).
                _state.update { current ->
                    if (current is WalletUiState.Ready) {
                        current.copy(faucetAttemptKey = null, faucetAttemptFingerprint = null)
                    } else current
                }
            }
            // En error se conserva faucetAttemptKey: el reintento es el mismo intento.
            finishSetupAction(result.map { Unit })
        }
    }

    /**
     * Plantilla para las acciones de onboarding que necesitan signer + accountId
     * y comparten el mismo ciclo de estado (in_progress → ok/err → re-check step).
     * La acción devuelve null cuando no hay wallet activa para firmar.
     */
    private fun runSetupAction(
        action: suspend (signer: KeyPair?, accountId: String) -> RaizResult<Unit>?,
    ) {
        if (setupJob?.isActive == true) return
        setupJob = viewModelScope.launch {
            val accountId = walletManager.currentAccountId() ?: return@launch
            val signer = walletManager.currentKeyPair()
            beginSetupAction()
            val result = action(signer, accountId)
            finishSetupAction(result)
        }
    }

    private fun beginSetupAction() {
        _state.update { current ->
            if (current is WalletUiState.Ready)
                current.copy(setupInProgress = true, setupError = null)
            else current
        }
    }

    /** Cierra una acción de onboarding; [result] null: no había wallet activa para firmar. */
    private fun finishSetupAction(result: RaizResult<Unit>?) {
        when (result) {
            is RaizResult.Success -> {
                _state.update { current ->
                    if (current is WalletUiState.Ready)
                        current.copy(setupInProgress = false, setupError = null)
                    else current
                }
                // Pequeña espera para que Horizon/Soroban procese antes del re-check.
                viewModelScope.launch {
                    kotlinx.coroutines.delay(1500L)
                    readAccount()
                }
            }
            is RaizResult.Error -> {
                Log.e(TAG, "Alta on-chain falló: ${result.code} — ${result.message}")
                failSetupAction(result.code.toUiText())
            }
            null -> {
                Log.w(TAG, "Alta on-chain sin wallet activa para firmar")
                failSetupAction(UiText.Resource(R.string.wallet_setup_error_no_wallet))
            }
        }
    }

    private fun failSetupAction(error: UiText) {
        _state.update { current ->
            if (current is WalletUiState.Ready)
                current.copy(setupInProgress = false, setupError = error)
            else current
        }
    }

    /**
     * Wallet passkey: ¿quedó un depósito a medio camino en su cuenta de depósito?
     *
     * Primero responde con lo que el teléfono ya sabe (sin red) y después lo contrasta con la
     * cuenta on-chain — una sola lectura de Horizon, y solo si esa wallet ya creó su cuenta
     * de depósito. Cubre los casos en que la pantalla Depositar no estaba delante cuando llegó
     * el dinero: el usuario salió a mitad, el proceso murió en la web del anchor o el bloqueo
     * biométrico devolvió la app a Inicio. No aplica a wallets de semilla (ahí el USDC del
     * anchor está en su propia cuenta: ver [observeAccount]).
     */
    private fun refreshDepositInTransit() {
        if (!walletManager.isPasskeyWallet()) return
        viewModelScope.launch {
            val local = withContext(Dispatchers.IO) { depositAccounts.hasPendingDeposit() }
            publishDepositInTransit(local)
            val depositAccount = withContext(Dispatchers.IO) { depositAccounts.depositAccountId() } ?: return@launch
            val snapshot = horizonStream.accountSnapshot(depositAccount, RaizConstants.ANCHOR_USDC_ISSUER)
            if (snapshot is RaizResult.Success) {
                val data = snapshot.data
                val onChain = data != null &&
                    ((data.anchorUsdcStroops ?: 0L) > 0L || (data.fundUsdcStroops ?: 0L) > 0L)
                withContext(Dispatchers.IO) {
                    depositAccounts.setInTransit(onChain)
                    publishDepositInTransit(depositAccounts.hasPendingDeposit())
                }
            }
            // Si Horizon no responde se conserva lo que ya se sabía.
        }
    }

    private fun publishDepositInTransit(inTransit: Boolean) {
        _state.update { current ->
            if (current is WalletUiState.Ready && current.depositInTransit != inTransit) {
                current.copy(depositInTransit = inTransit)
            } else current
        }
    }

    /**
     * La línea del pool (C7, Pool v2): el territorio de la credencial de residente, si la hay; si no,
     * el del último pago del diario; si no, el último territorio registrado.
     */
    private fun loadPoolLine() {
        viewModelScope.launch {
            val accountId = walletManager.currentAccountId() ?: return@launch
            val resident = withContext(Dispatchers.IO) { walletManager.residentTerritory(accountId) }
            val label = when (val r = payerOverview.poolLine(accountId, preferred = resident)) {
                is RaizResult.Success -> UiText.Resource(
                    R.string.wallet_pool_balance,
                    listOf(r.data.territoryName ?: "${r.data.territoryId.take(8)}…", UiText.Usdc(r.data.balanceStroops)),
                )
                is RaizResult.Error -> {
                    Log.e(TAG, "pool v2 falló: ${r.code} — ${r.message}")
                    UiText.Resource(R.string.wallet_pool_offline)
                }
            }
            _state.update { current ->
                if (current is WalletUiState.Ready) current.copy(poolBalanceLabel = label) else current
            }
        }
    }

    /**
     * Carga el RAÍZ Passport (C7):
     * 1. Los puntos del pagador en Rewards v2 (la ÚNICA fuente de "puntos" en la app).
     * 2. Aporte total, comercios pagados y territorios: del diario de recibos del teléfono, así que
     *    solo cuentan los pagos hechos desde este teléfono. Ni eventos por pagador ni barrios fijos.
     *
     * Si los puntos no se pueden leer, valen los que ya se veían; si no se leyeron nunca, no se enseñan: un 0 parecería un dato.
     */
    private fun loadPassport() {
        viewModelScope.launch {
            val accountId = walletManager.currentAccountId() ?: return@launch
            when (val read = payerOverview.points(accountId)) {
                // Los puntos se enseñan ya, aunque el resto se demore.
                is RaizResult.Success -> _state.update { current ->
                    if (current is WalletUiState.Ready) current.copy(wallet = current.wallet.copy(points = read.data)) else current
                }
                is RaizResult.Error -> Log.w(TAG, "puntos v2 en passport: ${read.code} — ${read.message}")
            }
            val stats = payerOverview.passport(accountId)
            Log.i(TAG, "Passport: aporte=${stats.contributionStroops} stroops · comercios=${stats.merchantsPaid} · territorios=${stats.territories.size}")
            _state.update { current ->
                if (current is WalletUiState.Ready) current.withPassport(accountId, stats) else current
            }
        }
    }

    /**
     * Recarga todos los datos: passport (puntos + stats), pool del territorio y saldo USDC.
     * Llamado desde ON_RESUME y desde el loop de auto-refresco periódico.
     */
    fun refresh() {
        loadPassport()
        loadPoolLine()
        viewModelScope.launch { readAccount() }
        // Passkey: ¿sigue habiendo un depósito a medio camino en la cuenta de depósito?
        refreshDepositInTransit()
    }

    private companion object {
        const val TAG = "RAIZ"
        /** Intervalo del loop de auto-refresco periódico (20 s). */
        const val AUTO_REFRESH_INTERVAL_MS = 20_000L
    }
}
