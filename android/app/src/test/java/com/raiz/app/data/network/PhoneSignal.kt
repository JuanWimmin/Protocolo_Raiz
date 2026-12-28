package com.raiz.app.data.network

import android.net.ConnectivityManager
import android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET
import android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities

/** Lo que Android le contesta a la app cuando pregunta si hay señal. Solo en tests con Robolectric. */
internal fun phoneHasSignal(reaches: Boolean) {
    val networks = RuntimeEnvironment.getApplication().getSystemService(ConnectivityManager::class.java)
    val capabilities = ShadowNetworkCapabilities.newInstance()
    if (reaches) listOf(NET_CAPABILITY_INTERNET, NET_CAPABILITY_VALIDATED).forEach { shadowOf(capabilities).addCapability(it) }
    shadowOf(networks).setNetworkCapabilities(networks.activeNetwork, capabilities)
}
