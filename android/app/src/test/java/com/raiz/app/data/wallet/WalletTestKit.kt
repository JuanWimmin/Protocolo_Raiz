package com.raiz.app.data.wallet

/**
 * La wallet del teléfono, de mentira (C5): quién firma (una cuenta `G…` o la costura del kit de una
 * wallet passkey) y el territorio que cada dirección canjeó con su invitación en este teléfono.
 */
class FakeSignerWallet(
    private val signer: WalletSigner?,
    private val redeemed: Map<String, String> = emptyMap(),
) : SignerWallet {
    override suspend fun signer(): WalletSigner? = signer

    override fun redeemedTerritory(address: String): String? = redeemed[address]
}
