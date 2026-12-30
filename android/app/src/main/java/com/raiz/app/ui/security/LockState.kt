package com.raiz.app.ui.security

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel

/**
 * Si la app está bloqueada, y si falta que la persona se identifique. Al girar el teléfono, Android cambia la Activity por otra, y eso no es
 * salir de la app: esto pasa de una a otra. Si la app se cierra, la siguiente vez arranca bloqueada.
 */
class LockState : ViewModel() {
    /** Pide la huella ahora. */
    var locked by mutableStateOf(false)
        private set

    /** Ya se abrió una vez. Desde entonces, bloquearla solo la tapa ([LockGate]). */
    var opened by mutableStateOf(false)
        private set

    /** La app se ve, o la tapa su lector de QR, o se está cambiando de Activity para girarla. */
    var visible by mutableStateOf(false)
        private set

    /** Se ha pedido la huella, el rostro o el PIN, y falta la respuesta. */
    var asking by mutableStateOf(false)
        private set

    /** Se está pidiendo, delante de la persona: un segundo toque no la pide otra vez. */
    var waiting = false
        private set

    /** Con la pregunta hecha, la persona se ha ido de la app. */
    var left = false
        private set

    /** La persona ha dicho que no, y no se ha ido de la app desde entonces. Pedírselo otra vez sería no hacerle caso. */
    private var refused by mutableStateOf(false)

    /** Lo que se hará cuando la persona se identifique. */
    private var action: () -> Unit = {}

    /** Con la app bloqueada delante, la huella se pide sola. No, si falta la respuesta o si la persona acaba de decir que no: queda el botón. */
    val asks: Boolean get() = !asking && !refused

    private var started = false

    /**
     * Se crea la Activity. [locks]: el bloqueo está activado y hay una wallet que proteger. [left]: lo que valía si Android cerró la app, y la
     * abre otra vez.
     */
    fun start(locks: Boolean, left: Boolean = false) {
        if (started) return
        started = true
        locked = locks
        opened = !locks
        this.left = left
    }

    /** La app vuelve a verse. Si entretanto se quitó el PIN del teléfono, no queda con qué desbloquearla: [locks] ya es falso, y se abre. */
    fun arrive(locks: Boolean) {
        visible = true
        if (!locks) open()
    }

    /** La app deja de verse. No es irse si es para cambiar de Activity ([turning]), o si la tapa la pantalla del PIN que ella ha pedido ([atPin]). */
    fun leave(locks: Boolean, turning: Boolean, atPin: Boolean = false) {
        if (turning) return
        visible = false
        waiting = false
        // Quien se fue mientras salía la pantalla del PIN la encuentra al volver, y lo que conteste entonces sí vale.
        left = !atPin
        if (left) refused = false
        if (locks) locked = true
    }

    /** Se pide la huella, el rostro o el PIN. [onSuccess]: lo que se hará si la persona se identifica. */
    fun ask(onSuccess: () -> Unit) {
        asking = true
        waiting = true
        left = false
        action = onSuccess
    }

    /**
     * La persona se ha identificado: se hace lo que pidió, y la app queda abierta. La pantalla del PIN la tapa, y entonces se bloquea, como
     * al salir de la app. Si no la abriera, habría que poner el PIN dos veces.
     */
    fun unlock() {
        val onSuccess = action
        open()
        onSuccess()
    }

    /**
     * No se ha identificado: no se hace nada, y lo que estuviera bloqueado sigue así. Quien se fue de la app con la pregunta hecha no ha dicho
     * que no, y al volver se le pide otra vez.
     */
    fun refuse() {
        asking = false
        waiting = false
        action = {}
        refused = !left
    }

    private fun open() {
        opened = true
        locked = false
        asking = false
        waiting = false
        refused = false
        action = {}
    }
}
