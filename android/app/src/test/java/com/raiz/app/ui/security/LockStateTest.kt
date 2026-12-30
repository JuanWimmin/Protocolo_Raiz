package com.raiz.app.ui.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Cuándo se bloquea la app, y cuándo no. */
class LockStateTest {

    private val lock = LockState()

    /** Si pide la huella, y si la app ya empezó. */
    private fun state() = lock.locked to lock.opened

    @Test
    fun `con el bloqueo activado, arranca bloqueada y se bloquea al salir`() {
        lock.start(locks = true)
        assertEquals(true to false, state())
        lock.unlock()
        assertEquals(false to true, state())
        lock.leave(locks = true, turning = false)
        assertEquals("tapada, y sigue donde estaba", true to true, state())
    }

    /** [TM-PKT-235] Al enseñar el QR de un pago la app se pone derecha sola, y Android cambia entonces la Activity por otra. */
    @Test
    fun `girar el telefono no pide la huella otra vez, ni la perdona`() {
        lock.start(locks = true)
        turn()
        assertEquals("sin desbloquear, sigue bloqueada", true to false, state())
        lock.unlock()
        turn()
        assertEquals(false to true, state())
        lock.leave(locks = true, turning = false)
        turn()
        assertEquals("y al girar en segundo plano, también", true to true, state())
    }

    /** Hasta Android 9, la pantalla de bloqueo solo está abierta mientras la app se ve. */
    @Test
    fun `la app se ve desde que la persona llega hasta que se va, tambien mientras gira el telefono`() {
        lock.start(locks = true)
        assertFalse(lock.visible)
        lock.arrive(locks = true)
        assertTrue(lock.visible)
        turn()
        assertTrue(lock.visible)
        lock.leave(locks = true, turning = false)
        assertFalse(lock.visible)
    }

    /** El botón de desbloquear pide el PIN del teléfono: sin él, la app se quedaba tapada hasta cerrarla. */
    @Test
    fun `si se quita el PIN del telefono con la app detras, al volver no se queda bloqueada`() {
        lock.start(locks = true)
        lock.unlock()
        lock.leave(locks = true, turning = false)
        lock.arrive(locks = true)
        assertEquals("con el PIN puesto, lo pide", true to true, state())
        lock.arrive(locks = false)
        assertEquals(false to true, state())
    }

    /** Hasta Android 10, decir que no al PIN de un pago deja la app bloqueada. Pedírselo otra vez sería no hacerle caso. */
    @Test
    fun `quien dice que no encuentra el boton, y la siguiente vez que vuelve se le pide sola`() {
        lock.start(locks = true)
        lock.unlock()
        val back = { lock.arrive(locks = true) }
        val no = { lock.refuse() }
        // La respuesta puede llegar antes o después de que la app vuelva a verse.
        for ((first, second) in listOf(back to no, no to back)) {
            lock.ask {}
            lock.leave(locks = true, turning = false, atPin = true)
            assertFalse("falta la respuesta", lock.asks)
            first()
            second()
            assertEquals(true to true, state())
            assertFalse("ha dicho que no", lock.asks)
            lock.leave(locks = true, turning = false)
            back()
            assertTrue(lock.asks)
        }
    }

    /** Al salir de la app con el aviso puesto lo quita Android, y la respuesta puede llegar antes de irse o después de volver. */
    @Test
    fun `quien se va con el aviso puesto no ha dicho que no, y al volver se le pide sola`() {
        lock.start(locks = true)
        val away = {
            lock.leave(locks = true, turning = false)
            lock.arrive(locks = true)
        }
        val gone = { lock.refuse() }
        for ((first, second) in listOf(away to gone, gone to away)) {
            lock.ask {}
            first()
            second()
            assertTrue(lock.asks)
        }
    }

    /** Girar no es irse. */
    @Test
    fun `quien dice que no con la app delante no lo vuelve a ver, aunque gire el telefono`() {
        lock.start(locks = true)
        lock.leave(locks = true, turning = false)
        lock.arrive(locks = true)
        lock.ask {}
        turn()
        assertTrue("un segundo toque no la pide otra vez", lock.waiting)
        lock.refuse()
        assertFalse(lock.asks)
        turn()
        assertFalse(lock.asks)
    }

    @Test
    fun `lo que se pidio se hace una vez, y solo si la persona se identifica`() {
        var done = 0
        lock.start(locks = true)
        lock.ask { done++ }
        lock.unlock()
        lock.unlock()
        assertEquals("una vez", 1, done)

        lock.ask { done++ }
        lock.refuse()
        lock.unlock()
        assertEquals("dijo que no", 1, done)

        lock.ask { done++ }
        lock.arrive(locks = false)
        lock.unlock()
        assertEquals("se quitó el PIN del teléfono: la app se abre, pero nadie se ha identificado", 1, done)
    }

    @Test
    fun `sin wallet o con el bloqueo apagado no se bloquea`() {
        lock.start(locks = false)
        lock.leave(locks = false, turning = false)
        assertEquals(false to true, state())
    }

    /** La Activity vieja se para y se crea otra. */
    private fun turn() {
        lock.leave(locks = true, turning = true)
        lock.start(locks = true)
    }
}
