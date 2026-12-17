package com.raiz.app.data.stellar

import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.model.RaizErrorCode
import com.soneso.stellar.sdk.smartaccount.core.WebAuthnException
import com.soneso.stellar.sdk.smartaccount.oz.AllowCredential
import com.soneso.stellar.sdk.smartaccount.oz.ConnectWalletResult
import com.soneso.stellar.sdk.smartaccount.oz.InMemoryStorageAdapter
import com.soneso.stellar.sdk.smartaccount.oz.OZSmartAccountConfig
import com.soneso.stellar.sdk.smartaccount.oz.OZSmartAccountKit
import com.soneso.stellar.sdk.smartaccount.oz.StoredSession
import com.soneso.stellar.sdk.smartaccount.oz.WebAuthnAuthenticationResult
import com.soneso.stellar.sdk.smartaccount.oz.WebAuthnProvider
import com.soneso.stellar.sdk.smartaccount.oz.WebAuthnRegistrationResult
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.Base64
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Volver a entrar a una wallet passkey desde un teléfono que no guarda cuál es, con la biblioteca de verdad.
 * El selector de passkeys, el RPC y el buscador de wallets son de mentira y están en este ordenador.
 */
class PasskeySignInTest {

    private val network = FakeNetwork()
    private val passkey = FakePasskey()
    private val storage = InMemoryStorageAdapter()

    private val kit = OZSmartAccountKit.create(
        OZSmartAccountConfig.Builder(
            rpcUrl = "${network.url}/rpc",
            networkPassphrase = "Test SDF Network ; September 2015",
            accountWasmHash = "00".repeat(32),
            webauthnVerifierAddress = V2Fixtures.POOL,
        ).relayerUrl(network.url).indexerUrl(network.url).webauthnProvider(passkey).storage(storage).build(),
    )

    @After
    fun close() = network.close()

    /** Entra como la app y dice a qué wallet llegó, o con qué código acabó. */
    private fun signIn(): Any = runBlocking { outcomeOf { kit.signInWithAnyPasskey().contractId } }

    private suspend fun outcomeOf(operation: suspend () -> Any): Any = try {
        operation()
    } catch (e: Exception) {
        passkeyErrorCode(e)
    }

    @Test
    fun `la direccion de la wallet sale de la passkey`() = runBlocking {
        // Una wallet desechable que creó la biblioteca en testnet el 17-dic-2026.
        assertEquals(WALLET, kit.passkeyWalletAddress(CREDENTIAL))
    }

    @Test
    fun `en una app recien instalada se pide la passkey, vale cualquiera de RAIZ y se entra a su wallet`() {
        network.deployed += WALLET
        assertEquals(WALLET, signIn())
        assertEquals(listOf<List<AllowCredential>?>(null), passkey.requests)
        assertEquals("si la wallet está en la red, no se pregunta a nadie por ella", 0, network.lookups)
    }

    @Test
    fun `tras cerrar la sesion se vuelve a pedir, aunque la biblioteca conserve la suya`() {
        network.deployed += WALLET
        val now = System.currentTimeMillis()
        runBlocking { storage.saveSession(StoredSession(CREDENTIAL, WALLET, connectedAt = now, expiresAt = now + ONE_DAY_MS)) }
        assertEquals(WALLET, signIn())
        assertEquals(1, passkey.requests.size)
    }

    @Test
    fun `una passkey sin wallet lo dice`() {
        assertEquals(RaizErrorCode.NOT_FOUND, signIn())
        assertEquals(1, network.lookups)
    }

    @Test
    fun `la wallet que diga el buscador no vale si no es la de la passkey`() {
        // La de la passkey no está en la red, y el buscador contesta con una o varias de otras personas, que sí están.
        network.deployed += listOf(V2Fixtures.POOL, V2Fixtures.BLEND_POOL)
        network.index += V2Fixtures.POOL
        assertEquals(RaizErrorCode.NOT_FOUND, signIn())
        network.index += V2Fixtures.BLEND_POOL
        assertEquals(RaizErrorCode.NOT_FOUND, signIn())
        assertEquals(2, network.lookups)
    }

    @Test
    fun `con la wallet guardada se conecta a ella sin pedir la passkey`() {
        network.deployed += WALLET
        val connected = runBlocking { kit.reconnect(CREDENTIAL, WALLET) }
        assertEquals(ConnectWalletResult.Connected(CREDENTIAL, WALLET, restoredFromSession = false), connected)
        assertEquals(emptyList<List<AllowCredential>?>(), passkey.requests)
    }

