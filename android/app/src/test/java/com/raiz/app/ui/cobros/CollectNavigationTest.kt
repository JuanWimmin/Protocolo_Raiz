package com.raiz.app.ui.cobros

import androidx.compose.material3.Text
import androidx.compose.ui.test.onNodeWithText
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.raiz.app.Routes
import com.raiz.app.a11y.AppLanguage
import com.raiz.app.a11y.ScreenRule
import com.raiz.app.data.model.UserRole
import com.raiz.app.data.pocket.PocketFixtures.POCKET_ID
import com.raiz.app.ui.cobros.CollectSamples.waiting
import com.raiz.app.ui.components.RaizDestination
import com.raiz.app.ui.session.openTab
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Por dónde se vuelve. Con la navegación de verdad, y pantallas de mentira con las mismas rutas. */
@RunWith(RobolectricTestRunner::class)
class CollectNavigationTest {

    @get:Rule
    val screen = ScreenRule(AppLanguage.SPANISH)

    private lateinit var nav: NavHostController

    private var read: Pair<String?, Long?>? = null

    private fun start() = screen.show {
        nav = rememberNavController()
        NavHost(nav, startDestination = Routes.WALLET) {
            composable(Routes.WALLET) { Text("inicio") }
            composable(Routes.COBROS) { Text("cobros") }
            composable(Routes.PROMISES) { Text("por cobrar") }
            composable(Routes.RECEIVE_ROUTE, receiveArguments) { entry ->
                read = entry.arguments?.run { getString("signed_envelope") to getLong("amount_stroops") }
                Text("recibir")
            }
            composable(Routes.PROMISE_ROUTE, promiseArguments) { entry ->
                Text("pago ${entry.arguments?.getString("pocket_id")} ${entry.arguments?.getInt("key_index")}")
            }
        }
    }

    private val payment = "pago $POCKET_ID 0"

    private fun go(move: NavHostController.() -> Unit) = screen.compose.run {
        runOnUiThread { nav.move() }
        waitForIdle()
    }

    private fun assertShown(text: String) {
        screen.compose.onNodeWithText(text).assertExists()
    }

    private fun assertBackGoesTo(vararg texts: String) {
        for (text in texts) {
            go { popBackStack() }
            assertShown(text)
        }
        assertEquals("no queda nada detrás", null, nav.previousBackStackEntry)
    }

    /** [TM-PKT-203] La cámara lee cualquier cosa, también lo que parece parte de una dirección. */
    @Test
    fun `lo escaneado llega entero`() {
        start()
        for (text in listOf(waiting.container.encode(), "https://a.co/x?y=1&amount_stroops=5#z %25 ñ/{b}", "")) {
            go { receiveEnvelope(this, text, amount = 125_000_000) }
            assertShown("recibir")
            assertEquals(text to 125_000_000L, read)
            go { popBackStack() }
        }
        go { receiveEnvelope(this, "x") }
        assertEquals("sin monto", "x" to 0L, read)
    }

    /** [TM-PKT-204] Volver a lo escaneado sería ofrecer aceptar dos veces la misma venta. */
    @Test
    fun `tras aceptar, atras no vuelve a lo escaneado`() {
        start()
        go { openTab(Routes.COBROS) }
        go { receiveEnvelope(this, "x") }
        go { showPromise(this, waiting) }
        assertShown(payment)
        assertBackGoesTo("cobros", "inicio")
    }

    @Test
    fun `volver a mis cobros sirve se llegara por donde se llegara`() {
        start()
        go { openTab(Routes.COBROS) }
        val cobros = nav.currentBackStackEntry?.id
        go { showPromises(this) }
        go { showPromise(this, waiting) }
        assertShown(payment)
        go { backToCobros(this, UserRole.MERCHANT) }
        assertShown("cobros")
        assertEquals("la misma, con el monto que tuviera puesto", cobros, nav.currentBackStackEntry?.id)
        assertBackGoesTo("inicio")

        // Escaneado desde Inicio: Cobros no estaba abierto.
        go { receiveEnvelope(this, "x") }
        go { showPromise(this, waiting) }
        go { backToCobros(this, UserRole.MERCHANT) }
        assertShown("cobros")
        assertBackGoesTo("inicio")
    }

    /** Un residente que además es comercio no tiene la pestaña Cobros. */
    @Test
    fun `quien no tiene Cobros vuelve a Inicio`() {
        start()
        go { receiveEnvelope(this, "x") }
        go { showPromise(this, waiting) }
        go { backToCobros(this, UserRole.RESIDENT) }
        assertShown("inicio")
        assertEquals(null, nav.previousBackStackEntry)
    }

    @Test
    fun `desde la lista, atras vuelve a la lista`() {
        start()
        go { openTab(Routes.COBROS) }
        go { showPromises(this) }
        go { showPromise(this, waiting) }
        assertBackGoesTo("por cobrar", "cobros", "inicio")
    }

    /** [TM-PKT-223] Los dos toques llegan antes de que cambie la pantalla. */
    @Test
    fun `tocar dos veces no se salta una pantalla ni la abre dos veces`() {
        start()
        go { openTab(Routes.COBROS) }
        go { receiveEnvelope(this, "x") }
        go { repeat(2) { closeReceived(this) } }
        assertShown("cobros")
        go { repeat(2) { showPromises(this) } }
        go { repeat(2) { showPromise(this, waiting) } }
        assertShown(payment)
        assertBackGoesTo("por cobrar", "cobros", "inicio")

        go { receiveEnvelope(this, "x") }
        go { repeat(2) { showPromise(this, waiting) } }
        assertShown(payment)
        assertBackGoesTo("inicio")
    }

    /** La pestaña se guarda con lo que tenga encima. Tocar «Cobros» desde la lista tiene que enseñar Cobros. */
    @Test
    fun `de la lista a otra pestaña y vuelta`() {
        start()
        go { openTab(Routes.COBROS) }
        go { showPromises(this) }
        go { tabFromPromises(this, UserRole.MERCHANT, RaizDestination.Cobros) { openTab(Routes.COBROS) } }
        assertShown("cobros")
        go { showPromises(this) }
        go { tabFromPromises(this, UserRole.MERCHANT, RaizDestination.Home) { openTab(Routes.WALLET) } }
        assertShown("inicio")
        go { openTab(Routes.COBROS) }
        assertShown("por cobrar")
        assertBackGoesTo("cobros", "inicio")
    }
}
