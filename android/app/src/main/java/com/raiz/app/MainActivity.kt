package com.raiz.app

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Eco
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.raiz.app.ui.theme.RaizBlack
import com.raiz.app.ui.theme.RaizWhite
import com.raiz.app.ui.theme.RaizYellow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.raiz.app.data.model.UserRole
import com.raiz.app.data.network.ConnectivityMonitor
import com.raiz.app.data.pocket.PocketSync
import com.raiz.app.data.security.AppLock
import com.raiz.app.data.stellar.PasskeyWalletManager
import com.raiz.app.data.stellar.WalletManager
import com.raiz.app.ui.become_merchant.BecomeMerchantScreen
import com.raiz.app.ui.become_resident.BecomeResidentScreen
import com.raiz.app.ui.cobros.CobrosScreen
import com.raiz.app.ui.cobros.PromiseViewModel
import com.raiz.app.ui.cobros.ReceiveEnvelopeViewModel
import com.raiz.app.ui.cobros.collectScreens
import com.raiz.app.ui.cobros.receiveEnvelope
import com.raiz.app.ui.cobros.showPromise
import com.raiz.app.ui.cobros.showPromises
import com.raiz.app.ui.components.RaizDestination
import com.raiz.app.ui.dashboard.DashboardScreen
import com.raiz.app.ui.deposit.DepositScreen
import com.raiz.app.ui.governance.CreateProposalScreen
import com.raiz.app.ui.governance.ProposalsScreen
import com.raiz.app.ui.invite.RedeemInviteScreen
import com.raiz.app.ui.map.BarrioMapScreen
import com.raiz.app.ui.pay.PayScreen
import com.raiz.app.ui.pocket.EnvelopeViewModel
import com.raiz.app.ui.pocket.OfflinePayViewModel
import com.raiz.app.ui.pocket.payOffline
import com.raiz.app.ui.pocket.pocketScreens
import com.raiz.app.ui.profile.ProfileScreen
import com.raiz.app.ui.rewards.RewardsScreen
import com.raiz.app.ui.security.LockGate
import com.raiz.app.ui.security.LockState
import com.raiz.app.ui.session.SessionRole
import com.raiz.app.ui.session.backToHome
import com.raiz.app.ui.session.closeSession
import com.raiz.app.ui.session.leaveScreen
import com.raiz.app.ui.session.openNewTab
import com.raiz.app.ui.session.openScreen
import com.raiz.app.ui.session.openTab
import com.raiz.app.ui.theme.RaizTheme
import com.raiz.app.ui.treasury.YieldScreen
import com.raiz.app.ui.wallet.WalletScreen
import com.raiz.app.ui.welcome.ChooseRoleScreen
import com.raiz.app.ui.welcome.CreatePasskeyWalletScreen
import com.raiz.app.ui.welcome.CreateWalletScreen
import com.raiz.app.ui.welcome.CrearCuentaScreen
import com.raiz.app.ui.welcome.IniciarSesionScreen
import com.raiz.app.ui.welcome.ImportWalletScreen
import com.raiz.app.ui.welcome.WelcomeScreen
import com.raiz.app.data.model.RoleContext
import com.raiz.app.data.stellar.RoleResolver
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * Única Activity de RAÍZ.
 *
 * Responsabilidades:
 *   - Inicializar el estado de bloqueo biométrico (AppLock).
 *   - Resolver el rol preferido persistido en WalletManager para arrancar
 *     con la nav correcta en reaperturas.
 *   - Pasar lambdas de WalletManager a RaizApp (setPreferredRole, logout…)
 *     sin exponer el objeto completo al composable.
 *   - Poner al día el pago sin señal cada vez que la hay (PocketSync).
 */
@AndroidEntryPoint
class MainActivity : FragmentActivity() {

