package com.raiz.app.data.pocket

import android.app.Activity
import com.raiz.app.data.chain.PocketClient
import com.raiz.app.data.chain.PocketOpening
import com.raiz.app.data.chain.PocketTerms
import com.raiz.app.data.chain.PoolClient
import com.raiz.app.data.chain.TxOutcome
import com.raiz.app.data.chain.toHex
import com.raiz.app.data.local.MerchantCache
import com.raiz.app.data.local.listMerchants
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.relayer.RelayerClient
import com.raiz.app.data.wallet.WalletSigner
import com.raiz.app.data.wallet.authorize
import java.security.SecureRandom
import javax.inject.Inject

/** Lo que separaría un bolsillo, según el contrato. Si no es [enough], el saldo no llega. */
data class OpeningQuote(val locked: Long, val enough: Boolean)

/**
 * Abrir un bolsillo, con señal. El dinero que se separa no se puede tocar en tres días, así que antes se comprueba que vaya a
 * servir para pagar. Y se separa una sola vez: una apertura de la que no se supo solo se repite con los mismos datos.
 */
class PocketOpener @Inject constructor(
    private val keys: EnvelopeKeys,
    private val deployment: PocketDeploymentSource,
    private val relayer: RelayerClient,
    private val pool: PoolClient,
    private val merchants: MerchantCache,
    private val contribution: ContributionCheck,
    private val clock: LedgerClock,
    private val signer: EnvelopeSigner,
    private val pocket: PocketClient,
    private val store: PocketStore,
) {
    /**
     * ¿Podría pagar [owner] con un bolsillo de ese tope? El teléfono tiene que poder con las llaves, el relayer tiene que atender
     * este contrato y firmar los recibos con una clave de las que trae la app, y los contratos tienen que cobrar el aporte que
     * calcula la app. De paso queda guardada la lista de comercios, para elegir uno cuando no haya señal.
     */
    suspend fun check(owner: String, cap: Long): RaizResult<Unit> {
        if (!keys.supported()) return RaizResult.Error(RaizErrorCode.PHONE_NOT_SUPPORTED, "este teléfono no puede con las llaves")
        val app = when (val loaded = deployment.load()) {
            is RaizResult.Success -> loaded.data
            is RaizResult.Error -> return loaded
        }
        when (val health = relayer.health()) {
            is RaizResult.Error -> return health
            is RaizResult.Success ->
                if (!app.servedBy(health.data)) return RaizResult.Error(RaizErrorCode.OFFLINE_PAYMENTS_OFF, "el relayer no lo atiende")
        }
        return when (val some = someMerchants()) {
            is RaizResult.Success -> contribution.beforeOpening(owner, some.data, cap)
            is RaizResult.Error -> some
        }
    }

    /** Lo que se separaría con [count] pagos de hasta [cap]. No crea llaves ni envía nada. */
    suspend fun quote(owner: String, cap: Long, count: Int): RaizResult<OpeningQuote> {
        val latest = when (val synced = clock.sync()) {
            is RaizResult.Success -> synced.data
            is RaizResult.Error -> return synced
        }
        val all = cost(owner, cap, count, latest)
        if (all is RaizResult.Error && all.code == RaizErrorCode.INSUFFICIENT_BALANCE && count > 1) {
            // Sin saldo para todos, el contrato no llega a decir la cifra. Pero dice la de uno, y todos cuestan lo mismo.
            return cost(owner, cap, count = 1, latest).map { OpeningQuote(Math.multiplyExact(it, count.toLong()), enough = false) }
        }
        return all.map { OpeningQuote(it, enough = true) }
    }

    /** El contrato no mira aquí si las llaves son de verdad: la cifra depende de cuántas son. */
    private suspend fun cost(owner: String, cap: Long, count: Int, latest: Long): RaizResult<Long> {
        val terms = PocketTerms(
            pocketId = ByteArray(32).also(SecureRandom()::nextBytes).toHex(),
            publicKeys = List(count) { NO_KEY },
            cap = cap,
            validUntil = latest + EnvelopeSigner.PAY_WINDOW,
            redeemUntil = latest + EnvelopeSigner.REDEEM_WINDOW,
            attestationHash = ByteArray(32).toHex(),
        )
        return when (val quote = pocket.quoteOpen(owner, terms)) {
            is RaizResult.Success -> quote.data?.let { RaizResult.Success(it) } ?: error("ese identificador se acaba de sacar al azar")
            is RaizResult.Error -> quote
        }
    }

    /**
     * Separa [locked], lo que enseñó la pantalla, para [count] pagos de hasta [cap]. Si se mandó y no se sabe si entró, el
     * bolsillo vuelve en [PocketStage.OPENING]. Un error quiere decir que no se separó nada.
     */
    suspend fun open(wallet: WalletSigner, activity: Activity?, cap: Long, count: Int, locked: Long): RaizResult<SavedPocket> {
        val checked = check(wallet.address, cap)
        if (checked is RaizResult.Error) return checked
        val latest = when (val synced = clock.sync()) {
            is RaizResult.Success -> synced.data
            is RaizResult.Error -> return synced
        }
        val saved = when (val created = signer.newPocket(wallet.address, cap, count, latest, locked)) {
            is RaizResult.Success -> created.data
            is RaizResult.Error -> return created
        }
        val sent = send(wallet, activity, saved)
        // Era la primera vez que se mandaba, y no salió.
        if (sent is RaizResult.Error) store.discard(saved)
        return sent
    }

    /**
     * Otra vez con una apertura de la que no se supo. Si había entrado, no se manda nada. Un error no quiere decir que la
     * primera no entrara: el bolsillo sigue guardado.
     */
    suspend fun resume(wallet: WalletSigner, activity: Activity?, saved: SavedPocket): RaizResult<SavedPocket> {
        val sent = when (val quote = pocket.quoteOpen(saved.owner, saved.terms)) {
            is RaizResult.Success -> if (quote.data == null) store.update(saved) { it.opened() } else send(wallet, activity, saved)
            is RaizResult.Error -> quote
        }
        // Ese identificador lo usó otra cuenta: con él ya no puede entrar nada nuestro.
        if (sent is RaizResult.Error && sent.code == RaizErrorCode.POCKET_ID_TAKEN) store.discard(saved)
        return sent
    }

    private suspend fun send(wallet: WalletSigner, activity: Activity?, saved: SavedPocket): RaizResult<SavedPocket> {
        val sent = wallet.authorize(
            activity,
            byAccount = { pocket.open(it, saved.terms, saved.locked) },
            bySmartAccount = { pocket.open(it, saved.terms, saved.locked) },
        )
        return when (sent) {
            is RaizResult.Error -> if (sent.code == RaizErrorCode.OUTCOME_UNKNOWN) RaizResult.Success(saved) else sent
            is RaizResult.Success -> {
                val opening = sent.data
                val doubtful = opening is PocketOpening.Sent && opening.outcome is TxOutcome.Pending
                val opened = if (doubtful) null else store.update(saved) { it.opened() }.getOrNull()
                // Si el disco falla al anotarlo, el dinero ya está separado: un error aquí diría que no. Queda como dudoso, y lo
                // aclara la red.
                RaizResult.Success(opened ?: saved)
            }
        }
    }

    /** Unos cuantos comercios por los que preguntar, de cualquier territorio. Al azar: así, volver a intentarlo sirve de algo. */
    private suspend fun someMerchants(): RaizResult<List<String>> {
        val territories = when (val read = pool.listTerritories()) {
            is RaizResult.Success -> read.data
            is RaizResult.Error -> return read
        }
        val listed = territories.map { id ->
            when (val read = pool.listMerchants(id, merchants)) {
                is RaizResult.Success -> read.data.merchants
                is RaizResult.Error -> return read
            }
        }
        return RaizResult.Success(listed.flatten().map { it.address }.distinct().shuffled().take(MERCHANTS_ASKED))
    }

    private companion object {
        const val MERCHANTS_ASKED = 5

        /** Ocupa el sitio de una clave. No es la de nadie. */
        val NO_KEY = "00".repeat(65)
    }
}
