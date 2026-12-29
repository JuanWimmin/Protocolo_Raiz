package com.raiz.app.data.pocket

import com.raiz.app.data.chain.ChainResult
import com.raiz.app.data.chain.FakeContractInvoker
import com.raiz.app.data.chain.FakeContractInvoker.Companion.contractError
import com.raiz.app.data.chain.FakeSigner
import com.raiz.app.data.chain.FakeSmartAccountCaller
import com.raiz.app.data.chain.GovernanceClient
import com.raiz.app.data.chain.PocketClient
import com.raiz.app.data.chain.PoolClient
import com.raiz.app.data.chain.ScRead
import com.raiz.app.data.chain.ScWrite
import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.chain.toHex
import com.raiz.app.data.local.FakeMerchantCache
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.relayer.RelayerClient
import com.raiz.app.data.relayer.relayerHttpConfig
import com.raiz.app.data.stellar.RoleResolver
import com.raiz.app.data.wallet.SignerWallet
import com.raiz.app.data.wallet.WalletSigner
import com.raiz.app.ui.pay.PayFixtures
import com.soneso.stellar.sdk.KeyPair
import com.soneso.stellar.sdk.scval.Scv
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.io.IOException
import java.util.Base64
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Lo que hay alrededor de quien paga sin señal: el contrato, el Pool con un comercio, el relayer y el teléfono. El relayer firma
 * los recibos de verdad, con una clave de prueba.
 */
class PayerWorld {
    val chain = FakeContractInvoker()
    val contract = FakePocketContract(chain)
    val keys = FakeEnvelopeKeys()
    val disk = FakePocketStorage()
    val phone = FakePhoneClock()
    val merchants = FakeMerchantCache()
    val log = MemoryLog()

    /** Clave de prueba: sale de bytes fijos y no protege nada. */
    private val operator = runBlocking { KeyPair.fromSecretSeed(ByteArray(32) { 5 }) }
    val deployment = PocketFixtures.deployment.copy(receiptKeys = listOf(operator.getAccountId()))
    internal val source = PocketDeploymentSource { RaizResult.Success(deployment) }

    // ── El relayer ──────────────────────────────────────────────────────────────────────────

    var relayerIsUp = true

    /** Lo que dice `/v1/health` de `pocket`. */
    var served: String? = """{"contract":"${deployment.contract}","receiptKey":"${operator.getAccountId()}"}"""

    /** Por qué no da los recibos. */
    var rejects: String? = null

    /** Quién firma los recibos. */
    var signsWith: KeyPair = operator

    /** Lo que contesta cuando le mandan cobrar un sobre, en vez de cobrarlo. Si da `null`, lo cobra. */
    var insteadOfSettling: (suspend () -> Pair<Int, String>?)? = null

    val asked = mutableListOf<String>()

    /** Las mismas peticiones, enteras: la dirección, las cabeceras y el cuerpo. */
    val requests = mutableListOf<String>()

    /** El relayer, desde un teléfono que puede no tener señal. */
    internal fun relayerFrom(log: MemoryLog, hasSignal: () -> Boolean = { true }): RelayerClient {
        val answers = MockEngineConfig().apply {
            // En el hilo del test: lo que hace una pantalla ya está hecho cuando el test lo mira.
            dispatcher = Dispatchers.Unconfined
            addHandler { request ->
                if (!relayerIsUp || !hasSignal()) throw IOException("sin relayer")
                asked += request.url.encodedPath
                requests += request.text()
                val (status, body) = when (request.url.encodedPath) {
                    "/v1/health" -> 200 to health()
                    "/v1/envelopes" -> settle(request.body.toByteArray())
                    else -> receipts(request.url.encodedPath.split("/")[3], request.body.toByteArray())
                }
                respond(body, HttpStatusCode.fromValue(status), headersOf(HttpHeaders.ContentType, "application/json"))
            }
        }
        return RelayerClient(HttpClient(MockEngine(answers)) { relayerHttpConfig() }, baseUrl = "https://relayer.test", log = log)
    }

    private suspend fun HttpRequestData.text(): String =
        (listOf("$url") + (headers.entries() + body.headers.entries()).map { "$it" } + body.toByteArray().decodeToString()).joinToString("\n")

