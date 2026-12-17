package com.raiz.app.data.stellar

import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.model.UserRole
import com.raiz.app.data.model.WalletAuthMethod
import com.raiz.app.data.model.WalletState
import com.soneso.stellar.sdk.KeyPair
import com.soneso.stellar.sdk.sep.sep05.Mnemonic
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException

/**
 * Custodia de claves de la wallet del turista.
 *
 * Orden de resolución de "qué wallet usar":
 *   1. La guardada en SecureWalletStore (crear/importar desde WelcomeScreen).
 *   2. Placeholder (no firmable, solo lectura).
 *
 * Métodos públicos clave:
 *   - hasUsableWallet() — sync — ¿la app puede ofrecer la home directo?
 *   - currentAccountId() — sync — public key del wallet activo (null si no hay).
 *   - currentKeyPair() — suspend — KeyPair firmable (null si no hay).
 *   - currentWallet() — sync — WalletState placeholder con publicKey real.
 *
 * Los métodos suspend solo se llaman para firmar; los sync para inicializar
 * UI y observar balances vía Horizon.
 */
@Singleton
class WalletManager @Inject constructor(
    private val store: SecureWalletStore,
) {

    /**
     * ¿Hay una wallet guardada (seed BIP-39 o passkey)? Sin ella, un usuario
     * nuevo pasa por el onboarding completo (Welcome → crear/importar → elegir
     * rol) y entra con las pantallas de su rol.
     */
    fun hasUsableWallet(): Boolean =
        store.hasStoredWallet() ||
        store.hasStoredPasskeyWallet()

    /**
     * Public key / address activo en este momento (sync).
     * Prioridad: seed guardada > passkey guardada (C...) > null.
     *
     * NOTA: Para wallets passkey este método retorna una dirección C...
     * (contrato Soroban), no un G... clásico. Los callers que asuman G...
     * deben verificar [WalletAuthMethod] antes de usarlo.
     */
    fun currentAccountId(): String? {
        store.storedAccountId()?.let { return it }
        store.storedPasskeyContractId()?.let { return it }
        return null
    }

    /** true si la wallet activa es un smart account (passkey). */
    fun isPasskeyWallet(): Boolean =
        !store.hasStoredWallet() && store.hasStoredPasskeyWallet()

    /**
     * Estado base del wallet activo. Los balances/puntos los llena el
     * ViewModel via Horizon + Rewards; aquí solo nos importa el publicKey.
     */
    fun currentWallet(): WalletState = WalletState(
        publicKey = currentAccountId() ?: PLACEHOLDER_ACCOUNT,
        usdcBalanceStroops = null,
        xlmBalanceStroops = 100_000_000_000L,
        points = null,
        authMethod = when {
            store.hasStoredPasskeyWallet() && !store.hasStoredWallet() -> WalletAuthMethod.PASSKEY
            else -> WalletAuthMethod.SEED_PHRASE
        },
    )

    /**
     * KeyPair firmable de la seed guardada; null si no hay (una wallet passkey
     * no tiene KeyPair). Suspend porque deriva criptografía.
     */
    suspend fun currentKeyPair(): KeyPair? {
        store.storedSeedPhrase()?.let { phrase ->
            return runCatching {
                Mnemonic.from(phrase).use { it.getKeyPair(0) }
            }.getOrNull()
        }
        return null
    }

    // ── Crear / importar / borrar ─────────────────────────────────────────

    /** Genera una nueva seed phrase de 12 palabras BIP-39. */
    suspend fun generateSeedPhrase(): RaizResult<List<String>> = runCatching {
        Mnemonic.generate12WordsMnemonic().split(" ")
    }.fold(
        onSuccess = { RaizResult.Success(it) },
        onFailure = { RaizResult.Error(RaizErrorCode.UNKNOWN, it.message ?: "generate failed") },
    )

    /**
     * Crea una wallet desde una seed phrase y la persiste en el dispositivo.
     * La phrase puede venir de generateSeedPhrase() (crear) o del usuario
     * tipeando 12 palabras (importar).
     */
    suspend fun saveWallet(words: List<String>): RaizResult<WalletState> {
        val phrase = words.joinToString(" ").trim()
        val accountId = when (val account = accountOfSeedPhrase(phrase)) {
            is RaizResult.Success -> account.data
            is RaizResult.Error -> return account
        }
        return runCatching {
            store.save(phrase, accountId)
            WalletState(
                publicKey = accountId,
                usdcBalanceStroops = null,
                xlmBalanceStroops = 0L,
                points = null,
                authMethod = WalletAuthMethod.SEED_PHRASE,
            )
        }.fold(
            onSuccess = { RaizResult.Success(it) },
            // La frase ya es válida: lo que falló es guardarla en el almacén cifrado.
            onFailure = {
                RaizResult.Error(RaizErrorCode.UNKNOWN, "no se pudo guardar la wallet (${it.javaClass.simpleName})")
            },
        )
    }

    /** Borra TODA la wallet guardada (seed + passkey) — efecto: la app vuelve a Welcome. */
    fun logout() {
        store.clear()
    }

    // ── Rol preferido del usuario ─────────────────────────────────────────

    /**
     * Persiste el rol elegido por el usuario (TOURIST / MERCHANT / RESIDENT).
     * La UI llama esto después de que el usuario pulsa "Soy turista", "Soy
     * comerciante" o "Soy residente" en el onboarding o en el perfil.
     * Delega en [SecureWalletStore.savePreferredRole].
     */
    fun setPreferredRole(role: UserRole) {
        store.savePreferredRole(role.name)
    }

    /**
     * Rol guardado, o null si el usuario no lo ha elegido todavía o se
     * hizo logout. Parsing null-safe: si el nombre guardado no coincide
     * con ningún enum (ej. migración de valores viejos), retorna null en
     * lugar de lanzar [IllegalArgumentException].
     */
    fun preferredRole(): UserRole? {
        val name = store.preferredRole() ?: return null
        return runCatching { UserRole.valueOf(name) }.getOrNull()
    }

    // ── Territorio de la credencial de residente ──────────────────────────

    /**
     * Guarda el territorio (hex) de la credencial de residente de [address], el que confirmó el
     * relayer al canjear su código de invitación (`ui/invite/`). Lo lee ProposalsScreen.
     * Delega en [SecureWalletStore.saveResidentTerritory].
     */
    fun saveResidentTerritory(address: String, territoryId: String) = store.saveResidentTerritory(address, territoryId)

    /**
     * El territorio canjeado por [address] hace una hora o menos, o null: lo que vale como respaldo de
     * su residencia mientras la red no muestra la credencial. Lo usan el rol de la wallet y la
     * gobernanza, por `SignerWallet.redeemedTerritory`. Delega en
     * [SecureWalletStore.recentResidentTerritory].
     */
    fun recentResidentTerritory(address: String): String? = store.recentResidentTerritory(address)

    /** El territorio de la credencial de [address] guardado al canjear, o null si no canjeó. */
    fun residentTerritory(address: String): String? = store.residentTerritory(address)

    // ── Passkey ───────────────────────────────────────────────────────────
    //
    // La creación de la smart wallet passkey vive en PasskeyWalletManager
    // (com.raiz.app.data.stellar.PasskeyWalletManager). Requiere un Activity
    // como contexto porque el Credential Manager de Android necesita una
    // Activity para mostrar el selector de passkey.
    //
    // WalletManager conserva el método stub por compatibilidad con el
    // contrato documentado; las pantallas de UI usan PasskeyWalletManager
    // directamente.
    //
    // TODO para pago end-to-end via passkey:
    //   1. Conectar la smart wallet existente: OZWalletOperations.connectWallet()
    //   2. Firmar transacciones: OZTransactionOperations.executeAndSubmit() /
    //      contractCall() — en lugar del KeyPair.sign() actual de SorobanClient.
    //   3. El saldo USDC del C... se lee via SAC (Stellar Asset Contract) en lugar
    //      de la Horizon accounts API que usa HorizonStream (que asume G...).

    @Suppress("UNUSED_PARAMETER")
    suspend fun createWithPasskey(): RaizResult<WalletState> {
        // Esta función se mantiene por interfaz; la UI debe usar PasskeyWalletManager.
        return RaizResult.Error(
            code = RaizErrorCode.UNKNOWN,
            message = "Usa PasskeyWalletManager.createSmartWallet(activity) desde la UI.",
        )
    }

    // Los flujos admin (faucet, registro de comercio, soulbound, vault) viven
    // en el relayer (data/relayer/RelayerClient) desde 0.2.0: el APK ya no
    // lleva autoridad admin ni el KeyPair del admin del protocolo.

    private companion object {
        /** Placeholder si no hay wallet alguna — fuerza al Welcome. */
        const val PLACEHOLDER_ACCOUNT = "GAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAWHF"
    }
}

/** La cuenta `G…` de una frase BIP-39 (cuenta 0, SEP-5). El error nunca lleva la frase ni sus palabras. */
internal suspend fun accountOfSeedPhrase(phrase: String): RaizResult<String> = try {
    RaizResult.Success(Mnemonic.from(phrase).use { it.getKeyPair(0) }.getAccountId())
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    RaizResult.Error(RaizErrorCode.SEED_PHRASE_INVALID, "la frase no es BIP-39 (${e.javaClass.simpleName})")
}