    @Inject lateinit var walletManager: WalletManager
    @Inject lateinit var passkeyManager: PasskeyWalletManager
    @Inject lateinit var appLock: AppLock
    @Inject lateinit var roleResolver: RoleResolver
    @Inject lateinit var pocketSync: PocketSync
    @Inject lateinit var connectivity: ConnectivityMonitor

    private val lock: LockState by viewModels()

    /** true = mostrar la intro de arranque (se auto-descarta ~1.2 s después). */
    private var showIntro by mutableStateOf(true)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        lock.start(locks())
        // Girar el teléfono no es arrancar.
        showIntro = savedInstanceState == null
        // El pago sin señal: mientras la app está a la vista, también bloqueada. No enseña nada. Si la wallet es de frase y del
        // comercio, firma el cobro y paga su comisión, pero el dinero solo puede ir a ese comercio.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                // Comprueba firmas: no va en el hilo de la pantalla.
                withContext(Dispatchers.Default) { pocketSync.follow(connectivity.online) }
            }
        }
        setContent {
            RaizTheme {
                Box(modifier = Modifier.fillMaxSize()) {

                    LockGate(
                        opened = lock.opened,
                        locked = lock.locked,
                        onUnlock = ::requestUnlock,
                        onLeave = { moveTaskToBack(true) },
                    ) {
                        RaizApp(
                            initiallyHasWallet = walletManager.hasUsableWallet(),
                            // Rol persistido en reaperturas (null → default TOURIST).
                            initialRole = if (walletManager.hasUsableWallet()) {
                                walletManager.preferredRole() ?: UserRole.TOURIST
                            } else {
                                UserRole.TOURIST
                            },
                            onSetPreferredRole = { role -> walletManager.setPreferredRole(role) },
                            // El rol de la wallet activa en la red, con RoleResolver (Hilt singleton).
                            readRole = { walletManager.currentAccountId()?.let { roleResolver.resolve(it) } },
                            onLogout = { walletManager.logout() },
                            passkeyEnabled = passkeyManager.isAvailable,
                        )
                    }

                    // Intro de arranque: overlay encima de RaizApp, nunca con el bloqueo puesto.
                    // El contenido (SplashIntro) maneja su propio fade-in y scale-in;
                    // el AnimatedVisibility maneja el fade-out al descartarse.
                    AnimatedVisibility(
                        visible = showIntro && !lock.locked,
                        enter = EnterTransition.None,
                        exit = fadeOut(animationSpec = tween(durationMillis = 300)),
                    ) {
                        SplashIntro()
                    }

                    // Temporizador del intro: descarta después de 1.2 s (solo fuera del lock)
                    if (!lock.locked) {
                        LaunchedEffect(Unit) {
                            delay(1_200L)
                            showIntro = false
                        }
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        lock.arrive(locks())
    }

    override fun onStop() {
        super.onStop()
        lock.leave(locks(), turning = isChangingConfigurations)
    }

    /** El bloqueo está activado y hay una wallet que proteger. */
    private fun locks(): Boolean = appLock.isActive() && walletManager.hasUsableWallet()

    private fun requestUnlock() {
        val executor = ContextCompat.getMainExecutor(this)
        val prompt = BiometricPrompt(
            this,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    showIntro = false  // No mostrar la intro después de un desbloqueo
                    lock.unlock()
                }
                // En error/cancelación queda bloqueado; el botón de LockScreen reintenta.
            },
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(getString(R.string.main_activity_unlock_title))
            .setSubtitle(getString(R.string.main_activity_unlock_subtitle))
            .setAllowedAuthenticators(BIOMETRIC_STRONG or DEVICE_CREDENTIAL)
            .build()
        prompt.authenticate(info)
    }
}

/**
 * Composable raíz de la app.
 *
 * El rol de la sesión ([SessionRole]) es uno para todas las pantallas del
 * NavHost: un cambio (registro como comerciante) llega a toda la nav inferior.
 *
 * @param initialRole Rol persistido leído en MainActivity al arrancar.
 * @param onSetPreferredRole Lambda que persiste el rol en WalletManager.
 * @param readRole Lambda que lee en la red el rol de la wallet activa; `null` sin wallet.
 */
@Composable
private fun RaizApp(
    initiallyHasWallet: Boolean,
    initialRole: UserRole = UserRole.TOURIST,
    onSetPreferredRole: (UserRole) -> Unit = {},
    readRole: suspend () -> RoleContext? = { null },
    onLogout: () -> Unit = {},
    passkeyEnabled: Boolean = false,
) {
    val nav = rememberNavController()
    val scope = rememberCoroutineScope()

    /** Si hay wallet guardada, la app arranca en la home. */
    var hasWallet by remember { mutableStateOf(initiallyHasWallet) }

    /** Rol activo, que controla qué tabs muestra el bottom nav en TODAS las pantallas. */
    val sessionRole = remember { SessionRole(initialRole, save = onSetPreferredRole, read = readRole) }
    val currentRole = sessionRole.current

    // Quien entró sin red figura como pagador aunque sea comercio o residente: se pregunta hasta saberlo.
    LaunchedEffect(hasWallet) { if (hasWallet) sessionRole.confirm() }

    /**
     * true mientras navigateAfterLogin está consultando el rol on-chain.
     * Un overlay de loading cubre la pantalla en ese intervalo (~1-3 s).
     */
    var resolvingRoleAfterLogin by remember { mutableStateOf(false) }

    fun goTo(route: String) = nav.openTab(route)

    /**
     * Navega tras un login exitoso (passkey sign-in o importar semilla).
     *
     * Resuelve el rol del usuario CONSULTANDO LA BLOCKCHAIN con [RoleResolver]:
     *   - Residente si tiene su credencial en Governance.
     *   - Comerciante si está registrado en Pool.
     *   - Turista por defecto. Si la red no contestó, se sigue preguntando ([SessionRole.confirm]).
     *
     * Siempre navega a [Routes.WALLET] — NUNCA a [Routes.CHOOSE_ROLE].
     * CHOOSE_ROLE queda exclusivamente para el REGISTRO de cuenta nueva
     * (flujos CREATE_WALLET / CREATE_PASSKEY_WALLET / IMPORT_WALLET).
     */
    fun navigateAfterLogin() {
        resolvingRoleAfterLogin = true
        scope.launch {
            sessionRole.load()
            hasWallet = true
            nav.openScreen(Routes.WALLET) {
                popUpTo(Routes.WELCOME) { inclusive = true }
            }
            resolvingRoleAfterLogin = false
        }
    }

    // startDestination FIJO: se computa UNA sola vez desde initiallyHasWallet.
    // Si se recalculara con `hasWallet` (mutable), al crear una wallet el flag
    // pasa a true → el grafo del NavHost se reconstruye con start=WALLET y
    // RESETEA la navegación a Inicio, saltándose ChooseRoleScreen. Por eso lo
    // fijamos con remember y navegamos siempre de forma explícita con nav.openScreen.
    val start = remember { if (initiallyHasWallet) Routes.WALLET else Routes.WELCOME }

    // Envuelve el NavHost en un Box para poder superponer el loading overlay
    // sin interferir con el árbol de navegación.
    Box(modifier = Modifier.fillMaxSize()) {
    NavHost(navController = nav, startDestination = start) {

        // ── Welcome flow ──────────────────────────────────────────────────

        composable(Routes.WELCOME) {
            WelcomeScreen(
                onSignIn = { nav.openScreen(Routes.LOGIN) },
                onCreateAccount = { nav.openScreen(Routes.REGISTER) },
                onSeeDashboard = { nav.openScreen(Routes.DASHBOARD) },
            )
        }

        // ── Flujo REGISTRO (cuenta nueva) ─────────────────────────────────

        composable(Routes.REGISTER) { entry ->
            // Usuario elige entre passkey o frase semilla para crear su cuenta.
            CrearCuentaScreen(
                passkeyEnabled = passkeyEnabled,
                onBack = { nav.leaveScreen(entry) },
                onPasskey = { nav.openScreen(Routes.CREATE_PASSKEY_WALLET) },
                onSeedPhrase = { nav.openScreen(Routes.CREATE_WALLET) },
            )
        }

        // ── Flujo LOGIN (cuenta existente) ────────────────────────────────

        composable(Routes.LOGIN) { entry ->
            // Usuario ya tiene cuenta: passkey (si disponible) o importar semilla.
            IniciarSesionScreen(
                passkeyEnabled = passkeyEnabled,
                onBack = { nav.leaveScreen(entry) },
                // Login exitoso: resuelve el rol on-chain y navega a WALLET.
                onWalletReady = { navigateAfterLogin() },
                onImportSeed = { nav.openScreen(Routes.IMPORT_WALLET_LOGIN) },
                // Passkey no encontrada: lleva al flujo de REGISTRO (cuenta nueva).
                onNoAccount = { nav.openScreen(Routes.REGISTER) },
            )
        }

        composable(Routes.IMPORT_WALLET_LOGIN) { entry ->
            // Importar semilla en contexto de LOGIN: comportamiento igual que LOGIN passkey.
            ImportWalletScreen(
                onBack = { nav.leaveScreen(entry) },
                onWalletReady = { navigateAfterLogin() },
            )
        }

        composable(Routes.CREATE_PASSKEY_WALLET) { entry ->
            CreatePasskeyWalletScreen(
                onBack = { nav.leaveScreen(entry) },
                onWalletReady = {
                    hasWallet = true
                    nav.openScreen(Routes.CHOOSE_ROLE) {
                        popUpTo(Routes.WELCOME) { inclusive = true }
                    }
                },
            )
        }
        composable(Routes.CREATE_WALLET) { entry ->
            CreateWalletScreen(
                onBack = { nav.leaveScreen(entry) },
                onWalletReady = {
                    hasWallet = true
                    nav.openScreen(Routes.CHOOSE_ROLE) {
                        popUpTo(Routes.WELCOME) { inclusive = true }
                    }
                },
            )
        }
        composable(Routes.IMPORT_WALLET) { entry ->
            ImportWalletScreen(
                onBack = { nav.leaveScreen(entry) },
                onWalletReady = {
                    hasWallet = true
                    nav.openScreen(Routes.CHOOSE_ROLE) {
                        popUpTo(Routes.WELCOME) { inclusive = true }
                    }
                },
            )
        }

        /**
         * Selección de rol en el onboarding.
         *
         *   Turista   → persiste TOURIST → entra directo en la app.
         *   Residente → navega a BECOME_RESIDENT, que cuenta cómo se obtiene la
         *               credencial; ahí se persiste RESIDENT y entra a la app.
         *               La credencial se emite al canjear el código de
         *               invitación desde Propuestas (REDEEM_INVITE).
         *   Comerciante → navega a BECOME_MERCHANT_ONBOARDING; la app SOLO
         *                 persiste MERCHANT y entra si el registro on-chain
         *                 termina con éxito. Si el usuario cancela vuelve aquí.
         */
        composable(Routes.CHOOSE_ROLE) {
            ChooseRoleScreen(
                onTourist = {
                    sessionRole.choose(UserRole.TOURIST)
                    nav.openScreen(Routes.WALLET) {
                        popUpTo(Routes.CHOOSE_ROLE) { inclusive = true }
                    }
                },
                onMerchant = {
                    // Navega a BecomeMerchant sin sacar ChooseRole del backstack —
                    // si el usuario cancela/retrocede, vuelve aquí.
                    nav.openScreen(Routes.BECOME_MERCHANT_ONBOARDING)
                },
                onResident = {
                    // Navega a la pantalla de residente sin sacar ChooseRole
                    // del backstack — si cancela, vuelve aquí.
                    nav.openScreen(Routes.BECOME_RESIDENT)
                },
            )
        }

        // Onboarding de residente: persiste RESIDENT y entra a la app. El
        // territorio sale de la invitación: la credencial se obtiene después,
        // canjeando el código desde Propuestas (REDEEM_INVITE).
        composable(Routes.BECOME_RESIDENT) { entry ->
            BecomeResidentScreen(
                onBack = { nav.leaveScreen(entry) },
                onConfirm = {
                    sessionRole.choose(UserRole.RESIDENT)
                    nav.openScreen(Routes.WALLET) {
                        // CHOOSE_ROLE es la raíz del onboarding presente en el
                        // backstack (WELCOME ya fue removido al entrar aquí), así
                        // que pop inclusive deja un backstack limpio en [WALLET].
                        popUpTo(Routes.CHOOSE_ROLE) { inclusive = true }
                    }
                },
            )
        }

        // ── App principal ─────────────────────────────────────────────────

        composable(Routes.WALLET) {
            WalletScreen(
                // Flujo legacy: QR con solo la dirección G... (cobro abierto)
                onPayMerchant = { merchantAddress ->
                    nav.openScreen("${Routes.PAY_PREFIX}/$merchantAddress")
                },
                // Flujo orden de cobro: QR generado por CobrosScreen con monto fijo
                onPayMerchantConMonto = { merchantAddress, amountStroops ->
                    nav.openScreen("${Routes.PAY_PREFIX}/$merchantAddress?amount=$amountStroops")
                },
                onNavigateProfile   = { goTo(Routes.PROFILE) },
                onNavigateRewards   = { goTo(Routes.REWARDS) },
                onNavigateMap       = { goTo(Routes.MAP) },
                onNavigateDashboard = { nav.openScreen(Routes.DASHBOARD) },
                onNavigateProposals = { goTo(Routes.PROPOSALS) },
                onNavigateCobros    = { goTo(Routes.COBROS) },
                onNavigateDeposit   = { nav.openScreen(Routes.DEPOSIT) },
                onNavigatePocket    = { nav.openScreen(Routes.POCKET) },
                onPayOffline        = { merchantAddress, amountStroops -> payOffline(nav, merchantAddress, amountStroops) },
                onEnvelope          = { receiveEnvelope(nav, it) },
                currentRole = currentRole,
            )
        }
        pocketScreens(nav)
        composable(Routes.DEPOSIT) { entry ->
            DepositScreen(onBack = { nav.leaveScreen(entry) })
        }
        // Ruta PAY: merchant_address obligatorio, amount_stroops opcional.
        // Si amount_stroops > 0 llega desde un QR de orden de cobro.
        // Si viene sin ?amount=... el navArgument usa defaultValue 0L (cobro abierto).
        composable(
            route = "${Routes.PAY_PREFIX}/{merchant_address}?amount={amount_stroops}",
            arguments = listOf(
                navArgument("merchant_address") { type = NavType.StringType },
                navArgument("amount_stroops") {
                    type = NavType.LongType
                    defaultValue = 0L
                },
            ),
        ) { entry ->
            PayScreen(
                onDone = { nav.leaveScreen(entry) },
                onHome = { nav.backToHome() },
                // Sin señal no se pudo ni empezar: se paga a ese mismo comercio con un sobre.
                onPayOffline = {
                    nav.leaveScreen(entry)
                    payOffline(nav, entry.arguments?.getString("merchant_address"), entry.arguments?.getLong("amount_stroops"))
                },
            )
        }
        composable(Routes.PROFILE) {
            ProfileScreen(
                onRisks             = { nav.openScreen(Routes.RISKS) },
                onNavigateHome      = { goTo(Routes.WALLET) },
                onNavigateRewards   = { goTo(Routes.REWARDS) },
                onNavigateMap       = { goTo(Routes.MAP) },
                onNavigateProposals = { goTo(Routes.PROPOSALS) },
                onNavigateCobros    = { goTo(Routes.COBROS) },
                onBecomeMerchant    = { nav.openScreen(Routes.BECOME_MERCHANT) },
                onRedeemInvite      = { nav.openScreen(Routes.REDEEM_INVITE) },
                // Aviso de "depósito en camino" antes de cerrar sesión → terminarlo en Depositar.
                onNavigateDeposit   = { nav.openScreen(Routes.DEPOSIT) },
                onLogout = {
                    onLogout()
                    hasWallet = false
                    sessionRole.forget()
                    nav.closeSession()
                },
                currentRole = currentRole,
            )
        }

        // BecomeMerchant desde Perfil (mid-session).
        // onSuccess solo actualiza el rol; no navega fuera de Perfil.
        composable(Routes.BECOME_MERCHANT) { entry ->
            BecomeMerchantScreen(
                onBack = { nav.leaveScreen(entry) },
                onSuccess = {
                    sessionRole.choose(UserRole.MERCHANT)
                    nav.leaveScreen(entry)
                },
            )
        }

        // BecomeMerchant desde el onboarding (ChooseRole).
        // onSuccess persiste el rol y lleva directo a la app.
        // onBack vuelve a ChooseRole (ChooseRole sigue en el backstack).
        composable(Routes.BECOME_MERCHANT_ONBOARDING) { entry ->
            BecomeMerchantScreen(
                onBack = { nav.leaveScreen(entry) },
                onSuccess = {
                    sessionRole.choose(UserRole.MERCHANT)
                    nav.openScreen(Routes.WALLET) {
                        popUpTo(Routes.CHOOSE_ROLE) { inclusive = true }
                    }
                },
            )
        }

        composable(Routes.REWARDS) {
            RewardsScreen(
                onNavigateHome      = { goTo(Routes.WALLET) },
                onNavigateProfile   = { goTo(Routes.PROFILE) },
                onNavigateMap       = { goTo(Routes.MAP) },
                onNavigateProposals = { goTo(Routes.PROPOSALS) },
                onNavigateCobros    = { goTo(Routes.COBROS) },
                currentRole = currentRole,
            )
        }
        composable(Routes.MAP) {
            BarrioMapScreen(
                onPayMerchant = { merchantAddress ->
                    nav.openScreen("${Routes.PAY_PREFIX}/$merchantAddress")
                },
                onNavigateHome      = { goTo(Routes.WALLET) },
                onNavigateProfile   = { goTo(Routes.PROFILE) },
                onNavigateRewards   = { goTo(Routes.REWARDS) },
                onNavigateProposals = { goTo(Routes.PROPOSALS) },
                onNavigateCobros    = { goTo(Routes.COBROS) },
                currentRole = currentRole,
            )
        }

        // Propuestas — rol RESIDENT
        composable(Routes.PROPOSALS) {
            ProposalsScreen(
                onNavigateHome    = { goTo(Routes.WALLET) },
                onNavigateMap     = { goTo(Routes.MAP) },
                onNavigateProfile = { goTo(Routes.PROFILE) },
                onCreateProposal  = { nav.openScreen(Routes.CREATE_PROPOSAL) },
                onRedeemInvite    = { nav.openScreen(Routes.REDEEM_INVITE) },
                currentRole = currentRole,
            )
        }
        // Canje del código de invitación, desde el aviso de Propuestas o desde
        // Perfil. Con el canje hecho la persona ya es residente: se guarda el rol
        // y se abre una Propuestas nueva (la de antes, si la había, aún cree que
        // no lo es).
        composable(Routes.REDEEM_INVITE) { entry ->
            RedeemInviteScreen(
                onBack = { nav.leaveScreen(entry) },
                onDone = {
                    sessionRole.choose(UserRole.RESIDENT)
                    nav.openNewTab(Routes.PROPOSALS)
                },
            )
        }
        composable(Routes.CREATE_PROPOSAL) { entry ->
            CreateProposalScreen(
                onBack    = { nav.leaveScreen(entry) },
                onSuccess = {
                    // Vuelve a la lista de propuestas.
                    nav.leaveScreen(entry)
                },
            )
        }

        // Cobros — rol MERCHANT
        composable(Routes.COBROS) {
            CobrosScreen(
                onRisks           = { nav.openScreen(Routes.COLLECT_RISKS) },
                onNavigateHome    = { goTo(Routes.WALLET) },
                onNavigateMap     = { goTo(Routes.MAP) },
                onNavigateProfile = { goTo(Routes.PROFILE) },
                onScanned         = { text, amountStroops -> receiveEnvelope(nav, text, amountStroops) },
                onPromise         = { showPromise(nav, it) },
                onPromises        = { showPromises(nav) },
                currentRole = currentRole,
            )
        }
        collectScreens(nav, role = { currentRole }) { tab ->
            when (tab) {
                RaizDestination.Home      -> goTo(Routes.WALLET)
                RaizDestination.Map       -> goTo(Routes.MAP)
                RaizDestination.Rewards   -> goTo(Routes.REWARDS)
                RaizDestination.Proposals -> goTo(Routes.PROPOSALS)
                RaizDestination.Cobros    -> goTo(Routes.COBROS)
                RaizDestination.Profile   -> goTo(Routes.PROFILE)
            }
        }

        // Dashboard de transparencia — accesible sin login
        composable(Routes.DASHBOARD) { entry ->
            DashboardScreen(
                onBack       = { nav.leaveScreen(entry) },
                onOpenYield  = { nav.openScreen(Routes.YIELD) },
            )
        }
        composable(Routes.YIELD) { entry ->
            YieldScreen(onBack = { nav.leaveScreen(entry) })
        }
    } // fin NavHost

    // Overlay de loading mientras se resuelve el rol on-chain tras login.
    // Cubre la pantalla de login por ~1-3 s hasta que RoleResolver devuelve el rol.
    if (resolvingRoleAfterLogin) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CircularProgressIndicator(color = RaizYellow)
                Text(
                    text = stringResource(R.string.main_activity_role_verifying),
                    style = MaterialTheme.typography.bodyMedium,
                    color = RaizBlack.copy(alpha = 0.6f),
                )
            }
        }
    }
    } // fin Box(fillMaxSize) que envuelve NavHost + overlay
} // fin RaizApp

