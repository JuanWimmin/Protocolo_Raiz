package com.raiz.app.ui.session

import androidx.compose.material3.Text
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.raiz.app.Routes
import com.raiz.app.a11y.AppLanguage
import com.raiz.app.a11y.ScreenRule
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Las pestañas con la navegación de verdad y pantallas de mentira: cada una lee la cuenta una sola vez, al crearse su ViewModel,
 * como Cobros, Premios y Propuestas.
 */
@RunWith(RobolectricTestRunner::class)
class SessionNavigationTest {

    @get:Rule
    val screen = ScreenRule(AppLanguage.SPANISH)

    private class Tab(val account: String) : ViewModel()

    private val tabs = listOf(Routes.REWARDS, Routes.MAP, Routes.PROPOSALS, Routes.COBROS, Routes.PROFILE)
    private var account = "A"
    private lateinit var nav: NavHostController

    private fun start() = screen.show {
        nav = rememberNavController()
        NavHost(nav, startDestination = Routes.WALLET) {
            composable(Routes.WELCOME) { Text("bienvenida") }
            composable(Routes.REDEEM_INVITE) { Text("canje") }
            composable(Routes.PAY_PREFIX) { Text("recibo") }
            (tabs + Routes.WALLET).forEach { route ->
                composable(route) {
                    val tab = viewModel { Tab(account) }
                    Text("$route de ${tab.account}")
                }
            }
        }
    }

    private fun go(move: NavHostController.() -> Unit) = screen.compose.run {
        runOnUiThread { nav.move() }
        waitForIdle()
    }

    private fun assertShown(text: String) {
        screen.compose.onNodeWithText(text).assertExists()
    }

    @Test
    fun `al cerrar la sesion no queda ninguna pestana de la cuenta anterior`() {
        start()
        tabs.forEach { go { openTab(it) } }
        assertShown("profile de A")

        go { closeSession() }
        assertShown("bienvenida")

        account = "B"
        go { navigate(Routes.WALLET) { popUpTo(Routes.WELCOME) { inclusive = true } } }
        assertShown("wallet de B")
        tabs.forEach {
            go { openTab(it) }
            assertShown("$it de B")
        }
    }

    /** Con dos quedaría una debajo de Inicio al entrar otra vez, y el botón atrás la enseñaría con la sesión abierta. */
    @Test
    fun `cerrar la sesion con dos toques seguidos deja una sola bienvenida`() {
        start()
        go { openTab(Routes.PROFILE) }
        go { repeat(2) { closeSession() } }
        assertShown("bienvenida")
        assertNull(nav.previousBackStackEntry)
    }

    @Test
    fun `en la misma sesion, la pestana que se deja vuelve como estaba`() {
        start()
        go { openTab(Routes.PROPOSALS) }
        go { openTab(Routes.MAP) }
        account = "otra lectura"
        go { openTab(Routes.PROPOSALS) }
        assertShown("proposals de A")
    }

    @Test
    fun `tras canjear la invitacion no vuelve la pestana de antes del canje`() {
        start()
        go { openTab(Routes.PROPOSALS) }
        go { openTab(Routes.PROFILE) }
        go { navigate(Routes.REDEEM_INVITE) }
        account = "A, ya residente"
        go { openNewTab(Routes.PROPOSALS) }
        assertShown("proposals de A, ya residente")
        go { openTab(Routes.MAP) }
        go { openTab(Routes.PROPOSALS) }
        assertShown("proposals de A, ya residente")
    }

    @Test
    fun `tras canjear la invitacion, Inicio abre Inicio`() {
        start()
        go { openTab(Routes.PROFILE) }
        go { navigate(Routes.REDEEM_INVITE) }
        go { openNewTab(Routes.PROPOSALS) }
        go { openTab(Routes.WALLET) }
        assertShown("wallet de A")
        go { openTab(Routes.MAP) }
        go { openTab(Routes.WALLET) }
        assertShown("wallet de A")
    }

    @Test
    fun `Inicio abre Inicio desde cualquier pestana, aunque la app se haya abierto en la bienvenida`() {
        start()
        tabs.forEach {
            go { openTab(it) }
            go { openTab(Routes.WALLET) }
            assertShown("wallet de A")
        }
        tabs.forEach { go { openTab(it) } }
        go { openTab(Routes.WALLET) }
        assertShown("wallet de A")
    }

    @Test
    fun `tras pagar desde el mapa se vuelve a Inicio, y el mapa no guarda el recibo`() {
        start()
        go { openTab(Routes.MAP) }
        go { navigate(Routes.PAY_PREFIX) }
        assertShown("recibo")
        go { backToHome() }
        assertShown("wallet de A")
        go { openTab(Routes.MAP) }
        assertShown("map de A")
        go { openTab(Routes.WALLET) }
        assertShown("wallet de A")
    }
}
