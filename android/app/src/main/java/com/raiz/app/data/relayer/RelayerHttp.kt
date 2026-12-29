package com.raiz.app.data.relayer

import io.ktor.client.HttpClientConfig
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json

/**
 * La configuración del `HttpClient` del relayer, sin el motor: la usa `DataModule` con CIO y los
 * tests con `MockEngine`, para que lo que miran los tests (las cabeceras y los cuerpos que salen,
 * en `com.raiz.app.privacy`) sea lo que manda la app. No añade cabeceras propias: ni credenciales
 * (el relayer es público) ni nada que identifique el aparato.
 *
 * - `expectSuccess = false`: [RelayerClient] decide qué es un error a partir del sobre del relayer.
 * - El mismo `Json` con el que [RelayerClient] decodifica ([RelayerJson]).
 * - Timeout de **95 s**: el relayer encola una única transacción del operador a la vez, y cada
 *   tarea tiene un plazo interno de 70 s (`JOB_DEADLINE_MS`) más hasta 15 s de la petición al RPC
 *   que estuviera en vuelo (`RPC_REQUEST_TIMEOUT_MS`), con reintentos de propagación (ver
 *   `raiz-relayer/README.md`, variables de entorno). Un timeout de 30 s cortaría respuestas válidas:
 *   solo lo usa [RelayerClient.settleEnvelope], que tiene otro camino.
 */
fun HttpClientConfig<*>.relayerHttpConfig() {
    expectSuccess = false
    install(ContentNegotiation) {
        json(RelayerJson)
    }
    install(HttpTimeout) {
        requestTimeoutMillis = REQUEST_TIMEOUT_MS
        connectTimeoutMillis = CONNECT_TIMEOUT_MS
        socketTimeoutMillis = REQUEST_TIMEOUT_MS
    }
}

private const val REQUEST_TIMEOUT_MS = 95_000L
private const val CONNECT_TIMEOUT_MS = 15_000L
