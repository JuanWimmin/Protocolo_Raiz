package com.raiz.app.ui.cobros

import android.net.Uri
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.raiz.app.Routes
import com.raiz.app.data.model.UserRole
import com.raiz.app.data.pocket.ReceivedEnvelope
import com.raiz.app.ui.components.RaizDestination
import com.raiz.app.ui.session.backToHome
import com.raiz.app.ui.session.openTab

/** Las pantallas del pago sin señal de quien cobra. [role] da las pestañas, y [onTab] cambia de una a otra. */
internal fun NavGraphBuilder.collectScreens(nav: NavController, role: () -> UserRole, onTab: (RaizDestination) -> Unit) {
    composable(Routes.RECEIVE_ROUTE, receiveArguments) {
        ReceiveEnvelopeScreen(onPromise = { showPromise(nav, it) }, onClose = { closeReceived(nav) })
    }
    composable(Routes.PROMISES) {
        EnvelopeListScreen(
            onPromise = { showPromise(nav, it) },
            onTab = { tabFromPromises(nav, role(), it, onTab) },
            role = role(),
        )
    }
    composable(Routes.PROMISE_ROUTE, promiseArguments) {
        PromiseScreen(onDone = { backToCobros(nav, role()) }, role = role())
    }
}

/** Lo que lee [ReceiveEnvelopeViewModel] de su ruta. */
internal val receiveArguments = listOf(
    navArgument(ReceiveEnvelopeViewModel.ARG_ENVELOPE) {
        type = NavType.StringType
        defaultValue = ""
    },
    navArgument(ReceiveEnvelopeViewModel.ARG_AMOUNT) {
        type = NavType.LongType
        defaultValue = 0L
    },
)

/** Lo que lee [PromiseViewModel] de la suya. */
internal val promiseArguments = listOf(
    navArgument(PromiseViewModel.ARG_POCKET) { type = NavType.StringType },
    navArgument(PromiseViewModel.ARG_INDEX) { type = NavType.IntType },
)

/** Lo que leyó la cámara, sea lo que sea. [amount] es lo que se había puesto en Cobros, o 0. */
internal fun receiveEnvelope(nav: NavController, text: String, amount: Long = 0) = nav.navigate(
    "${Routes.RECEIVE}?${ReceiveEnvelopeViewModel.ARG_ENVELOPE}=${Uri.encode(text)}&${ReceiveEnvelopeViewModel.ARG_AMOUNT}=$amount",
)

/** Deja lo escaneado, y nada más: con dos toques seguidos no se va también de la pantalla de antes. */
internal fun closeReceived(nav: NavController) = nav.popBackStack(Routes.RECEIVE_ROUTE, inclusive = true)

/** Todos los pagos aceptados. Con dos toques seguidos se abre una vez, igual que [showPromise]. */
internal fun showPromises(nav: NavController) = nav.navigate(Routes.PROMISES) { launchSingleTop = true }

/** Cambia de pestaña desde la lista. A Cobros se vuelve: guardarla con la lista encima y volver a abrirla dejaría todo igual. */
internal fun tabFromPromises(nav: NavController, role: UserRole, tab: RaizDestination, onTab: (RaizDestination) -> Unit) =
    if (tab == RaizDestination.Cobros) backToCobros(nav, role) else onTab(tab)

/** Cómo va un pago. Si se acaba de aceptar, ocupa el sitio de lo escaneado: volver atrás no puede ofrecer aceptarlo otra vez. */
internal fun showPromise(nav: NavController, envelope: ReceivedEnvelope) =
    nav.navigate("${Routes.PROMISE}/${envelope.container.pocketId}/${envelope.container.envelope.keyIndex}") {
        launchSingleTop = true
        nav.currentDestination?.takeIf { it.route.orEmpty().startsWith(Routes.RECEIVE) }?.let { popUpTo(it.id) { inclusive = true } }
    }

/** Vuelve a Cobros, también si se escaneó desde Inicio. Quien no tiene esa pestaña vuelve a Inicio. */
internal fun backToCobros(nav: NavController, role: UserRole) {
    if (nav.popBackStack(Routes.COBROS, inclusive = false)) return
    nav.backToHome()
    if (role == UserRole.MERCHANT) nav.openTab(Routes.COBROS)
}
