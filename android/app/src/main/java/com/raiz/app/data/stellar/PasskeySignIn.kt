package com.raiz.app.data.stellar

import com.soneso.stellar.sdk.smartaccount.oz.OZWalletOperations.ConnectWalletOptions

/**
 * Con qué se vuelve a entrar a una wallet passkey.
 *
 * Con la credencial guardada en el teléfono, a su contrato, sin pedir nada: la passkey se pide al firmar. Sin
 * ella (app recién instalada, otro teléfono o sesión cerrada) se pide siempre, y eso lo hace `fresh`. Con los
 * valores por defecto la biblioteca no la pide: devuelve `null`, o recupera la sesión que ella misma guarda
 * siete días y que cerrar la sesión en la app no borra.
 */
internal fun passkeySignInOptions(credentialId: String?, contractId: String?): ConnectWalletOptions =
    if (credentialId != null && contractId != null) {
        ConnectWalletOptions(credentialId = credentialId, contractId = contractId, fresh = false, prompt = true)
    } else {
        ConnectWalletOptions(fresh = true)
    }
