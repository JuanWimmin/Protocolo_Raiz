package com.raiz.app.ui.governance

import android.util.Log
import com.raiz.app.data.chain.GovernanceClient
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.model.v2.Credential
import com.raiz.app.data.wallet.SignerWallet

/** De dónde sale el territorio de una wallet en la gobernanza (C5). */
internal sealed interface Residency {
    /** La credencial está en la red: manda ella. */
    data class OnChain(val credential: Credential) : Residency

    /**
     * La red aún no muestra la credencial, pero la wallet canjeó su código en este teléfono hace una
     * hora o menos (`SignerWallet.redeemedTerritory`): vale el territorio que confirmó el relayer. No
     * vota ni crea con él: solo enseña lo que hay. Pasada la hora manda la red (C6).
     */
    data class Redeemed(val territoryId: String) : Residency

    /** Sin credencial ni canje: se invita a canjear el código de invitación. */
    data object None : Residency

    /** No se pudo saber: [code] dice por qué. */
    data class Unknown(val code: RaizErrorCode) : Residency
}

/**
 * La residencia de [address]: su credencial en Governance v2 (`get_credential`); si no se ve, el
 * territorio que canjeó en este teléfono en la última hora, y si tampoco, ninguna. Si la red y el canje
 * no coinciden, manda la red.
 */
internal suspend fun resolveResidency(governance: GovernanceClient, wallet: SignerWallet, address: String): Residency =
    when (val read = governance.getCredential(address)) {
        is RaizResult.Success -> {
            val redeemed = wallet.redeemedTerritory(address)
            if (redeemed != null && !redeemed.equals(read.data.territoryId, ignoreCase = true)) {
                Log.w(TAG, "el territorio del canje no es el de la credencial: manda la credencial")
            }
            Residency.OnChain(read.data)
        }
        is RaizResult.Error -> {
            val redeemed = wallet.redeemedTerritory(address)
            when {
                redeemed != null -> Residency.Redeemed(redeemed.lowercase())
                read.code == RaizErrorCode.NOT_A_RESIDENT -> Residency.None
                else -> Residency.Unknown(read.code)
            }
        }
    }

private const val TAG = "RAIZ"
