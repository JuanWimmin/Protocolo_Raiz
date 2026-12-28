package com.raiz.app.data.pocket

import com.raiz.app.data.chain.DeploymentsV2Source
import com.raiz.app.data.chain.PoolClient
import com.raiz.app.data.chain.isContract
import com.raiz.app.data.model.RaizConstants
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.pocket.MerchantStanding.CANNOT_RECEIVE
import com.raiz.app.data.pocket.MerchantStanding.CONFIRMED
import com.raiz.app.data.pocket.MerchantStanding.NOT_A_MERCHANT
import com.raiz.app.data.pocket.MerchantStanding.UNKNOWN
import com.raiz.app.data.stellar.HorizonStream
import com.raiz.app.data.stellar.RoleResolver
import com.raiz.app.data.wallet.SignerWallet
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Si una cuenta puede cobrar pagos sin señal. */
enum class MerchantStanding {
    /** Lo dice la red, ahora o la última vez que hubo señal. */
    CONFIRMED,

    /** El Pool no la tiene registrada. */
    NOT_A_MERCHANT,

    /** Es un comercio, pero su cuenta aún no puede recibir el USDC del fondo. */
    CANNOT_RECEIVE,

    /** Este teléfono no lo sabe, y la red no contesta. */
    UNKNOWN,
}

/** Lo que contestó la red en [atMillis]: [address] es un comercio de ese Pool y puede recibir el activo. */
@Serializable
@SerialName("merchant")
data class ConfirmedMerchant(val pool: String, val address: String, val atMillis: Long) : PocketRecord {
    override val key: String get() = merchantKey(pool, address)

    /** Con señal se vuelve a saber. */
    override val disposable: Boolean get() = true
}

/**
 * Mira si una cuenta puede cobrar. Si no puede, el contrato rechaza el cobro, y para entonces la venta ya está entregada. Sin
 * señal no se puede preguntar: vale la última respuesta de la red, que queda guardada.
 */
class MerchantCheck @Inject constructor(
    private val pool: PoolClient,
    private val funds: FundReceiver,
    private val deployments: DeploymentsV2Source,
    private val store: PocketStore,
    private val wallet: SignerWallet,
    private val roles: RoleResolver,
    private val phone: PhoneClock,
) {
    /** Lo que se sabe sin preguntar: [CONFIRMED] o [UNKNOWN]. */
    suspend fun saved(address: String): MerchantStanding = if (known(address) == null) UNKNOWN else CONFIRMED

    /** Pregunta a la red y guarda lo que conteste. Si no contesta, [saved]. */
    suspend fun ask(address: String): MerchantStanding {
        val confirmed = ConfirmedMerchant(poolId() ?: return UNKNOWN, address, phone.nowMillis())
        val standing = when (val merchant = pool.getMerchant(address)) {
            is RaizResult.Success -> when (val receives = funds.canReceive(address)) {
                is RaizResult.Success -> if (receives.data) CONFIRMED else CANNOT_RECEIVE
                is RaizResult.Error -> null
            }
            is RaizResult.Error -> NOT_A_MERCHANT.takeIf { merchant.code == RaizErrorCode.MERCHANT_NOT_FOUND }
        }
        when (standing) {
            null -> return saved(address)
            CONFIRMED -> if (store.update(confirmed) { confirmed } is RaizResult.Error) store.add(confirmed)
            else -> store.discard(confirmed)
        }
        // La app recuerda qué es cada cuenta, y a un comercio no le ofrece registrarse.
        if (standing == NOT_A_MERCHANT) roles.invalidate()
        return standing
    }

    /**
     * Pregunta por la wallet abierta. Se hace al volver la señal: al perderla ya no se podría. También desde el trabajo de fondo, y
     * una wallet que no se puede leer no puede cortarlo.
     */
    suspend fun refresh() {
        val address = try {
            wallet.address()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        if (address != null) ask(address)
    }

    /**
     * La red acaba de decir que a [address] no se le puede pagar. Lo que se sabía deja de valer antes de preguntar otra vez: la señal
     * se puede ir ahora, y sin ella se aceptaría otra venta. Se pregunta porque lo pudo decir un servidor atrasado.
     */
    suspend fun recheck(address: String) {
        store.discard(known(address) ?: return)
        ask(address)
    }

    private suspend fun known(address: String): ConfirmedMerchant? {
        val pool = poolId() ?: return null
        return store.read().getOrNull()?.confirmedMerchant(pool, address)
    }

    private fun poolId(): String? = deployments.load().getOrNull()?.contracts?.pool?.id
}

/** Si una cuenta puede recibir el USDC del fondo. */
fun interface FundReceiver {
    suspend fun canReceive(address: String): RaizResult<Boolean>
}

/** Una cuenta clásica tiene que haberlo activado antes. Una wallet passkey es un contrato, y lo recibe sin más. */
class HorizonFundReceiver @Inject constructor(private val horizon: HorizonStream) : FundReceiver {
    override suspend fun canReceive(address: String): RaizResult<Boolean> =
        if (isContract(address)) {
            RaizResult.Success(true)
        } else {
            horizon.accountSnapshot(address, RaizConstants.ANCHOR_USDC_ISSUER).map { it?.fundUsdcStroops != null }
        }
}
