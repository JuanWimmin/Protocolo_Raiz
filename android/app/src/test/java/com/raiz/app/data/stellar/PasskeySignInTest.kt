package com.raiz.app.data.stellar

import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.model.RaizErrorCode
import com.soneso.stellar.sdk.smartaccount.core.WebAuthnException
import com.soneso.stellar.sdk.smartaccount.oz.AllowCredential
import com.soneso.stellar.sdk.smartaccount.oz.InMemoryStorageAdapter
import com.soneso.stellar.sdk.smartaccount.oz.OZSmartAccountConfig
import com.soneso.stellar.sdk.smartaccount.oz.OZSmartAccountKit
import com.soneso.stellar.sdk.smartaccount.oz.OZWalletOperations.ConnectWalletOptions
import com.soneso.stellar.sdk.smartaccount.oz.StoredSession
import com.soneso.stellar.sdk.smartaccount.oz.WebAuthnAuthenticationResult
import com.soneso.stellar.sdk.smartaccount.oz.WebAuthnProvider
import com.soneso.stellar.sdk.smartaccount.oz.WebAuthnRegistrationResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Volver a entrar a una wallet passkey, con la biblioteca de verdad y una persona que cancela en cuanto se le
 * pide la passkey: nada sale a la red.
 */
class PasskeySignInTest {

    private class CancellingPasskey : WebAuthnProvider {
        /** Las credenciales que admitía cada petición. `null`: cualquiera del dominio. */
        val requests = mutableListOf<List<AllowCredential>?>()

        override suspend fun register(challenge: ByteArray, userId: ByteArray, userName: String): WebAuthnRegistrationResult =
            throw WebAuthnException.Cancelled()

        override suspend fun authenticate(challenge: ByteArray, allowCredentials: List<AllowCredential>?): WebAuthnAuthenticationResult {
            requests += allowCredentials
            throw WebAuthnException.Cancelled()
        }
    }

    private val passkey = CancellingPasskey()
    private val storage = InMemoryStorageAdapter()

    private val wallets = OZSmartAccountKit.create(
        OZSmartAccountConfig.Builder(
            rpcUrl = NOWHERE,
            networkPassphrase = "Test SDF Network ; September 2015",
            accountWasmHash = "00".repeat(32),
            webauthnVerifierAddress = V2Fixtures.POOL,
        ).webauthnProvider(passkey).storage(storage).build(),
    ).walletOperations

    /** Entra como la app cuando el teléfono no guarda la credencial, y dice con qué código acabó. */
    private suspend fun signInWithoutCredential(): RaizErrorCode? =
        codeOf { wallets.connectWallet(passkeySignInOptions(null, null)) }

    private suspend fun codeOf(operation: suspend () -> Unit): RaizErrorCode? = try {
        operation()
        null
    } catch (e: Exception) {
        passkeyErrorCode(e)
    }

    @Test
    fun `en una app recien instalada se pide la passkey, y vale cualquiera de RAIZ`() = runTest {
        assertEquals(RaizErrorCode.PASSKEY_CANCELLED, signInWithoutCredential())
        assertEquals(listOf<List<AllowCredential>?>(null), passkey.requests)
    }

    @Test
    fun `tras cerrar la sesion se vuelve a pedir, aunque la biblioteca conserve la suya`() = runTest {
        val now = System.currentTimeMillis()
        storage.saveSession(StoredSession(CREDENTIAL, V2Fixtures.POOL, connectedAt = now, expiresAt = now + ONE_DAY_MS))
        assertEquals(RaizErrorCode.PASSKEY_CANCELLED, signInWithoutCredential())
        assertEquals(1, passkey.requests.size)
    }

    @Test
    fun `con la credencial guardada se conecta a su contrato`() {
        assertEquals(
            ConnectWalletOptions(credentialId = CREDENTIAL, contractId = V2Fixtures.POOL, fresh = false, prompt = true),
            passkeySignInOptions(CREDENTIAL, V2Fixtures.POOL),
        )
    }

    @Test
    fun `cancelar al crear la wallet dice que se cancelo`() = runTest {
        assertEquals(
            RaizErrorCode.PASSKEY_CANCELLED,
            codeOf { wallets.createWallet(userName = "RAIZ", autoSubmit = true, autoFund = false, nativeTokenContract = "") },
        )
    }

    private companion object {
        const val CREDENTIAL = "abcd"
        const val ONE_DAY_MS = 86_400_000L

        /** Un puerto local donde no escucha nadie. */
        const val NOWHERE = "http://localhost:9"
    }
}
