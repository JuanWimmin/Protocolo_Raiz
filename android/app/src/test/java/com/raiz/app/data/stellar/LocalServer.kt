package com.raiz.app.data.stellar

import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import kotlin.concurrent.thread
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Un servidor HTTP en este ordenador, que contesta con el JSON que devuelve [answer]; con `null`, corta. Lo necesita la
 * biblioteca de las passkeys: abre ella sus conexiones, y no admite un cliente de mentira.
 */
class LocalServer(private val answer: (path: String, body: String) -> String?) : AutoCloseable {
    private val server = ServerSocket().apply { bind(InetSocketAddress("localhost", 0)) }
    val url = "http://localhost:${server.localPort}"

    init {
        thread(isDaemon = true) {
            try {
                while (true) server.accept().use(::serve)
            } catch (e: SocketException) {
                // El test terminó y cerró el servidor.
            }
        }
    }

    override fun close() = server.close()

    private fun serve(socket: Socket) {
        val input = socket.getInputStream().buffered()
        val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n")) head.append(input.read().also { if (it < 0) return }.toChar())
        val length = LENGTH.find(head)?.groupValues?.get(1)?.toInt() ?: 0
        val body = String(ByteArray(length) { input.read().toByte() })
        val reply = answer(head.split(' ')[1], body)?.toByteArray() ?: return
        socket.getOutputStream().apply {
            write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${reply.size}\r\nConnection: close\r\n\r\n".toByteArray())
            write(reply)
            flush()
        }
    }

    companion object {
        private val LENGTH = Regex("content-length: *(\\d+)", RegexOption.IGNORE_CASE)

        /** La respuesta JSON-RPC a [body], con el `result` que devuelve [result] para ese método y esos parámetros. */
        fun rpc(body: String, result: (method: String, params: JsonObject?) -> String): String {
            val request = Json.parseToJsonElement(body).jsonObject
            val method = request.getValue("method").jsonPrimitive.content
            return """{"jsonrpc":"2.0","id":${request.getValue("id")},"result":${result(method, request["params"] as? JsonObject)}}"""
        }
    }
}
