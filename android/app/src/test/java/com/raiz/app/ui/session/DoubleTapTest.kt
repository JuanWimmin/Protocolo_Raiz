package com.raiz.app.ui.session

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.raiz.app.Routes
import com.raiz.app.a11y.AppLanguage
import com.raiz.app.a11y.ScreenRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * Dos toques seguidos en el mismo botón. Al volver, la pantalla que se va queda encima y recibe el segundo. Al abrir queda encima la
 * nueva, y el segundo solo llega a la de antes si el teléfono va lento y aún no la ha pintado.
 */
@RunWith(RobolectricTestRunner::class)
class DoubleTapTest {

    @get:Rule
    val screen = ScreenRule(AppLanguage.SPANISH)

    private lateinit var nav: NavHostController

    @Composable
    private fun Action(text: String, onClick: () -> Unit) = TextButton(onClick) { Text(text) }

    private fun start(first: String = Routes.WALLET) = screen.show {
        nav = rememberNavController()
        NavHost(nav, startDestination = first) {
            composable(Routes.WELCOME) {
                Action("Crear cuenta") { nav.openScreen(Routes.CHOOSE_ROLE) { popUpTo(Routes.WELCOME) { inclusive = true } } }
            }
            composable(Routes.CHOOSE_ROLE) {
                Action("Soy pagador") { nav.openScreen(Routes.WALLET) { popUpTo(Routes.CHOOSE_ROLE) { inclusive = true } } }
            }
            composable(Routes.WALLET) { Action("Depositar") { nav.openScreen(Routes.DEPOSIT) } }
            composable(Routes.DEPOSIT) { entry ->
                Column {
                    Action("Volver") { nav.leaveScreen(entry) }
                    Action("Transparencia") { nav.openScreen(Routes.DASHBOARD) }
                }
            }
            composable(Routes.DASHBOARD) { entry -> Action("Cerrar") { nav.leaveScreen(entry) } }
        }
    }

    private fun tap(text: String) {
        screen.compose.onNodeWithText(text).performClick()
        screen.compose.waitForIdle()
    }

    /** [millis] es lo que se pinta entre los dos toques: con 0, el segundo llega antes de que cambie la pantalla. */
    private fun tapTwice(text: String, millis: Long) = screen.compose.run {
        mainClock.autoAdvance = false
        onNodeWithText(text).performClick()
        if (millis > 0) mainClock.advanceTimeBy(millis)
        onNodeWithText(text).performClick()
        mainClock.autoAdvance = true
        waitForIdle()
    }

    @Test
    fun `dos toques para volver a Inicio no dejan la app en blanco`() {
        start()
        tap("Depositar")
        tapTwice("Volver", millis = 100)
        screen.assertReads("Depositar")
    }

    @Test
    fun `dos toques para volver cierran una pantalla, no dos`() {
        start()
        tap("Depositar")
        tap("Transparencia")
        tapTwice("Cerrar", millis = 100)
        screen.assertReads("Transparencia")
    }

    @Test
    fun `dos toques para abrir una pantalla abren una, no dos`() {
        start()
        tapTwice("Depositar", millis = 0)
        tap("Volver")
        screen.assertReads("Depositar")
    }

    @Test
    fun `dos toques en la bienvenida no dejan nada debajo de Inicio`() {
        start(Routes.WELCOME)
        tapTwice("Crear cuenta", millis = 0)
        tapTwice("Soy pagador", millis = 0)
        screen.assertReads("Depositar")
        assertNull(nav.previousBackStackEntry)
    }

    @Test
    fun `la app abre y deja sus pantallas solo con esas dos funciones`() {
        val source = File("src/main/java/com/raiz/app/MainActivity.kt").readText()
        assertTrue("no encuentro la navegación", "NavHost(" in source)
        assertEquals(emptyList<String>(), Regex("""nav\.(navigate|popBackStack)\(.*""").findAll(source).map { it.value }.toList())
    }
}
