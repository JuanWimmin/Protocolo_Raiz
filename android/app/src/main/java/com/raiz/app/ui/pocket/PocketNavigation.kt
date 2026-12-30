package com.raiz.app.ui.pocket

import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.raiz.app.Routes
import com.raiz.app.data.pocket.SentEnvelope
import com.raiz.app.ui.session.backToHome
import com.raiz.app.ui.session.leaveScreen
import com.raiz.app.ui.session.openScreen

/** Las pantallas del pago sin señal de quien paga, y lo que conviene saber, que también se abre desde Mis cobros y desde Perfil. */
internal fun NavGraphBuilder.pocketScreens(nav: NavController) {
    composable(Routes.POCKET) {
        PocketScreen(
            onPay = { payOffline(nav) },
            onShow = { showEnvelope(nav, it) },
            onRisks = { nav.openScreen(Routes.RISKS) },
            onHome = { nav.backToHome() },
        )
    }
    composable(Routes.POCKET_PAY_ROUTE, offlinePayArguments) {
        OfflinePayScreen(onSigned = { showEnvelope(nav, it) }, onPocket = { openPocket(nav) })
    }
    composable(Routes.ENVELOPE_ROUTE, envelopeArguments) {
        EnvelopeQrScreen(onDone = { openPocket(nav) })
    }
    composable(Routes.RISKS) { entry -> RisksScreen(onBack = { nav.leaveScreen(entry) }) }
    composable(Routes.COLLECT_RISKS) { entry -> RisksScreen(onBack = { nav.leaveScreen(entry) }, collecting = true) }
}

/** Lo que lee [OfflinePayViewModel] de su ruta. Los dos se pueden callar: se eligen en la pantalla. */
internal val offlinePayArguments = listOf(
    navArgument(OfflinePayViewModel.ARG_MERCHANT) {
        type = NavType.StringType
        nullable = true
        defaultValue = null
    },
    navArgument(OfflinePayViewModel.ARG_AMOUNT) {
        type = NavType.LongType
        defaultValue = 0L
    },
)

/** Lo que lee [EnvelopeViewModel] de la suya. */
internal val envelopeArguments = listOf(
    navArgument(EnvelopeViewModel.ARG_POCKET) { type = NavType.StringType },
    navArgument(EnvelopeViewModel.ARG_INDEX) { type = NavType.IntType },
)

/** Mis sobres, sobre Inicio: lo que hubiera encima ya se hizo. */
internal fun openPocket(nav: NavController) = nav.navigate(Routes.POCKET) { popUpTo(Routes.WALLET) }

/**
 * Pagar sin señal: a quien se elija allí, o a [merchant], con el monto que haya fijado. Con dos toques seguidos se abre una vez:
 * debajo quedaría otro formulario, y volver atrás tras firmar ofrecería pagar de nuevo.
 */
internal fun payOffline(nav: NavController, merchant: String? = null, amount: Long? = null) {
    val fixed = merchant?.let { "?${OfflinePayViewModel.ARG_MERCHANT}=$it&${OfflinePayViewModel.ARG_AMOUNT}=${amount ?: 0}" }.orEmpty()
    nav.navigate(Routes.POCKET_PAY + fixed) { launchSingleTop = true }
}

/** El QR de un pago. Si se acaba de firmar, ocupa el sitio de su formulario: volver atrás no puede ofrecer pagar otra vez. */
internal fun showEnvelope(nav: NavController, payment: SentEnvelope) =
    nav.navigate("${Routes.ENVELOPE}/${payment.pocketId}/${payment.envelope.keyIndex}") {
        launchSingleTop = true
        nav.currentDestination?.takeIf { it.route.orEmpty().startsWith(Routes.POCKET_PAY) }?.let { popUpTo(it.id) { inclusive = true } }
    }
