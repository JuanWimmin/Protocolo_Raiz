package com.raiz.app.data.stellar

import android.util.Log
import com.raiz.app.data.chain.GovernanceClient
import com.raiz.app.data.chain.PoolClient
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.model.RoleContext
import com.raiz.app.data.model.UserRole
import com.raiz.app.data.wallet.SignerWallet
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Detecta el rol de una wallet consultando los contratos de v2 (C6):
 *
 *   1. ¿Tiene su credencial en Governance (`get_credential`)? → RESIDENT (priorizado). Si la red no la
 *      muestra, vale el canje hecho en este teléfono hace una hora o menos
 *      ([SignerWallet.redeemedTerritory]); en cuanto se ve, manda la de la red.
 *   2. ¿El Pool la tiene registrada (`get_merchant`)? → MERCHANT, sin recorrer los territorios.
 *   3. Si nada → TOURIST, un pagador.
 *
 * Lo que contestó la red se guarda en memoria para no volver a preguntar por la misma wallet. No se
 * guarda lo que puede cambiar solo: el canje, que caduca, ni un "pagador" que salió de no poder leer.
 */
@Singleton
class RoleResolver @Inject constructor(
    private val governance: GovernanceClient,
    private val pool: PoolClient,
    private val wallet: SignerWallet,
) {
    private val cache = mutableMapOf<String, RoleContext>()

    suspend fun resolve(address: String): RoleContext {
        cache[address]?.let { return it }

        // 1. ¿Es residente?
        val notResident = when (val read = governance.getCredential(address)) {
            is RaizResult.Success -> return remember(address, inTerritory(UserRole.RESIDENT, read.data.territoryId))
            is RaizResult.Error -> read.code == RaizErrorCode.NOT_A_RESIDENT
        }
        wallet.redeemedTerritory(address)?.let { return inTerritory(UserRole.RESIDENT, it.lowercase()) }

        // 2. ¿Es comerciante?
        val notMerchant = when (val read = pool.getMerchant(address)) {
            is RaizResult.Success -> return remember(address, inTerritory(UserRole.MERCHANT, read.data.territoryId))
            is RaizResult.Error -> read.code == RaizErrorCode.MERCHANT_NOT_FOUND
        }

        // 3. Por defecto. Solo se recuerda si la red contestó que no es ninguna de las dos.
        val payer = RoleContext(role = UserRole.TOURIST)
        if (notResident && notMerchant) return remember(address, payer)
        Log.w(TAG, "Rol sin confirmar: alguna lectura falló; entra como TOURIST y se volverá a preguntar")
        return payer.copy(confirmed = false)
    }

    /** Forzar invalidación de cache (p.ej. tras logout o swap de wallet). */
    fun invalidate() {
        cache.clear()
    }

    private fun remember(address: String, context: RoleContext): RoleContext {
        Log.i(TAG, "Rol detectado: ${context.role}")
        cache[address] = context
        return context
    }

    /** El rol en su territorio, con el nombre que trae la cadena o, sin él, el principio del identificador. */
    private suspend fun inTerritory(role: UserRole, territoryId: String): RoleContext {
        val name = pool.getTerritory(territoryId).getOrNull()?.name?.ifBlank { null }
        return RoleContext(role, barrioId = territoryId, barrioName = name ?: (territoryId.take(8) + "…"))
    }

    private companion object {
        const val TAG = "RAIZ"
    }
}
