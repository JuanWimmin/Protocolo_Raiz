package com.raiz.app.ui.security

import org.junit.Assert.assertEquals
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
