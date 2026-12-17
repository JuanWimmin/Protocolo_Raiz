package com.raiz.app.data.stellar

import com.raiz.app.data.model.RaizErrorCode
import com.soneso.stellar.sdk.smartaccount.core.CredentialException
import com.soneso.stellar.sdk.smartaccount.core.IndexerException
import com.soneso.stellar.sdk.smartaccount.core.WebAuthnException

/**
 * El código de lo que lanza el SDK al crear la wallet con passkey o al iniciar sesión.
 *
 * `NOT_FOUND` es que el indexador no tiene un smart account para esa passkey: es de otro entorno o el
 * contrato ya no está. La pantalla de inicio de sesión lo usa para ofrecer "Crear cuenta".
 */
internal fun passkeyErrorCode(e: Exception): RaizErrorCode = when (e) {
    is WebAuthnException.Cancelled -> RaizErrorCode.PASSKEY_CANCELLED
    is WebAuthnException.NotSupported -> RaizErrorCode.PASSKEY_UNSUPPORTED
    is WebAuthnException.AuthenticationFailed -> RaizErrorCode.UNAUTHORIZED
    is CredentialException.NotFound -> RaizErrorCode.NOT_FOUND
    is CredentialException.DeploymentFailed, is IndexerException -> RaizErrorCode.NETWORK_ERROR
    else -> RaizErrorCode.UNKNOWN
}
