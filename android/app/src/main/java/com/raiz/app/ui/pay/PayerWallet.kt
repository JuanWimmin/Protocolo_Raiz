package com.raiz.app.ui.pay

import android.app.Activity
import com.raiz.app.data.chain.SmartAccountCaller
import com.raiz.app.data.chain.TxSigner
import com.raiz.app.data.security.AppLock
import com.raiz.app.data.wallet.SignerWallet
import com.raiz.app.data.wallet.WalletSigner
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
 * La wallet de verdad. Quién firma lo decide [SignerWallet], el mismo que usan la gobernanza y los
 * premios: una wallet passkey nunca firma con `WalletManager.currentKeyPair()`, que en un build de
 * depuración cae a la clave de demostración; paga solo por el kit.
 */
class DevicePayerWallet @Inject constructor(
    private val wallet: SignerWallet,
    private val appLock: AppLock,
) : PayerWallet {

    override suspend fun payer(): Payer? = when (val signer = wallet.signer()) {
        is WalletSigner.Account -> Payer.Account(signer.signer)
        is WalletSigner.SmartAccount -> Payer.SmartAccount(signer.address, signer::caller)
        null -> null
    }

    override fun requiresUnlock(): Boolean = appLock.isActive()
}