/**
 * Pantalla de intro de arranque (~1.2 s + 300 ms de fade-out).
 *
 * El [AnimatedVisibility] padre (en MainActivity.setContent) gestiona el fade-out.
 * Este composable gestiona el fade-in + scale-in del contenido logo/tagline.
 *
 * Diseño:
 *   - Fondo negro [RaizBlack] — contraste máximo con el ícono amarillo.
 *   - Ícono hoja [Icons.Outlined.Eco] en [RaizYellow] (64 dp).
 *   - Texto "RAÍZ" en displayLarge + letter spacing amplio, color [RaizYellow].
 *   - Tagline "Tu paga, el barrio crece" en blanco suave.
 *   - Todo el bloque escala de 0.75→1.0 con spring y aparece con fadeIn (400 ms).
 */
@Composable
private fun SplashIntro() {
    // Dispara la animación de entrada en el primer frame
    var logoVisible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { logoVisible = true }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(RaizBlack),
        contentAlignment = Alignment.Center,
    ) {
        AnimatedVisibility(
            visible = logoVisible,
            enter = fadeIn(animationSpec = tween(durationMillis = 400)) +
                scaleIn(
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioMediumBouncy,
                        stiffness = Spring.StiffnessLow,
                    ),
                    initialScale = 0.75f,
                ),
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Eco,
                    contentDescription = null,
                    tint = RaizYellow,
                    modifier = Modifier.size(64.dp),
                )
                Text(
                    text = stringResource(R.string.app_name),
                    style = MaterialTheme.typography.displayLarge.copy(
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 6.sp,
                    ),
                    color = RaizYellow,
                )
                Text(
                    text = stringResource(R.string.main_activity_splash_tagline),
                    style = MaterialTheme.typography.bodyMedium,
                    color = RaizWhite.copy(alpha = 0.75f),
                )
            }
        }
    }
}

