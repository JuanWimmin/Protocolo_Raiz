package com.raiz.app.ui.session

import com.raiz.app.data.model.RoleContext
import com.raiz.app.data.model.UserRole
import com.raiz.app.data.model.UserRole.MERCHANT
import com.raiz.app.data.model.UserRole.RESIDENT
import com.raiz.app.data.model.UserRole.TOURIST
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** El rol que decide las pestañas: cuándo se guarda, y cuándo se vuelve a preguntar a la red. */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionRoleTest {
    private val unknown = RoleContext(TOURIST, confirmed = false)
    private val merchant = RoleContext(MERCHANT, "00".repeat(32), "La Candelaria")

    private val saved = mutableListOf<UserRole>()
    private var questions = 0
    private var network: () -> RoleContext? = { RoleContext(TOURIST) }

    private fun role(initial: UserRole = TOURIST) = SessionRole(
        initial,
        save = { saved += it },
        read = {
            questions++
            network()
        },
    )

    @Test
    fun `al entrar manda lo que dice la red, y se guarda`() = runTest {
        network = { merchant }
        val role = role()
        role.load()
        assertEquals(MERCHANT, role.current)
        assertEquals(listOf(MERCHANT), saved)
    }

    @Test
    fun `al entrar sin red figura como pagador, pero eso no se guarda`() = runTest {
        for (failure in listOf<() -> RoleContext?>({ unknown }, { error("sin red") }, { null })) {
            network = failure
            val role = role()
            role.load()
            assertEquals(TOURIST, role.current)
        }
        assertEquals(emptyList<UserRole>(), saved)
    }

    @Test
    fun `a quien figura como pagador se le pregunta hasta que la red conteste`() = runTest {
        network = { unknown }
        val role = role()
        val asking = launch { role.confirm() }
        runCurrent()
        assertEquals(TOURIST, role.current)

        network = { merchant }
        advanceTimeBy(SessionRole.RETRY_MS + 1)
        assertEquals(MERCHANT, role.current)
        assertEquals(listOf(MERCHANT), saved)
        assertTrue(asking.isCompleted)
        assertEquals(2, questions)
    }

    @Test
    fun `a un pagador de verdad se le pregunta una sola vez`() = runTest {
        val role = role()
        role.confirm()
        assertEquals(TOURIST, role.current)
        assertEquals(1, questions)
        assertEquals(emptyList<UserRole>(), saved)
    }

    @Test
    fun `quien eligio residente conserva sus pestanas aunque la red aun no lo diga`() = runTest {
        val role = role(initial = RESIDENT)
        role.confirm()
        assertEquals(RESIDENT, role.current)
        assertEquals(0, questions)
    }

    @Test
    fun `lo que la persona elige mientras se pregunta es lo que vale`() = runTest {
        network = { unknown }
        val role = role()
        val asking = launch { role.confirm() }
        runCurrent()
        role.choose(RESIDENT)
        network = { merchant }
        advanceTimeBy(SessionRole.RETRY_MS + 1)
        assertEquals(RESIDENT, role.current)
        assertEquals(listOf(RESIDENT), saved)
        assertTrue(asking.isCompleted)
    }
}
