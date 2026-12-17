package com.raiz.app.data.stellar

import androidx.credentials.exceptions.NoCredentialException
import com.raiz.app.data.model.RaizErrorCode
import com.soneso.stellar.sdk.smartaccount.core.CredentialException
import com.soneso.stellar.sdk.smartaccount.core.IndexerException
import com.soneso.stellar.sdk.smartaccount.core.WalletException
import com.soneso.stellar.sdk.smartaccount.core.WebAuthnException

/**
 * El código de lo que lanza el SDK al crear la wallet con passkey o al iniciar sesión.
 *
 * Lo que pasa en el selector llega envuelto: cancelarlo, o no tener ninguna passkey de RAÍZ, es la causa de
 * un "registro fallido" o de una "autenticación fallida". Por eso se miran primero las causas.
 *
 * `NOT_FOUND` es que no hay una wallet a la que entrar: el teléfono no tiene passkeys de RAÍZ, o la elegida no
 * tiene smart account (es de otro entorno o el contrato ya no está). La pantalla de inicio de sesión lo usa
 * para ofrecer "Crear cuenta".
 */
internal fun passkeyErrorCode(e: Exception): RaizErrorCode {
    val causes = generateSequence<Throwable>(e) { it.cause }.take(MAX_CAUSES).toList()
    return when {
        causes.any { it is WebAuthnException.Cancelled } -> RaizErrorCode.PASSKEY_CANCELLED
        causes.any { it is NoCredentialException } -> RaizErrorCode.NOT_FOUND
        e is WebAuthnException.NotSupported -> RaizErrorCode.PASSKEY_UNSUPPORTED
        e is WebAuthnException.AuthenticationFailed -> RaizErrorCode.UNAUTHORIZED
        e is WalletException.NotFound || e is CredentialException.NotFound -> RaizErrorCode.NOT_FOUND
        e is CredentialException.DeploymentFailed || e is IndexerException -> RaizErrorCode.NETWORK_ERROR
        else -> RaizErrorCode.UNKNOWN
    }
}

/** Más de las que envuelve la biblioteca, que son dos. */
private const val MAX_CAUSES = 5
