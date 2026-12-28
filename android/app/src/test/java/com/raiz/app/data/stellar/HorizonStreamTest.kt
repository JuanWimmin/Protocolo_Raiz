package com.raiz.app.data.stellar

import android.content.ContextWrapper
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Lo que se pide a Horizon por HTTP directo, contra un servidor de este ordenador. */
class HorizonStreamTest {
    private val horizon = HorizonStream(DeploymentsLoader(ContextWrapper(null)))

    /** [TM-PKT-217] Quien espera puede tener delante a quien paga. */
    @Test
    fun `lo que no contesta se puede dejar de esperar`() {
        // Acepta la conexión y no dice nada. El plazo de la petición son 10 segundos.
        ServerSocket(0, 1, InetAddress.getByName("localhost")).use { server ->
            val start = System.nanoTime()
            assertNull(runBlocking { withTimeoutOrNull(300) { horizon.fetchJson("http://localhost:${server.localPort}/accounts/x") } })
            val seconds = (System.nanoTime() - start) / 1e9
            assertTrue("esperó $seconds s", seconds < 5)
        }
    }

    @Test
    fun `lo que contesta, o por que no, llega a quien lo pidio`() = runBlocking<Unit> {
        LocalServer { path, _ -> """{"path":"$path"}""" }.use { server ->
            assertEquals("""{"path":"/accounts/x"}""", "${horizon.fetchJson("${server.url}/accounts/x")}")
        }
        val closed = ServerSocket(0, 1, InetAddress.getByName("localhost")).use { it.localPort }
        val failure = runCatching { horizon.fetchJson("http://localhost:$closed/accounts/x") }.exceptionOrNull()
        assertTrue("$failure", failure is java.io.IOException && failure !is SocketTimeoutException)
    }
}
