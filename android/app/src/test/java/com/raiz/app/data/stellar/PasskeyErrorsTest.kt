package com.raiz.app.data.stellar

import androidx.credentials.exceptions.NoCredentialException
import com.raiz.app.data.model.RaizErrorCode
import com.soneso.stellar.sdk.smartaccount.core.CredentialException
import com.soneso.stellar.sdk.smartaccount.core.IndexerException
import com.soneso.stellar.sdk.smartaccount.core.ValidationException
import com.soneso.stellar.sdk.smartaccount.core.WalletException
import com.soneso.stellar.sdk.smartaccount.core.WebAuthnException
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Lo que ve la persona cuando crear la wallet con passkey o iniciar sesión no termina, con las
 * excepciones de verdad del SDK. Cancelar y no tener passkeys piden cosas distintas, así que no
 * comparten el texto genérico.
 */
class PasskeyErrorsTest {

    @Test
    fun cadaExcepcionDelSdkTieneSuCodigo() {
        val expected = listOf(
            WebAuthnException.Cancelled() to RaizErrorCode.PASSKEY_CANCELLED,
            // Así llega lo que pasó en el selector: envuelto por la biblioteca.
            WebAuthnException.AuthenticationFailed("al entrar", WebAuthnException.Cancelled()) to RaizErrorCode.PASSKEY_CANCELLED,
            WebAuthnException.RegistrationFailed("al crear", WebAuthnException.Cancelled()) to RaizErrorCode.PASSKEY_CANCELLED,
            WebAuthnException.AuthenticationFailed(
                "al entrar",
                WebAuthnException.AuthenticationFailed("sin passkeys", NoCredentialException()),
            ) to RaizErrorCode.NOT_FOUND,
            WebAuthnException.NotSupported() to RaizErrorCode.PASSKEY_UNSUPPORTED,
            WebAuthnException.AuthenticationFailed("aserción", null) to RaizErrorCode.UNAUTHORIZED,
            WebAuthnException.RegistrationFailed("registro", null) to RaizErrorCode.UNKNOWN,
            // El inicio de sesión lo usa para ofrecer "Crear cuenta".
            WalletException.NotFound("sin smart account", null) to RaizErrorCode.NOT_FOUND,
            CredentialException.NotFound("sin smart account", null) to RaizErrorCode.NOT_FOUND,
            CredentialException.DeploymentFailed("despliegue", null) to RaizErrorCode.NETWORK_ERROR,
            IndexerException.RequestFailed("indexador", null) to RaizErrorCode.NETWORK_ERROR,
            ValidationException.InvalidInput("argumento", null) to RaizErrorCode.UNKNOWN,
            IllegalStateException("inesperado") to RaizErrorCode.UNKNOWN,
        )
        for ((exception, code) in expected) {
            assertEquals("$exception", code, passkeyErrorCode(exception))
        }
    }
}