    /** Cobra un sobre y paga la comisión. Uno ya cobrado también es un sí, con la transacción que lo cobró. */
    private suspend fun settle(body: ByteArray): Pair<Int, String> {
        val sent = Json.parseToJsonElement(body.decodeToString()).jsonObject.mapValues { it.value.jsonPrimitive.content }
        val envelope = Envelope(
            sent.getValue("keyIndex").toInt(), sent.getValue("merchant"), sent.getValue("amount").toLong(), sent.getValue("contribute").toBoolean(),
        )
        val pocketId = sent.getValue("pocketId")
        insteadOfSettling?.invoke()?.let { return it }
        val entry = contract.entries[pocketId]
        if (entry?.settled?.get(envelope.keyIndex) == envelope) return paid(entry.paid.getValue(envelope.keyIndex).first)
        return when (val done = contract.redeem(pocketId, envelope, sent.getValue("signature"))) {
            is FakePocketContract.Redeemed.Yes -> if (contract.silent) throw IOException("se cortó") else paid(done.txHash)
            is FakePocketContract.Redeemed.No -> when (done.number) {
                13 -> refusal(422, "NO_TRUSTLINE")
                104 -> refusal(404, "MERCHANT_NOT_FOUND")
                601 -> refusal(404, "POCKET_NOT_FOUND")
                608 -> refusal(409, "ENVELOPE_CONFLICT")
                610 -> refusal(409, "ENVELOPE_EXPIRED")
                else -> refusal(422, "ENVELOPE_REJECTED")
            }
        }
    }

    internal fun paid(txHash: String) = 200 to """{"ok":true,"status":"paid","txHash":"$txHash","ledger":${chain.ledger}}"""

    private fun health() = """{"ok":true,"network":"testnet","protocolVersion":30,"admin":"G","contracts":{},"faucet":{"enabled":true,""" +
        """"amountStroops":"300000000","signerAssetStroops":"7800000000","remainingToday":50},"limits":{},"vaultEndpoints":false,""" +
        """"pocket":$served,"version":"0.6.0","uptimeSeconds":3804}"""

    private suspend fun receipts(pocketId: String, body: ByteArray): Pair<Int, String> {
        val terms = contract.entries[pocketId]?.terms ?: return refusal(404, "POCKET_NOT_FOUND")
        val bundle = Base64.getDecoder().decode(Json.parseToJsonElement(body.decodeToString()).jsonObject.getValue("bundle").jsonPrimitive.content)
        val why = rejects ?: "wrong_bundle".takeIf { sha256(bundle).toHex() != terms.attestationHash }
        if (why != null) return refusal(422, "ATTESTATION_REJECTED", """{"reasons":"$why"}""")
        val receipts = terms.publicKeys.mapIndexed { index, publicKey ->
            val receipt = Receipt(publicKey, terms.cap, terms.validUntil, terms.redeemUntil, AttestationLevel.B, chain.ledger)
            val statement = receipt.statement(PocketRef(deployment.networkPassphrase, deployment.contract, pocketId), deployment.asset, index)
            """{"keyIndex":$index,"level":"B","observedLedger":${chain.ledger},"signature":"${signsWith.sign(statement).toHex()}","publicKey":"$publicKey"}"""
        }
        val keyId = OfflineReader.keyId(signsWith.getAccountId())
        return 200 to """{"ok":true,"contract":"${deployment.contract}","pocketId":"$pocketId","asset":"${deployment.asset}","cap":"${terms.cap}",""" +
            """"validUntil":${terms.validUntil},"redeemUntil":${terms.redeemUntil},"keyId":"$keyId","receipts":[${receipts.joinToString()}]}"""
    }

    internal fun refusal(status: Int, code: String, details: String = "{}") =
        status to """{"ok":false,"error":{"code":"$code","message":"m","retryable":false,"details":$details}}"""

    // ── El Pool ─────────────────────────────────────────────────────────────────────────────

    init {
        chain.simulateReturns("list_territories", Scv.toVec(listOf(ScWrite.bytes32(V2Fixtures.TERRITORY))))
        chain.simulateReturns("list_merchants", Scv.toVec(listOf(PayFixtures.merchantValue)))
        chain.onSimulate("get_merchant") { call ->
            if (ScRead.address(call.args.single().value, "merchant") in contract.merchants) ChainResult.Ok(PayFixtures.merchantValue)
            else ChainResult.Failed(contractError(104, V2Fixtures.POOL))
        }
        chain.onSimulate("pay_merchant") { call ->
            val price = ScRead.amount(call.args.single { it.name == "price" }.value, "price")
            ChainResult.Ok(ScWrite.i128(price * contract.bps / 10_000))
        }
        chain.onSimulate("config") { call ->
            val pocket = mapOf(
                "admin" to ScWrite.address(V2Fixtures.ADMIN),
                "asset" to ScWrite.address(deployment.asset),
                "contribution_bps" to ScWrite.u32(contract.bps),
                "pool" to ScWrite.address(deployment.pool),
            )
            val pool = V2Fixtures.exported("pool").structs.getValue("PoolConfig")
                .associate { it.name to V2Fixtures.sample(it.type, "pool") } + ("contribution_bps" to ScWrite.u32(contract.bps))
            ChainResult.Ok(V2Fixtures.structValue(if (call.contractId == deployment.contract) pocket else pool))
        }
    }

