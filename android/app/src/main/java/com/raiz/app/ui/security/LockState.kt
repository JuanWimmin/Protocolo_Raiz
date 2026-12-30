package com.raiz.app.ui.security

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel

/**
 * Si la app está bloqueada. Al girar el teléfono, Android cambia la Activity por otra, y eso no es salir de la app: esto pasa de una
 * a otra. Si la app se cierra no queda nada, y la siguiente vez arranca bloqueada.
 */
class LockState : ViewModel() {
    /** Pide la huella ahora. */
    var locked by mutableStateOf(false)
        private set

    /** Ya se abrió una vez. Desde entonces, bloquearla solo la tapa ([LockGate]). */
    var opened by mutableStateOf(false)
        private set

    private var started = false

    /** Se crea la Activity. [locks]: el bloqueo está activado y hay una wallet que proteger. */
    fun start(locks: Boolean) {
        if (started) return
        started = true
        locked = locks
        opened = !locks
    }

    /** La app vuelve a verse. Si entretanto se quitó el PIN del teléfono, no queda con qué desbloquearla: [locks] ya es falso, y se abre. */
    fun arrive(locks: Boolean) {
        if (!locks) unlock()
    }

    /** La app deja de verse. [turning]: solo para cambiar de Activity. */
    fun leave(locks: Boolean, turning: Boolean) {
        if (locks && !turning) locked = true
    }

    fun unlock() {
        opened = true
        locked = false
    }
}
