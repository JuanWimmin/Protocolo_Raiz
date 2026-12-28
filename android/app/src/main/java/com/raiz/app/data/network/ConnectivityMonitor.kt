package com.raiz.app.data.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET
import android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED
import com.raiz.app.data.log.AppLog
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

/** ¿Hay señal? Solo cuenta una red con la que Android ha llegado a internet: un wifi sin salida no sirve para pagar. */
class ConnectivityMonitor @Inject constructor(
    @ApplicationContext private val context: Context,
    private val log: AppLog,
) {
    /** Lo de ahora, y cada cambio. */
    val online: Flow<Boolean> = callbackFlow {
        val networks = context.getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                trySend(capabilities.reachInternet())
            }

            override fun onLost(network: Network) {
                trySend(false)
            }
        }
        val listening = try {
            // Antes de registrarse: sin ninguna red, Android no llama a nada, y lo que diga después es más nuevo que esto.
            trySend(networks.getNetworkCapabilities(networks.activeNetwork)?.reachInternet() == true)
            networks.registerDefaultNetworkCallback(callback)
            true
        } catch (e: RuntimeException) {
            // Hay teléfonos en que falla. La app se tiene que abrir igual, y sin saber si hay señal es mejor intentarlo.
            log.w("red: el teléfono no dice si hay señal (${e.javaClass.simpleName})")
            trySend(true)
            false
        }
        awaitClose { if (listening) networks.unregisterNetworkCallback(callback) }
    }.distinctUntilChanged()

    private fun NetworkCapabilities.reachInternet() = hasCapability(NET_CAPABILITY_INTERNET) && hasCapability(NET_CAPABILITY_VALIDATED)
}
