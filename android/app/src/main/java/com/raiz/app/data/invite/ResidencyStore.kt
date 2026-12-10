package com.raiz.app.data.invite

import com.raiz.app.data.stellar.RoleResolver
import com.raiz.app.data.stellar.WalletManager
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Lo que el canje del código de invitación necesita de la wallet: la dirección que recibe la
 * credencial y dónde guardar el territorio que confirmó el relayer. Es una interfaz para que el test
 * del ViewModel no necesite el almacén cifrado de Android.
 *
 * Nada de aquí recibe el código: no va al disco.
 */
interface ResidencyStore {
    /** La dirección de la wallet activa (`G…` o `C…`), o null si no hay ninguna. */
    fun activeAddress(): String?

    /** Guarda [territoryId] (hex de 64) como el territorio de la credencial de [address]. */
    fun saveResidentTerritory(address: String, territoryId: String)
}

/** El de la app: la wallet de [WalletManager]. */
@Singleton
class WalletResidencyStore @Inject constructor(
    private val walletManager: WalletManager,
    private val roleResolver: RoleResolver,
) : ResidencyStore {

    override fun activeAddress(): String? = walletManager.currentAccountId()

    override fun saveResidentTerritory(address: String, territoryId: String) {
        walletManager.saveResidentTerritory(address, territoryId)
        // El rol de la dirección cambió: el que el resolutor tuviera en caché ya no vale.
        roleResolver.invalidate()
    }
}
