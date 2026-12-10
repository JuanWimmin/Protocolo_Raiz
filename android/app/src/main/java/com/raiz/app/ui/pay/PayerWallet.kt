package com.raiz.app.ui.pay

import android.app.Activity
import com.raiz.app.data.chain.KeyPairSigner
import com.raiz.app.data.chain.SmartAccountCaller
import com.raiz.app.data.chain.TxSigner
import com.raiz.app.data.security.AppLock
import com.raiz.app.data.stellar.PasskeyWalletManager
import com.raiz.app.data.stellar.WalletManager
import javax.inject.Inject

/** Quién paga: una cuenta `G…` que firma la transacción, o una wallet passkey `C…`. */
sealed interface Payer {
    /** La dirección del pagador: con ella se cotiza, y es el `payer` de `pay_merchant`. */
    val address: String

    /** Wallet de frase semilla (o la de demostración): la cuenta firma por la puerta de C1. */
    class Account(val signer: TxSigner) : Payer {
        override val address: String get() = signer.accountId
    }

    /**
     * Wallet passkey: el smart account [address] autoriza con su passkey, por el kit de smart
     * accounts. [open] da la costura sobre el kit para la Activity de la pantalla (el Credential
     * Manager la necesita), o `null` si no se puede.
     */
    class SmartAccount(
        override val address: String,
        private val open: (Activity?) -> SmartAccountCaller?,
    ) : Payer {
        fun caller(activity: Activity?): SmartAccountCaller? = open(activity)
    }
}

/** La wallet del teléfono, vista desde el pago. */
interface PayerWallet {
    /** El pagador de la wallet activa; `null` si no hay ninguna. */
    suspend fun payer(): Payer?

    /** Si el bloqueo de la app está activo: confirmar el pago pide biometría o PIN. */
    fun requiresUnlock(): Boolean
}

/**
 * La wallet de verdad. Una wallet passkey nunca firma con [WalletManager.currentKeyPair], que en un
 * build de depuración cae a la clave de demostración: paga solo por el kit.
 */
class DevicePayerWallet @Inject constructor(
    private val wallets: WalletManager,
    private val passkeys: PasskeyWalletManager,
    private val appLock: AppLock,
) : PayerWallet {

    override suspend fun payer(): Payer? {
        if (wallets.isPasskeyWallet()) {
            val address = wallets.currentAccountId() ?: return null
            return Payer.SmartAccount(address) { activity -> activity?.let { passkeys.smartAccountCaller(it) } }
        }
        val keyPair = wallets.currentKeyPair() ?: return null
        return Payer.Account(KeyPairSigner(keyPair))
    }

    override fun requiresUnlock(): Boolean = appLock.isActive()
}
