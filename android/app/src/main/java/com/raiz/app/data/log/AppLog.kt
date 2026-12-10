package com.raiz.app.data.log

import android.util.Log

/**
 * El registro de la app: Logcat con la etiqueta "RAIZ" de siempre, detrás de una interfaz.
 *
 * En los tests JVM `android.util.Log` no hace nada (`isReturnDefaultValues`), así que nadie podría
 * comprobar qué se escribe. Con esta interfaz un test pone la suya y lee cada línea. La usan
 * [com.raiz.app.data.relayer.RelayerClient] y el canje del código de invitación, cuyos tests
 * comprueban que el código, que es un secreto al portador, no llega nunca al registro.
 */
interface AppLog {
    fun i(message: String)

    fun w(message: String)

    fun e(message: String)

    /** Logcat. */
    object Logcat : AppLog {
        private const val TAG = "RAIZ"

        override fun i(message: String) {
            Log.i(TAG, message)
        }

        override fun w(message: String) {
            Log.w(TAG, message)
        }

        override fun e(message: String) {
            Log.e(TAG, message)
        }
    }
}
