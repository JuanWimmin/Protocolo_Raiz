package com.raiz.app.data.stellar

import android.content.SharedPreferences

/**
 * El territorio que confirmó el relayer cuando una dirección canjeó su código en este teléfono, con la
 * hora del canje (C6). Va en el mismo almacén cifrado que el resto de [SecureWalletStore], que le pasa
 * sus claves.
 *
 * Solo es un respaldo mientras la credencial recién emitida no se ve en la red, y por eso caduca: vale
 * [VALID_FOR_MS] desde el canje ([recent]). Pasada esa hora manda la red. Sin caducidad, a quien le
 * revocaran la credencial después de canjear la app le diría para siempre que aún no aparece.
 */
internal class RedeemedTerritories(
    private val prefs: () -> SharedPreferences,
    private val territoryKey: String,
    private val redeemedAtKey: String,
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** Guarda el territorio de [address] y la hora del canje, en la misma escritura. */
    fun save(address: String, territoryId: String) {
        prefs().edit()
            .putString(territoryKey + address, territoryId)
            .putLong(redeemedAtKey + address, now())
            .apply()
    }

    /**
     * El territorio que canjeó [address], si fue hace una hora o menos; `null` si no. Un canje guardado
     * sin su hora (de antes de C6) cuenta como caducado. Uno con la hora por delante del reloj del
     * teléfono, también: si no, atrasar el reloj lo dejaría valer para siempre.
     */
    fun recent(address: String): String? {
        val store = prefs()
        if (!store.contains(redeemedAtKey + address)) return null
        val age = now() - store.getLong(redeemedAtKey + address, 0L)
        return if (age in 0..VALID_FOR_MS) store.getString(territoryKey + address, null) else null
    }

    companion object {
        /** Una hora, en milisegundos. */
        const val VALID_FOR_MS = 60 * 60 * 1_000L
    }
}
