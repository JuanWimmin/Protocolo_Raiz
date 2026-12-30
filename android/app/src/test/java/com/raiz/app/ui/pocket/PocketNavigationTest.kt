package com.raiz.app.ui.pocket

import androidx.compose.material3.Text
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.raiz.app.Routes
import com.raiz.app.a11y.AppLanguage
import com.raiz.app.a11y.ScreenRule
import com.raiz.app.data.chain.V2Fixtures.MERCHANT
import com.raiz.app.data.pocket.PocketFixtures.POCKET_ID
import com.raiz.app.ui.session.openScreen
import com.raiz.app.ui.session.openTab
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/** Por dónde se vuelve. Con la navegación de verdad, y pantallas de mentira con las mismas rutas. */
@RunWith(RobolectricTestRunner::class)
class PocketNavigationTest {

    @get:Rule
    val screen = ScreenRule(AppLanguage.SPANISH)

    private lateinit var nav: NavHostController

    private fun start() = screen.show {
        nav = rememberNavController()
        NavHost(nav, startDestination = Routes.WALLET) {
            composable(Routes.WALLET) { Text("inicio") }
            composable(Routes.POCKET) { Text("mis sobres") }
            composable(Routes.POCKET_PAY_ROUTE, offlinePayArguments) { entry ->
                Text("pagar a ${entry.arguments?.getString("merchant_address")} ${entry.arguments?.getLong("amount_stroops")}")
            }
            composable(Routes.ENVELOPE_ROUTE, envelopeArguments) { entry ->
                Text("qr ${entry.arguments?.getString("pocket_id")} ${entry.arguments?.getInt("key_index")}")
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

    private fun assertBackGoesTo(vararg texts: String) {
        for (text in texts) {
            go { popBackStack() }
            assertShown(text)
        }
        assertEquals("no queda nada detrás", null, nav.previousBackStackEntry)
    }

    /** [TM-PKT-139] Volver a un formulario ya firmado sería ofrecer pagar dos veces. */
    @Test
    fun `tras firmar, atras no vuelve al formulario`() {
        start()
        go { openPocket(this) }
        go { payOffline(this) }
        assertShown("pagar a null 0")
        go { showEnvelope(this, PocketSamples.waiting) }
        assertShown("qr $POCKET_ID 0")
        assertBackGoesTo("mis sobres", "inicio")
    }

    @Test
    fun `desde el escaner de Inicio se llega con el comercio y su monto`() {
        start()
        go { payOffline(this, MERCHANT, 125_000_000) }
        assertShown("pagar a $MERCHANT 125000000")
        go { showEnvelope(this, PocketSamples.waiting) }
        assertBackGoesTo("inicio")
    }

    @Test
    fun `ver un pago desde Mis sobres vuelve a Mis sobres`() {
        start()
        go { openPocket(this) }
        go { showEnvelope(this, PocketSamples.waiting) }
        assertBackGoesTo("mis sobres", "inicio")
    }

    /** [TM-PKT-208] La pantalla que se va sigue recibiendo toques mientras se desvanece. */
    @Test
    fun `tocar dos veces abre una sola pantalla`() {
        start()
        go { openPocket(this) }
        go { repeat(2) { showEnvelope(this, PocketSamples.waiting) } }
        assertBackGoesTo("mis sobres", "inicio")

        go { openPocket(this) }
        go { repeat(2) { payOffline(this) } }
        go { showEnvelope(this, PocketSamples.waiting) }
        assertBackGoesTo("mis sobres", "inicio")
    }

    /** Con las rutas de la app: esa pantalla no necesita nada más para montarse. */
    @Test
    fun `de lo que conviene saber se vuelve a la pestana desde la que se abrio`() {
        screen.show {
            nav = rememberNavController()
            NavHost(nav, startDestination = Routes.WALLET) {
                for (tab in listOf(Routes.WALLET, Routes.PROFILE, Routes.COBROS)) composable(tab) { Text(tab) }
                pocketScreens(nav)
            }
        }
        for ((tab, route, first) in listOf(Triple(Routes.PROFILE, Routes.RISKS, "Si pagas"), Triple(Routes.COBROS, Routes.COLLECT_RISKS, "Si cobras"))) {
            go { openTab(tab) }
            go { openScreen(route) }
            assertEquals(first, listOf("Si pagas", "Si cobras").minBy { screen.compose.onNodeWithText(it).fetchSemanticsNode().positionInRoot.y })
            screen.compose.onNodeWithText("Volver").performClick()
            assertShown(tab)
        }
    }

    /** Montar esas pantallas necesita Hilt: qué abre cada una se lee en el código. */
    @Test
    fun `desde Mis cobros se abre la que empieza por quien cobra, y desde las demas la otra`() {
        val opened = listOf("MainActivity.kt", "ui/pocket/PocketNavigation.kt")
            .flatMap { File("src/main/java/com/raiz/app/$it").readText().split("composable(Routes.").drop(1) }
            .associate { screen -> screen.substringBefore(')') to Regex("""onRisks\s+= \{ nav\.openScreen\(Routes\.(\w+)\) }""").find(screen)?.groupValues?.get(1) }
            .filterValues { it != null }
        assertEquals(mapOf("PROFILE" to "RISKS", "COBROS" to "COLLECT_RISKS", "POCKET" to "RISKS"), opened)
    }

    @Test
    fun `Mis sobres queda siempre justo encima de Inicio`() {
        start()
        go { payOffline(this, MERCHANT) }
        assertShown("pagar a $MERCHANT 0")
        go { showEnvelope(this, PocketSamples.waiting) }
        go { openPocket(this) }
        go { openPocket(this) }
        assertBackGoesTo("inicio")
    }
}
