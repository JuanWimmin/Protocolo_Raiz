package com.raiz.app.data.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET
import android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED
import com.raiz.app.data.pocket.MemoryLog
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowConnectivityManager
import org.robolectric.shadows.ShadowNetworkCapabilities

/** Cuándo hay señal, según lo que dice Android. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class ConnectivityMonitorTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val networks = context.getSystemService(ConnectivityManager::class.java)
    private val monitor = ConnectivityMonitor(context, MemoryLog())

    private fun capabilities(vararg granted: Int): NetworkCapabilities =
        ShadowNetworkCapabilities.newInstance().also { all -> granted.forEach { shadowOf(all).addCapability(it) } }

    @Test
    fun `cuenta la red con la que se llega a internet, y avisa de los cambios`() = runTest(UnconfinedTestDispatcher()) {
        val network: Network = checkNotNull(networks.activeNetwork)
        shadowOf(networks).setNetworkCapabilities(network, capabilities(NET_CAPABILITY_INTERNET, NET_CAPABILITY_VALIDATED))
        val seen = mutableListOf<Boolean>()
        val watching = launch { monitor.online.collect { seen += it } }
        assertEquals("lo de ahora", listOf(true), seen)

        val callback = shadowOf(networks).networkCallbacks.single()
        callback.onCapabilitiesChanged(network, capabilities(NET_CAPABILITY_INTERNET, NET_CAPABILITY_VALIDATED))
        assertEquals("lo mismo no se repite", listOf(true), seen)
        callback.onCapabilitiesChanged(network, capabilities(NET_CAPABILITY_INTERNET))
        assertEquals("un wifi sin salida no es señal", listOf(true, false), seen)
        callback.onCapabilitiesChanged(network, capabilities(NET_CAPABILITY_INTERNET, NET_CAPABILITY_VALIDATED))
        callback.onLost(network)
        assertEquals(listOf(true, false, true, false), seen)

        watching.cancel()
        assertEquals("al dejar de mirar se da de baja", 0, shadowOf(networks).networkCallbacks.size)
    }

    @Test
    fun `sin ninguna red tambien contesta`() = runTest(UnconfinedTestDispatcher()) {
        shadowOf(networks).setDefaultNetworkActive(false)
        shadowOf(networks).setActiveNetworkInfo(null)
        val seen = mutableListOf<Boolean>()
        val watching = launch { monitor.online.collect { seen += it } }
        assertEquals(listOf(false), seen)
        watching.cancel()
    }

    /** Pasa en algunos Android 11. Sin saber si hay señal, se intenta: lo peor es que falle la petición. */
    @Test
    @Config(shadows = [ClosedConnectivityManager::class])
    fun `si el telefono no deja preguntar por la red, la app sigue abierta y se intenta`() = runTest(UnconfinedTestDispatcher()) {
        val seen = mutableListOf<Boolean>()
        val watching = launch { monitor.online.collect { seen += it } }
        assertEquals(listOf(true), seen)
        watching.cancel()
    }

    @Implements(ConnectivityManager::class)
    class ClosedConnectivityManager : ShadowConnectivityManager() {
        @Implementation
        override fun getNetworkCapabilities(network: Network?): NetworkCapabilities = refused()

        @Implementation
        override fun registerDefaultNetworkCallback(callback: ConnectivityManager.NetworkCallback?) = refused()

        private fun refused(): Nothing = throw SecurityException("Package android does not belong to 10123")
    }
}
