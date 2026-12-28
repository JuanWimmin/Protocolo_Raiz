package com.raiz.app.data.chain

import android.util.Log
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.model.v2.GeoPointE3
import com.raiz.app.data.model.v2.Merchant
import com.raiz.app.data.model.v2.MerchantListing
import com.raiz.app.data.model.v2.PaymentQuote
import com.raiz.app.data.model.v2.PaymentReceipt
import com.raiz.app.data.model.v2.PaymentResult
import com.raiz.app.data.model.v2.PaymentV2Event
import com.raiz.app.data.model.v2.PoolConfig
import com.raiz.app.data.model.v2.Territory
import com.raiz.app.data.stellar.TxJournal
import com.soneso.stellar.sdk.xdr.SCValXdr
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Cliente del contrato Pool v2: territorios, comercios, fondo y pagos.
 *
 * En este pago, con señal, la app no calcula el aporte: sale del valor de retorno de `pay_merchant`
 * (simulado para cotizar, enviado para pagar) y de su evento `payment_v2`. Lo único que se suma es
 * precio + aporte, con aritmética comprobada, para decir cuánto sale de la wallet.
 */
@Singleton
class PoolClient @Inject constructor(
    invoker: ContractInvoker,
    deployments: DeploymentsV2Source,
) {
    private val calls = ChainCalls(invoker, deployments)

    suspend fun config(): RaizResult<PoolConfig> =
        calls.read("pool.config", { CONFIG.call(it.contracts.pool.id) }, ::decodePoolConfig)

    suspend fun getTerritory(id: String): RaizResult<Territory> =
        calls.read("pool.get_territory", { GET_TERRITORY.call(it.contracts.pool.id, ScWrite.bytes32(id)) }, ::decodeTerritory)

    /** Los identificadores de los territorios registrados, en orden de registro ([defaultTerritory]). */
    suspend fun listTerritories(): RaizResult<List<String>> =
        calls.read("pool.list_territories", { LIST_TERRITORIES.call(it.contracts.pool.id) }) { value ->
            ScRead.vec(value, "list_territories").map { ScRead.bytes32(it, "list_territories[]") }
        }

    suspend fun getMerchant(address: String): RaizResult<Merchant> =
        calls.read("pool.get_merchant", { GET_MERCHANT.call(it.contracts.pool.id, ScWrite.address(address)) }, ::decodeMerchant)

    /** Una página de `list_merchants`: [limit] entre 0 y [PAGE_LIMIT]. */
    suspend fun listMerchantsPage(territoryId: String, start: Long, limit: Long): RaizResult<List<Merchant>> =
        calls.read(
            "pool.list_merchants",
            {
                require(limit in 0..PAGE_LIMIT) { "limit fuera de 0..$PAGE_LIMIT: $limit" }
                LIST_MERCHANTS.call(it.contracts.pool.id, ScWrite.bytes32(territoryId), ScWrite.u32(start), ScWrite.u32(limit))
            },
        ) { value ->
            val items = ScRead.vec(value, "list_merchants")
            if (items.size > limit) throw ScParseException("list_merchants: ${items.size} comercios con limit $limit")
            items.map(::decodeMerchant)
        }

    /**
     * Todos los comercios del territorio, pidiendo páginas de [PAGE_LIMIT] hasta una más corta.
     * Tope: [MAX_MERCHANT_PAGES] páginas (1 500 comercios; el contrato admite como mucho 1 486 por
     * territorio). Si se llega al tope, la lista vuelve con `truncated = true`. Una página que falla
     * hace fallar todo: no se devuelve una lista a medias como si fuera completa.
     */
    suspend fun listMerchants(territoryId: String): RaizResult<MerchantListing> {
        val merchants = mutableListOf<Merchant>()
        for (page in 0 until MAX_MERCHANT_PAGES) {
            when (val result = listMerchantsPage(territoryId, page * PAGE_LIMIT, PAGE_LIMIT)) {
                is RaizResult.Error -> return result
                is RaizResult.Success -> {
                    merchants += result.data
                    if (result.data.size < PAGE_LIMIT) return RaizResult.Success(MerchantListing(merchants, truncated = false))
                }
            }
        }
        Log.w(ChainCalls.TAG, "pool.list_merchants: tope de $MAX_MERCHANT_PAGES páginas en $territoryId")
        return RaizResult.Success(MerchantListing(merchants, truncated = true))
    }

    suspend fun getPoolBalance(territoryId: String): RaizResult<Long> =
        calls.read("pool.get_pool_balance", { GET_POOL_BALANCE.call(it.contracts.pool.id, ScWrite.bytes32(territoryId)) }) {
            ScRead.amount(it, "get_pool_balance")
        }

    suspend fun getVaultShares(territoryId: String): RaizResult<Long> =
        calls.read("pool.get_vault_shares", { GET_VAULT_SHARES.call(it.contracts.pool.id, ScWrite.bytes32(territoryId)) }) {
            ScRead.amount(it, "get_vault_shares")
        }

    suspend fun getVaultValue(territoryId: String): RaizResult<Long> =
        calls.read("pool.get_vault_value", { GET_VAULT_VALUE.call(it.contracts.pool.id, ScWrite.bytes32(territoryId)) }) {
            ScRead.amount(it, "get_vault_value")
        }

    /**
     * Cotiza un pago simulando `pay_merchant` con el interruptor tal cual: el aporte es el que
     * devuelve el contrato y el total, precio + aporte.
     */
    suspend fun quotePayMerchant(payer: String, merchant: String, price: Long, contribute: Boolean): RaizResult<PaymentQuote> {
        if (price <= 0L) return RaizResult.Error(RaizErrorCode.INVALID_AMOUNT, "pool.pay_merchant")
        val contribution = calls.read(
            "pool.pay_merchant",
            { payMerchantCall(it, payer, merchant, price, contribute) },
        ) { ScRead.amount(it, "pay_merchant") }
        return when (contribution) {
            is RaizResult.Error -> contribution
            is RaizResult.Success -> {
                val total = totalOf(price, contribution.data)
                    ?: return RaizResult.Error(RaizErrorCode.INVALID_AMOUNT, "pool.pay_merchant")
                RaizResult.Success(PaymentQuote(merchant, price, contribution.data, total, contribute))
            }
        }
    }

    /**
     * Paga [quote], lo que enseñó la pantalla, desde la cuenta de [signer] (es el `payer`). Confirmado, devuelve el
     * aporte que devolvió el contrato y el recibo armado con el evento `payment_v2` de esa transacción. Si el
     * contrato ya no pide ese total no se firma nada: `PAYMENT_CHANGED`.
     *
     * [signer] tiene que ser una cuenta `G…` (wallet de frase semilla): con un `C…` la puerta devuelve
     * `UNAUTHORIZED` sin enviar nada. Una wallet passkey paga con el otro [payMerchant], por el kit de
     * smart accounts. [quotePayMerchant] cotiza con cualquier dirección, porque no firma.
     */
    suspend fun payMerchant(signer: TxSigner, quote: PaymentQuote, journal: TxJournal? = null): RaizResult<TxOutcome<PaymentResult>> {
        if (quote.price <= 0L) return RaizResult.Error(RaizErrorCode.INVALID_AMOUNT, "pool.pay_merchant")
        return calls.submit(
            "pool.pay_merchant",
            signer,
            journal,
            { paymentCall(it, signer.accountId, quote) },
        ) { confirmed, deployments -> paymentResult(confirmed, deployments, quote.merchant) }
    }

    /**
     * Paga [quote] desde una wallet passkey (C2): el `payer` es el smart account `C…` de
     * [account], y el kit de smart accounts firma con la passkey y envía, con los argumentos de D-20.
     * El resultado sale de la transacción, leída por su hash: el aporte devuelto y el recibo de su
     * evento `payment_v2`, como en el pago de una cuenta `G…`. Si no se puede leer, decide lo que vio
     * el kit: aplicada, [TxOutcome.ConfirmedUnreadable]; sin veredicto, [TxOutcome.Pending]. Nunca se
     * repite.
     */
    suspend fun payMerchant(account: SmartAccountCaller, quote: PaymentQuote): RaizResult<TxOutcome<PaymentResult>> {
        if (quote.price <= 0L) return RaizResult.Error(RaizErrorCode.INVALID_AMOUNT, "pool.pay_merchant")
        return calls.submitThrough(
            "pool.pay_merchant",
            account,
            { paymentCall(it, account.accountId, quote) },
        ) { confirmed, deployments -> paymentResult(confirmed, deployments, quote.merchant) }
    }

    /**
     * Los cobros de un comercio: eventos `payment_v2` con tema `merchant` = [merchant], desde
     * [fromLedger] (o desde el inicio de la retención del RPC). No hay forma de pedir los pagos de un
     * pagador: el evento no lo lleva.
     */
    suspend fun merchantPaymentEvents(merchant: String, fromLedger: Long? = null): RaizResult<EventSweep<PaymentV2Event>> =
        calls.events(
            "pool.payment_v2",
            {
                EventQuery(
                    contractId = it.contracts.pool.id,
                    topics = listOf(ScWrite.symbol(PAYMENT_V2.prefix), null, ScWrite.address(merchant)),
                    startLedger = fromLedger,
                )
            },
        ) { event, deployments ->
            val payment = decodePaymentEvent(event, deployments.contracts.pool.id)
            if (payment.merchant != merchant) throw ScParseException("payment_v2 de otro comercio: ${payment.merchant}")
            payment
        }

    companion object {
        private val BYTES32 = ScType.BytesN(32)

        /** Tamaño de página de `list_merchants` (el contrato rechaza más con `InvalidPage`, 112). */
        const val PAGE_LIMIT = 50L

        /** Tope de páginas de [listMerchants]: 30 × 50 = 1 500 comercios. */
        const val MAX_MERCHANT_PAGES = 30

        val CONFIG = FunctionSpec("config", emptyList(), ScType.Udt("PoolConfig"), fallible = false)
        val GET_MERCHANT = FunctionSpec("get_merchant", listOf(Param("merchant", ScType.Address)), ScType.Udt("MerchantData"), fallible = true)
        val GET_POOL_BALANCE = FunctionSpec("get_pool_balance", listOf(Param("territory_id", BYTES32)), ScType.I128, fallible = false)
        val GET_TERRITORY = FunctionSpec("get_territory", listOf(Param("id", BYTES32)), ScType.Udt("TerritoryData"), fallible = true)
        val GET_VAULT_SHARES = FunctionSpec("get_vault_shares", listOf(Param("territory_id", BYTES32)), ScType.I128, fallible = false)
        val GET_VAULT_VALUE = FunctionSpec("get_vault_value", listOf(Param("territory_id", BYTES32)), ScType.I128, fallible = false)
        val LIST_MERCHANTS = FunctionSpec(
            "list_merchants",
            listOf(Param("territory_id", BYTES32), Param("start", ScType.U32), Param("limit", ScType.U32)),
            ScType.Vec(ScType.Udt("MerchantData")),
            fallible = false,
        )
        val LIST_TERRITORIES = FunctionSpec("list_territories", emptyList(), ScType.Vec(BYTES32), fallible = false)
        val PAY_MERCHANT = FunctionSpec(
            "pay_merchant",
            listOf(
                Param("payer", ScType.Address),
                Param("merchant", ScType.Address),
                Param("price", ScType.I128),
                Param("contribute", ScType.Bool),
            ),
            ScType.I128,
            fallible = true,
        )

        /** Las funciones del Pool que esta app invoca. */
        val FUNCTIONS = listOf(
            CONFIG, GET_MERCHANT, GET_POOL_BALANCE, GET_TERRITORY, GET_VAULT_SHARES, GET_VAULT_VALUE,
            LIST_MERCHANTS, LIST_TERRITORIES, PAY_MERCHANT,
        )

        val MERCHANT_DATA = StructSpec(
            "MerchantData",
            listOf(
                Param("address", ScType.Address),
                Param("category", ScType.Sym),
                Param("consent", BYTES32),
                Param("lat_e3", ScType.I32),
                Param("lng_e3", ScType.I32),
                Param("name", ScType.Str),
                Param("registered_at", ScType.U64),
                Param("territory_id", BYTES32),
            ),
        )
        val POOL_CONFIG = StructSpec(
            "PoolConfig",
            listOf(
                Param("admin", ScType.Address),
                Param("asset", ScType.Address),
                Param("contribution_bps", ScType.U32),
                Param("cushion_bps", ScType.U32),
                Param("operator", ScType.Address),
                Param("rewards", ScType.Address),
                Param("treasury", ScType.Address),
                Param("yield_adapter", ScType.Address),
            ),
        )
        val TERRITORY_DATA = StructSpec(
            "TerritoryData",
            listOf(
                Param("id", BYTES32),
                Param("name", ScType.Str),
                Param("payment_count", ScType.U64),
                Param("pool_balance", ScType.I128),
                Param("total_collected", ScType.I128),
            ),
        )
        val STRUCTS = listOf(MERCHANT_DATA, POOL_CONFIG, TERRITORY_DATA)

        val PAYMENT_V2 = EventSpec(
            name = "PaymentV2",
            prefix = "payment_v2",
            topics = listOf(Param("territory", BYTES32), Param("merchant", ScType.Address)),
            data = listOf(
                Param("asset", ScType.Address),
                Param("price", ScType.I128),
                Param("contribution", ScType.I128),
                Param("contribute", ScType.Bool),
            ),
        )
        val EVENTS = listOf(PAYMENT_V2)

        private fun payMerchantCall(deployments: DeploymentsV2, payer: String, merchant: String, price: Long, contribute: Boolean) =
            PAY_MERCHANT.call(
                deployments.contracts.pool.id,
                ScWrite.address(payer),
                ScWrite.address(merchant),
                ScWrite.i128(price),
                ScWrite.bool(contribute),
            )

        /** El pago de [quote], con lo único que se puede firmar: el precio al comercio y el aporte de la pantalla al Pool. */
        private fun paymentCall(deployments: DeploymentsV2, payer: String, quote: PaymentQuote): ContractCall {
            val token = deployments.asset.contract
            val price = TokenTransfer(token, payer, quote.merchant, quote.price)
            val contribution = TokenTransfer(token, payer, deployments.contracts.pool.id, quote.contribution)
            return payMerchantCall(deployments, payer, quote.merchant, quote.price, quote.contribute)
                .copy(shown = listOfNotNull(price, contribution.takeIf { it.amount > 0L }))
        }

        /** Un pago confirmado: el aporte que devolvió `pay_merchant` y el recibo de su evento. */
        private fun paymentResult(confirmed: TxOutcome.Confirmed<SubmittedCall>, deployments: DeploymentsV2, merchant: String) =
            PaymentResult(
                returnedContribution = ScRead.amount(confirmed.value.returnValue, "pay_merchant"),
                receipt = receiptOf(confirmed, deployments.contracts.pool.id, merchant),
            )

        /** Precio + aporte con aritmética comprobada; `null` si no cabe en un `Long`. */
        internal fun totalOf(price: Long, contribution: Long): Long? = try {
            Math.addExact(price, contribution)
        } catch (e: ArithmeticException) {
            null
        }

        internal fun decodeMerchant(value: SCValXdr): Merchant {
            val f = MERCHANT_DATA.read(value)
            val location = try {
                GeoPointE3(ScRead.i32(f["lat_e3"], f.label("lat_e3")), ScRead.i32(f["lng_e3"], f.label("lng_e3")))
            } catch (e: IllegalArgumentException) {
                throw ScParseException("MerchantData: ${e.message}")
            }
            return Merchant(
                address = ScRead.address(f["address"], f.label("address")),
                territoryId = ScRead.bytes32(f["territory_id"], f.label("territory_id")),
                name = ScRead.string(f["name"], f.label("name")),
                category = ScRead.symbol(f["category"], f.label("category")),
                location = location,
                consentHash = ScRead.bytes32(f["consent"], f.label("consent")),
                registeredAt = ScRead.u64(f["registered_at"], f.label("registered_at")),
            )
        }

        internal fun decodePoolConfig(value: SCValXdr): PoolConfig {
            val f = POOL_CONFIG.read(value)
            return PoolConfig(
                admin = ScRead.address(f["admin"], f.label("admin")),
                operator = ScRead.address(f["operator"], f.label("operator")),
                asset = ScRead.address(f["asset"], f.label("asset")),
                rewards = ScRead.address(f["rewards"], f.label("rewards")),
                treasury = ScRead.address(f["treasury"], f.label("treasury")),
                yieldAdapter = ScRead.address(f["yield_adapter"], f.label("yield_adapter")),
                contributionBps = ScRead.u32(f["contribution_bps"], f.label("contribution_bps")),
                cushionBps = ScRead.u32(f["cushion_bps"], f.label("cushion_bps")),
            )
        }

        internal fun decodeTerritory(value: SCValXdr): Territory {
            val f = TERRITORY_DATA.read(value)
            return Territory(
                id = ScRead.bytes32(f["id"], f.label("id")),
                name = ScRead.string(f["name"], f.label("name")),
                paymentCount = ScRead.u64(f["payment_count"], f.label("payment_count")),
                poolBalance = ScRead.amount(f["pool_balance"], f.label("pool_balance")),
                totalCollected = ScRead.amount(f["total_collected"], f.label("total_collected")),
            )
        }

        /** Un `payment_v2` emitido por [poolId], con su forma exacta. */
        internal fun decodePaymentEvent(event: ContractEvent, poolId: String): PaymentV2Event {
            val f = PAYMENT_V2.read(event, poolId)
            return PaymentV2Event(
                territoryId = ScRead.bytes32(f["territory"], f.label("territory")),
                merchant = ScRead.address(f["merchant"], f.label("merchant")),
                asset = ScRead.address(f["asset"], f.label("asset")),
                price = ScRead.amount(f["price"], f.label("price")),
                contribution = ScRead.amount(f["contribution"], f.label("contribution")),
                contribute = ScRead.bool(f["contribute"], f.label("contribute")),
            )
        }

        /**
         * El recibo de un pago confirmado: el único `payment_v2` del Pool para [merchant] entre los
         * eventos de esa transacción. `null` si no hay exactamente uno legible: el pago ocurrió igual.
         */
        internal fun receiptOf(confirmed: TxOutcome.Confirmed<SubmittedCall>, poolId: String, merchant: String): PaymentReceipt? {
            val payments = confirmed.value.events
                .filter { it.contractId == poolId && (it.topics.firstOrNull() as? SCValXdr.Sym)?.value?.value == PAYMENT_V2.prefix }
                .mapNotNull { event ->
                    try {
                        decodePaymentEvent(event, poolId)
                    } catch (e: ScParseException) {
                        Log.w(ChainCalls.TAG, "pool.pay_merchant: payment_v2 ilegible en ${confirmed.txHash}: ${e.message}")
                        null
                    }
                }
                .filter { it.merchant == merchant }
            val payment = payments.singleOrNull() ?: run {
                Log.w(ChainCalls.TAG, "pool.pay_merchant: ${payments.size} payment_v2 legibles en ${confirmed.txHash}; sin recibo")
                return null
            }
            return PaymentReceipt(
                territoryId = payment.territoryId,
                merchant = payment.merchant,
                asset = payment.asset,
                price = payment.price,
                contribution = payment.contribution,
                contribute = payment.contribute,
                txHash = confirmed.txHash,
                ledger = confirmed.ledger,
            )
        }
    }
}

/**
 * El territorio que se enseña si nadie ha elegido otro, de una lista en orden de registro: el último. El primero de testnet es el
 * que creó el despliegue para su evidencia.
 */
fun <T> List<T>.defaultTerritory(): T? = lastOrNull()