/** Rutas de navegación de la app. */
internal object Routes {
    // Welcome flow — entrada
    const val WELCOME                    = "welcome"
    // Registro (cuenta nueva): usuario elige método de protección
    const val REGISTER                   = "welcome/register"
    // Login (cuenta existente): passkey o importar semilla
    const val LOGIN                      = "welcome/login"
    // Sub-rutas de registro
    const val CREATE_WALLET              = "welcome/create"
    const val CREATE_PASSKEY_WALLET      = "welcome/passkey"
    // Sub-rutas compartidas
    const val IMPORT_WALLET              = "welcome/import"
    // Variante de importar semilla para el flujo login (no fuerza ChooseRole si hay rol guardado)
    const val IMPORT_WALLET_LOGIN        = "welcome/import/login"
    const val CHOOSE_ROLE                = "welcome/role"

    // App principal
    const val WALLET                     = "wallet"
    const val PAY_PREFIX                 = "pay"
    const val PROFILE                    = "profile"
    const val REWARDS                    = "rewards"
    const val MAP                        = "map"
    const val DASHBOARD                  = "dashboard"
    const val YIELD                      = "yield"
    const val DEPOSIT                    = "deposit"

    // Pago sin señal: el bolsillo con sus sobres, pagar, y el QR de un pago
    const val POCKET                     = "pocket"
    const val POCKET_PAY                 = "pocket/pay"
    const val POCKET_PAY_ROUTE           = "$POCKET_PAY?${OfflinePayViewModel.ARG_MERCHANT}={${OfflinePayViewModel.ARG_MERCHANT}}" +
        "&${OfflinePayViewModel.ARG_AMOUNT}={${OfflinePayViewModel.ARG_AMOUNT}}"
    const val ENVELOPE                   = "envelope"
    const val ENVELOPE_ROUTE             = "$ENVELOPE/{${EnvelopeViewModel.ARG_POCKET}}/{${EnvelopeViewModel.ARG_INDEX}}"

