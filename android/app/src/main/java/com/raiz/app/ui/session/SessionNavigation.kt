package com.raiz.app.ui.session

import androidx.navigation.NavController
import com.raiz.app.Routes

/** Las pestañas que se guardan al cambiar a otra. Inicio no: está siempre debajo. */
private val SAVED_TABS = listOf(Routes.REWARDS, Routes.MAP, Routes.PROPOSALS, Routes.COBROS, Routes.PROFILE)

/**
 * Cambia de pestaña. La que se deja se guarda con sus datos y vuelve como estaba. Inicio no se restaura: si se pidiera, la
 * librería podría devolver la pestaña que había encima, y tocar Inicio abriría otra vez Propuestas.
 */
internal fun NavController.openTab(route: String) = navigate(route) {
    popUpTo(Routes.WALLET) { saveState = true }
    launchSingleTop = true
    restoreState = route != Routes.WALLET
}

/** Vuelve a Inicio y olvida lo que hubiera encima: la pestaña desde la que se pagó no puede guardar el recibo. */
internal fun NavController.backToHome() {
    popBackStack(Routes.WALLET, inclusive = false)
}

/** Abre una pestaña desde cero, cuando lo que guardaba ya no vale. */
internal fun NavController.openNewTab(route: String) {
    clearBackStack(route)
    navigate(route) { popUpTo(Routes.WALLET) }
}

/**
 * Cierra la sesión: va a la bienvenida y borra las pestañas guardadas. Sin borrarlas, quien entrara después con otra wallet vería
 * las de la anterior: su QR de cobro, sus puntos y unas propuestas que votaban con su clave.
 */
internal fun NavController.closeSession() {
    navigate(Routes.WELCOME) { popUpTo(Routes.WALLET) { inclusive = true } }
    SAVED_TABS.forEach { clearBackStack(it) }
}
