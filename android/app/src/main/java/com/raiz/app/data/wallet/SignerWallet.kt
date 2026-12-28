package com.raiz.app.data.wallet

import android.app.Activity
import android.util.Log
import com.raiz.app.data.chain.KeyPairSigner
import com.raiz.app.data.chain.SmartAccountCaller
import com.raiz.app.data.chain.TxSigner
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.stellar.PasskeyWalletManager
import com.raiz.app.data.stellar.WalletManager
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Quién firma una operación con la wallet del teléfono (C5, a partir del pagador de C2):
 * - una cuenta `G…` (wallet de frase semilla) firma la transacción por la puerta de C1 ([TxSigner]);
 * - una wallet passkey es un smart account `C…`: autoriza con su passkey por el kit de smart
 *   accounts ([SmartAccountCaller]) y nunca firma con otra clave.
 *
 * Lo usan el pago (a través de `ui/pay/Payer`), la gobernanza y los premios, y lo puede usar el panel
 * para contar y ejecutar propuestas: cada cliente de `data/chain/` tiene las dos variantes de sus
 * escrituras, con los mismos argumentos.
 */
sealed interface WalletSigner {
    /** La dirección de la wallet: con ella se leen su credencial y sus puntos, y es la que autoriza. */
    val address: String

    /** Wallet de frase semilla: la cuenta firma por la puerta de C1. */
    class Account(val signer: TxSigner) : WalletSigner {
        override val address: String get() = signer.accountId
    }

    /**
     * Wallet passkey: el smart account [address] autoriza con su passkey, por el kit. [open] da la
     * costura sobre el kit para la Activity de la pantalla (el Credential Manager la necesita), o
     * `null` si no se puede.
     */
    class SmartAccount(
        override val address: String,
        private val open: (Activity?) -> SmartAccountCaller?,
    ) : WalletSigner {
        fun caller(activity: Activity?): SmartAccountCaller? = open(activity)
    }
}

/** La wallet del teléfono, vista desde las operaciones que se firman. */
interface SignerWallet {
    /** Quién firma con la wallet activa; `null` si no hay ninguna. */
    suspend fun signer(): WalletSigner?

    /** La dirección de la wallet activa, sin su clave: con una frase semilla, sacarla en cada mirada tarda. */
    suspend fun address(): String? = signer()?.address

    /**
     * El territorio (hexadecimal de 64) que confirmó el relayer cuando [address] canjeó su código de
     * invitación en este teléfono (`ui/invite/`), si fue hace una hora o menos; `null` si no lo canjeó
     * aquí o ya pasó esa hora. Solo sirve mientras la credencial no se ve en la red: si se ve, manda
     * la de la red, y pasada la hora, también.
     */
    fun redeemedTerritory(address: String): String?
}

/**
 * Una escritura con la wallet de este firmante: una cuenta `G…` la firma por la puerta
 * ([byAccount]); una wallet passkey, por el kit de su propio smart account ([bySmartAccount]). Sin el
 * kit (sin Activity, sin passkey guardada) o con el de otra cuenta, no se envía nada y el resultado
 * es `UNAUTHORIZED`: una wallet passkey nunca firma con otra clave.
 */
suspend fun <T> WalletSigner.authorize(
    activity: Activity?,
    byAccount: suspend (TxSigner) -> RaizResult<T>,
    bySmartAccount: suspend (SmartAccountCaller) -> RaizResult<T>,
): RaizResult<T> = when (this) {
    is WalletSigner.Account -> byAccount(signer)
    is WalletSigner.SmartAccount -> {
        val kit = caller(activity)?.takeIf { it.accountId == address }
        if (kit == null) {
            Log.w(TAG, "wallet passkey: no hay kit de su smart account (Activity: ${activity != null})")
            RaizResult.Error(RaizErrorCode.UNAUTHORIZED, NO_KIT)
        } else {
            bySmartAccount(kit)
        }
    }
}

/** Una escritura con la wallet activa en ese momento. Sin wallet no se envía nada y el resultado es `UNAUTHORIZED`. */
suspend fun <T> SignerWallet.authorize(
    activity: Activity?,
    byAccount: suspend (TxSigner) -> RaizResult<T>,
    bySmartAccount: suspend (SmartAccountCaller) -> RaizResult<T>,
): RaizResult<T> = signer()?.authorize(activity, byAccount, bySmartAccount)
    ?: RaizResult.Error(RaizErrorCode.UNAUTHORIZED, "no hay wallet con la que firmar")

/** El mensaje del error sin kit: va al registro, nunca a la pantalla. */
const val NO_KIT = "wallet passkey sin el kit de su smart account"

private const val TAG = "RAIZ"

/**
 * La wallet de verdad: [WalletManager] y [PasskeyWalletManager]. Una wallet passkey nunca pasa por
 * [WalletManager.currentKeyPair], que es la clave de la frase semilla: firma solo por el kit.
 *
 * El constructor principal recibe cada pieza por separado para que el test compruebe, sin el almacén
 * cifrado de Android, que la rama passkey no pide la clave de la frase semilla.
 */
class DeviceSignerWallet internal constructor(
    private val isPasskey: () -> Boolean,
    private val accountId: () -> String?,
    private val seedSigner: suspend () -> TxSigner?,
    private val kit: (Activity) -> SmartAccountCaller?,
    private val redeemed: (String) -> String?,
) : SignerWallet {

    @Inject
    constructor(wallets: WalletManager, passkeys: PasskeyWalletManager) : this(
        isPasskey = wallets::isPasskeyWallet,
        accountId = wallets::currentAccountId,
        // Sacar la clave de las 12 palabras tarda: en el hilo de la pantalla se notaría.
        seedSigner = { withContext(Dispatchers.Default) { wallets.currentKeyPair()?.let(::KeyPairSigner) } },
        kit = passkeys::smartAccountCaller,
        redeemed = wallets::recentResidentTerritory,
    )

    override suspend fun signer(): WalletSigner? {
        if (isPasskey()) {
            val address = accountId() ?: return null
            return WalletSigner.SmartAccount(address) { activity -> activity?.let(kit) }
        }
        return seedSigner()?.let { WalletSigner.Account(it) }
    }

    override suspend fun address(): String? = accountId()

    override fun redeemedTerritory(address: String): String? = redeemed(address)
}