    // Lo que conviene saber del pago sin señal. Desde Cobros, lo de quien cobra va primero
    const val RISKS                      = "risks"
    const val COLLECT_RISKS              = "cobros/risks"

    // Registrar comerciante — dos rutas por contexto de origen
    const val BECOME_MERCHANT            = "become_merchant"
    const val BECOME_MERCHANT_ONBOARDING = "become_merchant_onboarding"

    // Onboarding de residente
    const val BECOME_RESIDENT            = "become_resident"

    // Pantallas de rol
    const val PROPOSALS                  = "proposals"
    const val CREATE_PROPOSAL            = "proposals/create"
    // Canje del código de invitación (credencial de residente)
    const val REDEEM_INVITE              = "proposals/redeem_invite"
    const val COBROS                     = "cobros"

    // Pago sin señal de quien cobra: lo recién escaneado, los que faltan por cobrar y cómo va cada uno
    const val RECEIVE                    = "cobros/receive"
    const val RECEIVE_ROUTE              = "$RECEIVE?${ReceiveEnvelopeViewModel.ARG_ENVELOPE}={${ReceiveEnvelopeViewModel.ARG_ENVELOPE}}" +
        "&${ReceiveEnvelopeViewModel.ARG_AMOUNT}={${ReceiveEnvelopeViewModel.ARG_AMOUNT}}"
    const val PROMISES                   = "cobros/promises"
    const val PROMISE                    = "cobros/promise"
    const val PROMISE_ROUTE              = "$PROMISE/{${PromiseViewModel.ARG_POCKET}}/{${PromiseViewModel.ARG_INDEX}}"
}