    @Test
    fun `cancelar dice que se cancelo, al entrar y al crear la wallet`() {
        passkey.cancels = true
        assertEquals(RaizErrorCode.PASSKEY_CANCELLED, signIn())
        val created = runBlocking {
            outcomeOf { kit.walletOperations.createWallet(userName = "RAIZ", autoSubmit = true, autoFund = false, nativeTokenContract = "") }
        }
        assertEquals(RaizErrorCode.PASSKEY_CANCELLED, created)
        assertNull("no se guarda ninguna sesión", runBlocking { storage.getSession() })
    }

    /** El selector de passkeys: enseña las de RAÍZ, y la persona elige la de [CREDENTIAL] o cancela. */
    private class FakePasskey : WebAuthnProvider {
        var cancels = false

        /** Las credenciales que admitía cada petición. `null`: cualquiera del dominio. */
        val requests = mutableListOf<List<AllowCredential>?>()

        override suspend fun register(challenge: ByteArray, userId: ByteArray, userName: String): WebAuthnRegistrationResult =
            throw WebAuthnException.Cancelled()

        override suspend fun authenticate(challenge: ByteArray, allowCredentials: List<AllowCredential>?): WebAuthnAuthenticationResult {
            requests += allowCredentials
            if (cancels) throw WebAuthnException.Cancelled()
            return WebAuthnAuthenticationResult(Base64.getUrlDecoder().decode(CREDENTIAL), ByteArray(37), "{}".toByteArray(), ByteArray(64))
        }
    }

    /** Un RPC que conoce los contratos de [deployed] y un buscador que contesta con los de [index]. */
    private class FakeNetwork : AutoCloseable {
        val deployed = mutableSetOf<String>()
        val index = mutableListOf<String>()
        var lookups = 0

        private val server = ServerSocket().apply { bind(InetSocketAddress("localhost", 0)) }
        val url = "http://localhost:${server.localPort}"

        init {
            thread(isDaemon = true) {
                try {
                    while (true) server.accept().use(::answer)
                } catch (e: SocketException) {
                    // El test terminó y cerró el servidor.
                }
            }
        }

        override fun close() = server.close()

        private fun answer(socket: Socket) {
            val input = socket.getInputStream().buffered()
            val head = StringBuilder()
            while (!head.endsWith("\r\n\r\n")) head.append(input.read().also { if (it < 0) return }.toChar())
            val length = LENGTH.find(head)?.groupValues?.get(1)?.toInt() ?: 0
            val body = String(ByteArray(length) { input.read().toByte() })
            val answer = (if (head.startsWith("GET /api/lookup/")) lookup() else ledgerEntries(body)).toByteArray()
            socket.getOutputStream().apply {
                write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${answer.size}\r\nConnection: close\r\n\r\n".toByteArray())
                write(answer)
                flush()
            }
        }

        private fun lookup(): String {
            lookups++
            val contracts = index.joinToString {
                """{"contract_id":"$it","context_rule_count":1,"external_signer_count":1,"delegated_signer_count":0,""" +
                    """"native_signer_count":0,"first_seen_ledger":1,"last_seen_ledger":1,"context_rule_ids":[0]}"""
            }
            return """{"credentialId":"x","contracts":[$contracts],"count":${index.size}}"""
        }

        /** `getLedgerEntries` de la instancia de un contrato: tipo (4 bytes), clase de dirección (4) y contrato (32). */
        private fun ledgerEntries(body: String): String {
            val key = KEY.find(body)!!.groupValues[1]
            val contract = com.soneso.stellar.sdk.StrKey.encodeContract(Base64.getDecoder().decode(key).copyOfRange(8, 40))
            val entries = if (contract in deployed) """{"key":"$key","xdr":"AAAA","lastModifiedLedgerSeq":1,"liveUntilLedgerSeq":5000}""" else ""
            return """{"jsonrpc":"2.0","id":"${ID.find(body)!!.groupValues[1]}","result":{"entries":[$entries],"latestLedger":1000}}"""
        }
    }

    private companion object {
        const val CREDENTIAL = "s0kHk5z4HJozeOkxL8kpoVx5TicTQLH25TpKd0e8IvE"
        const val WALLET = "CCLCCBU2K6V6JWFGRIFSER2JQRRUOKX46TOKY476O2PFXFYIV7KDW76J"
        const val ONE_DAY_MS = 86_400_000L
        val LENGTH = Regex("content-length: *(\\d+)", RegexOption.IGNORE_CASE)
        val ID = Regex("\"id\"\\s*:\\s*\"([^\"]*)\"")
        val KEY = Regex("\"keys\"\\s*:\\s*\\[\\s*\"([^\"]+)\"")
    }
}