    // ── La app ──────────────────────────────────────────────────────────────────────────────

    /** Lo que se rehace al abrir la app: del disco para arriba. */
    inner class App {
        val store = PocketStore(disk, EmptyCoroutineContext)
        val pocket = PocketClient(chain, V2Fixtures.source, source)
        val pool = PoolClient(chain, V2Fixtures.source)
        val clock = LedgerClock(phone, marks, pocket)
        val signer = EnvelopeSigner(store, keys, source, phone)
        val relayer = relayerFrom(log)
        val contribution = ContributionCheck(pocket, pool, source)
        val opener = PocketOpener(keys, source, relayer, pool, merchants, contribution, clock, signer, pocket, store)
        private val tracker = EnvelopeTracker(OnlineReader(pocket, source), pocket, source)
        val keeper = PocketKeeper(
            store, keys, pocket, relayer, ReceiptCheck(source), contribution,
            tracker, log,
        )

        private val account = MerchantCheck(
            pool, { throw AssertionError("quien paga no cobra") }, V2Fixtures.source, store, wallet,
            RoleResolver(GovernanceClient(chain, V2Fixtures.source), pool, wallet), phone,
        )

        private val noAccounts = OneUseAccounts { throw AssertionError("quien paga no cobra") }

        /** Lo que hace la app sola en cuanto tiene señal. Aquí no hay nada que cobrar: de eso se encarga el teléfono del comercio. */
        val sync = PocketSync(
            clock, EnvelopeSettler(store, tracker, pocket, relayer, source, noAccounts, account, scheduler, phone, log), signer, keeper,
            account, scheduler,
        )
    }

    private val marks = FakeLedgerMarkStorage()
    private val scheduler = FakeSettleScheduler()

    /** La cuenta abierta en el teléfono: la que separa el dinero. */
    var signedIn: WalletSigner? = null
    private val wallet = object : SignerWallet {
        override suspend fun signer() = signedIn

        override fun redeemedTerritory(address: String): String? = null
    }

    var app = App()
        private set

    /** La app se cierra y se vuelve a abrir. */
    fun reopen() {
        app = App()
    }

    // ── Las dos wallets ─────────────────────────────────────────────────────────────────────

    val kit = FakeSmartAccountCaller(V2Fixtures.PAYER).also(contract::answer)
    val passkey = WalletSigner.SmartAccount(V2Fixtures.PAYER) { kit }
    val seed = WalletSigner.Account(FakeSigner(V2Fixtures.SIGNER))

    suspend fun saved(): PocketRecords = ok(app.store.read())

    /** Un bolsillo abierto por esa wallet, con sus recibos. */
    suspend fun ready(count: Int = 1, wallet: WalletSigner = passkey): SavedPocket {
        signedIn = wallet
        val locked = ok(app.opener.quote(wallet.address, CAP, count)).locked
        val opened = ok(app.opener.open(wallet, null, CAP, count, locked))
        return ok(app.keeper.receipts(opened))
    }

    /** Un pago firmado, y el sobre que lleva su QR. */
    suspend fun pay(pocket: SavedPocket, amount: Long = 125_000_000, contribute: Boolean = true): Pair<SentEnvelope, EnvelopeContainer> {
        val payment = ok(app.signer.prepare(pocket, V2Fixtures.MERCHANT, "Café", amount, contribute))
        val signed = ok(app.signer.sign(payment))
        return signed to checkNotNull((saved()[pocket.key] as SavedPocket).container(signed))
    }

    companion object {
        /** 26 USDC. */
        const val CAP = 260_000_000L

        fun <T> ok(result: RaizResult<T>): T = if (result is RaizResult.Success) result.data else throw AssertionError("$result")

        fun codeOf(result: RaizResult<*>): RaizErrorCode? = (result as? RaizResult.Error)?.code
    }
}
