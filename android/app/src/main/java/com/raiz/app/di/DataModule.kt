package com.raiz.app.di

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import com.raiz.app.data.relayer.relayerHttpConfig
import com.raiz.app.data.invite.ResidencyStore
import com.raiz.app.data.invite.WalletResidencyStore
import com.raiz.app.data.log.AppLog
import io.ktor.serialization.kotlinx.json.json
import javax.inject.Named
import javax.inject.Singleton
import kotlinx.serialization.json.Json

/**
 * Módulo Hilt para la capa data.
 *
 * DeploymentsLoader, SorobanClient y WalletManager se resuelven directamente
 * desde sus `@Inject constructor` + `@Singleton`, no necesitan @Provides.
 *
 * Aquí sí caben provisiones que no se pueden inyectar por constructor, como
 * el HttpClient del relayer admin (D1 del SOW, ver data/relayer/RelayerClient.kt).
 */
@Module
@InstallIn(SingletonComponent::class)
object DataModule {

    /** El registro de la app: Logcat, detrás de [AppLog] para que los tests puedan leer lo que se escribe. */
    @Provides
    fun provideAppLog(): AppLog = AppLog.Logcat

    /** Lo que el canje del código de invitación usa de la wallet (`ui/invite/`). */
    @Provides
    fun provideResidencyStore(impl: WalletResidencyStore): ResidencyStore = impl

    /**
     * HttpClient dedicado a `raiz-relayer` (registro de comercios, canje de
     * invitaciones por la credencial de residente, faucet y vault firmados
     * server-side — ver `data/relayer/RelayerClient.kt` y `raiz-relayer/README.md`).
     *
     * Se distingue con `@Named("relayer")` porque no es el mismo cliente que usa
     * el Stellar SDK internamente para Horizon/RPC (ese lo trae el SDK, no lo
     * proveemos nosotros).
     *
     * Engine **CIO**: mismo que arrastra el Stellar SDK. Conscrypt ya se instala
     * como provider TLS preferido en `RaizApplication.onCreate()`, así que este
     * cliente lo hereda automáticamente sin configuración adicional aquí.
     *
     * El resto de la configuración (JSON, `expectSuccess = false` y el timeout de
     * 95 s) está en [relayerHttpConfig], que comparten los tests de privacidad: lo
     * que ellos miran es lo que sale de la app.
     */
    @Provides
    @Singleton
    @Named("relayer")
    fun provideRelayerHttpClient(): HttpClient = HttpClient(CIO) {
        relayerHttpConfig()
    }

    /**
     * HttpClient dedicado al anchor de prueba del SDF (SEP-1/10/24, D3 del SOW — ver
     * `data/anchor/AnchorClient.kt`). Es un cliente DISTINTO del `@Named("relayer")`:
     * el relayer encola una única tx admin y puede tardar hasta 95 s; el anchor de
     * prueba (`testanchor.stellar.org`) responde a cada request (toml, SEP-10, SEP-24)
     * en segundos — la espera larga del flujo de depósito es el POLLING de
     * `AnchorClient.pollDeposit` (varias requests cortas de estado), no una request
     * individual larga, así que un timeout corto por request no rompe el flujo.
     *
     * `expectSuccess = false`: `AnchorClient` decide el mapeo de error a partir de las
     * excepciones tipadas que lanza el SDK Soneso (`Sep24*Exception`, `WebAuthException`)
     * según el status HTTP, no de una excepción genérica de Ktor por un 4xx/5xx.
     *
     * El `ContentNegotiation` JSON no lo usan `StellarToml`/`WebAuth`/`Sep24Service` del
     * SDK (decodifican a mano con su propio `Json` interno) — se instala igualmente por
     * si el propio `AnchorClient` necesita decodificar algo directamente en el futuro.
     */
    @Provides
    @Singleton
    @Named("anchor")
    fun provideAnchorHttpClient(): HttpClient = HttpClient(CIO) {
        expectSuccess = false
        install(ContentNegotiation) {
            json(Json { ignoreUnknownKeys = true; isLenient = true })
        }
        install(HttpTimeout) {
            requestTimeoutMillis = 30_000L
            connectTimeoutMillis = 15_000L
            socketTimeoutMillis = 30_000L
        }
    }
}
