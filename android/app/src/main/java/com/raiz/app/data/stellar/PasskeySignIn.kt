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
 * `fresh = true` es lo que hace que se pida. Con los valores por defecto, la biblioteca (Soneso 1.6.0) recupera su propia
 * sesión, que dura siete días y sobrevive a cerrar la de la app, y si no la hay devuelve `null`: quien reinstalaba la app no
 * podía volver a entrar.
 *
 * La dirección de una wallet sale de su passkey, y la biblioteca entra a ella si está en la red. Si no está, pregunta a un
 * buscador externo y da por buena la que le diga. Aquí esa no vale: sería la wallet de otra persona, y quien recibiera dinero
 * en ella lo perdería. Lanza [WalletException.NotFound] si la passkey no tiene wallet.
 */
internal suspend fun OZSmartAccountKit.signInWithAnyPasskey(): ConnectWalletResult.Connected {
    val found = walletOperations.connectWallet(ConnectWalletOptions(fresh = true))
    if (found is ConnectWalletResult.Connected && found.contractId == passkeyWalletAddress(found.credentialId)) return found
    throw WalletException.NotFound("la passkey elegida no tiene wallet en esta red (${found?.javaClass?.simpleName})", null)
}

/** La dirección de la wallet de la passkey [credentialId], como la calcula la biblioteca al crearla. */
internal suspend fun OZSmartAccountKit.passkeyWalletAddress(credentialId: String): String =
    SmartAccountUtils.deriveContractAddress(
        Base64.getUrlDecoder().decode(credentialId),
        config.effectiveDeployer().getAccountId(),
        config.networkPassphrase,
    )
