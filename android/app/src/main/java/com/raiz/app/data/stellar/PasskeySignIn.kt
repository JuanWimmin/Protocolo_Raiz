package com.raiz.app.data.stellar

import com.soneso.stellar.sdk.smartaccount.core.SmartAccountUtils
import com.soneso.stellar.sdk.smartaccount.core.WalletException
import com.soneso.stellar.sdk.smartaccount.oz.ConnectWalletResult
import com.soneso.stellar.sdk.smartaccount.oz.OZSmartAccountKit
import com.soneso.stellar.sdk.smartaccount.oz.OZWalletOperations.ConnectWalletOptions
import java.util.Base64

/** Vuelve a la wallet que guarda el teléfono. No pide la passkey: se pide al firmar. */
internal suspend fun OZSmartAccountKit.reconnect(credentialId: String, contractId: String): ConnectWalletResult.Connected? =
    walletOperations.connectWallet(
        ConnectWalletOptions(credentialId = credentialId, contractId = contractId, fresh = false, prompt = true),
    ) as? ConnectWalletResult.Connected

/**
 * Pide una passkey de RAÍZ, la que elija la persona, y entra a su wallet. Sirve en un teléfono que no guarda cuál es.
 *
 * La dirección de una wallet sale de su passkey: se calcula y se entra a esa. `connectWallet` de la biblioteca (Soneso 1.6.0) no
 * sirve para esto. Con sus valores por defecto no pide la passkey. Con `fresh = true` la pide, pero si la wallet no está en la red
 * le pregunta a un buscador externo y da por buena la que conteste, que puede ser de otra persona.
 *
 * Lanza [WalletException.NotFound] si la passkey no tiene wallet en esta red.
 */
internal suspend fun OZSmartAccountKit.signInWithAnyPasskey(): ConnectWalletResult.Connected {
    val credentialId = walletOperations.authenticatePasskey().credentialId
    return reconnect(credentialId, passkeyWalletAddress(credentialId))
        ?: throw WalletException.NotFound("la passkey elegida no tiene wallet en esta red", null)
}

/** La dirección de la wallet de la passkey [credentialId], como la calcula la biblioteca al crearla. */
internal suspend fun OZSmartAccountKit.passkeyWalletAddress(credentialId: String): String =
    SmartAccountUtils.deriveContractAddress(
        Base64.getUrlDecoder().decode(credentialId),
        config.effectiveDeployer().getAccountId(),
        config.networkPassphrase,
    )
