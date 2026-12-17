package com.raiz.app.ui.session

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.raiz.app.data.model.RoleContext
import com.raiz.app.data.model.UserRole
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/**
 * El rol de la wallet activa, que decide las pestañas de la barra inferior en todas las pantallas.
 *
 * Sale de la red ([read]) o de lo que la persona elige o consigue en la app. Un pagador que sale de no poder leer la red no
 * se guarda: puede ser un comercio o un residente, y se quedaría sin sus pestañas hasta volver a entrar.
 *
 * @param read El rol que dice la red; `null` si no hay wallet.
 */
internal class SessionRole(
    initial: UserRole,
    private val save: (UserRole) -> Unit,
    private val read: suspend () -> RoleContext?,
) {
    var current by mutableStateOf(initial)
        private set

    /** El rol que la persona eligió al crear la cuenta, o el que acaba de conseguir: el registro o la invitación. */
    fun choose(role: UserRole) {
        current = role
        save(role)
    }

    /** Al cerrar sesión. El rol guardado se borra con la wallet. */
    fun forget() {
        current = UserRole.TOURIST
    }

    /** Al entrar con una wallet que ya existía: manda la red. */
    suspend fun load() {
        val found = ask()
        if (found?.confirmed == true) choose(found.role) else current = UserRole.TOURIST
    }

    /**
     * Mientras figure como pagador, pregunta a la red hasta que conteste, y le da su rol si es comercio o residente. No quita
     * ninguno: quien eligió residente conserva sus pestañas mientras espera la invitación.
     */
    suspend fun confirm() {
        while (current == UserRole.TOURIST) {
            val found = ask() ?: return
            if (found.confirmed) {
                if (found.role != UserRole.TOURIST && current == UserRole.TOURIST) choose(found.role)
                return
            }
            delay(RETRY_MS)
        }
    }

    private suspend fun ask(): RoleContext? = try {
        read()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("RAIZ", "no se pudo leer el rol: ${e.javaClass.simpleName}")
        RoleContext(UserRole.TOURIST, confirmed = false)
    }

    companion object {
        /** Lo que se espera antes de volver a preguntar a una red que no contestó. */
        const val RETRY_MS = 20_000L
    }
}
