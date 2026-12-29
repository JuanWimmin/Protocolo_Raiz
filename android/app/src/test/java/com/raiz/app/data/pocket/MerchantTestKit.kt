package com.raiz.app.data.pocket

import com.raiz.app.data.chain.AtLedger
import com.raiz.app.data.chain.ChainFailure
import com.raiz.app.data.chain.ChainResult
import com.raiz.app.data.chain.ContractCall
import com.raiz.app.data.chain.ContractEvent
import com.raiz.app.data.chain.ContractInvoker
import com.raiz.app.data.chain.EventQuery
import com.raiz.app.data.chain.EventSweep
import com.raiz.app.data.chain.FakeSigner
import com.raiz.app.data.chain.GovernanceClient
import com.raiz.app.data.chain.PocketClient
import com.raiz.app.data.chain.PoolClient
import com.raiz.app.data.chain.SubmittedCall
import com.raiz.app.data.chain.TxOutcome
import com.raiz.app.data.chain.TxSigner
import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.stellar.RoleResolver
import com.raiz.app.data.stellar.TxJournal
import com.raiz.app.data.wallet.FakeSignerWallet
import com.raiz.app.data.wallet.WalletSigner
import com.soneso.stellar.sdk.xdr.SCValXdr
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/** El teléfono de un comercio, con la misma red y el mismo relayer que quien paga, y con su propia señal. */
class MerchantPhone(
    private val world: PayerWorld,
    private val signer: WalletSigner? = WalletSigner.Account(FakeSigner(V2Fixtures.MERCHANT)),
    /** Dónde lee y escribe el disco. Sin nada, en el hilo del test. */
    private val storage: CoroutineContext = EmptyCoroutineContext,
) {
    val disk = FakePocketStorage()
    val phone = FakePhoneClock()
    val scheduler = FakeSettleScheduler()
    val log = MemoryLog()
    var hasSignal = true

    /** Si su cuenta puede recibir el USDC, o `null` si no contesta nadie. */
    var receives: Boolean? = true

    /** Lo que pasa con cada pregunta a Horizon antes de contestar. */
    var horizon: suspend () -> Unit = {}

    /** Con qué cobra este teléfono lo que no cobra el relayer. */
    val accounts = FakeOneUseAccounts { hasSignal }

    val address: String get() = checkNotNull(signer).address

    /** Lo que ve la red de este teléfono. */
    val antenna = Antenna(world.chain) { hasSignal }

    private val marks = FakeLedgerMarkStorage()

    /** Ninguna: solo las crea quien separa dinero para pagar. */
    private val keys = FakeEnvelopeKeys()

    inner class App {
        val store = PocketStore(disk, storage)
        val wallet = FakeSignerWallet(signer)
        val pocket = PocketClient(antenna, V2Fixtures.source, world.source)
        val clock = LedgerClock(phone, marks, pocket)
        private val network = OnlineReader(pocket, world.source)
        private val tracker = EnvelopeTracker(network, pocket, world.source)
        private val relayer = world.relayerFrom(log) { hasSignal }
        private val pool = PoolClient(antenna, V2Fixtures.source)
        val roles = RoleResolver(GovernanceClient(antenna, V2Fixtures.source), pool, wallet)
        val merchants = MerchantCheck(
            pool = pool,
            funds = {
                horizon()
                receives?.takeIf { hasSignal }?.let { RaizResult.Success(it) } ?: RaizResult.Error(RaizErrorCode.NETWORK_ERROR, "sin Horizon")
            },
            deployments = V2Fixtures.source,
            store = store,
            wallet = wallet,
            roles = roles,
            phone = phone,
        )
        val settler = EnvelopeSettler(store, tracker, pocket, relayer, world.source, accounts, merchants, scheduler, phone, log)
        val receiver = EnvelopeReceiver(world.source, store, clock, network, merchants)
        val inbox = EnvelopeInbox(store, wallet)

        /** Lo que hace la app sola en cuanto tiene señal. */
        val sync = PocketSync(
            clock, settler, EnvelopeSigner(store, keys, world.source, phone),
            PocketKeeper(store, keys, pocket, relayer, ReceiptCheck(world.source), ContributionCheck(pocket, pool, world.source), tracker, log),
            merchants, scheduler,
        )
    }

    var app = App()
        private set

    /** La app se cierra y se vuelve a abrir. */
    fun reopen() {
        app = App()
    }

    /** Pasa un rato con señal y con la app abierta: sabe qué ledger es y que su cuenta es un comercio. */
    suspend fun connect() {
        hasSignal = true
        check(app.clock.sync() is RaizResult.Success)
        app.merchants.refresh()
    }

    /** Lo que resulta de escanear [text]. */
    suspend fun scan(text: String): Reading = PayerWorld.ok(app.receiver.read(text, address, hasSignal))

    suspend fun scan(container: EnvelopeContainer): Reading = scan(container.encode())

    /** Lo que aceptó, como está guardado. */
    suspend fun received(): List<ReceivedEnvelope> = PayerWorld.ok(app.store.read()).received
}

/** La puerta a la red, o nada si no hay señal. */
class Antenna(private val chain: ContractInvoker, private val hasSignal: () -> Boolean) : ContractInvoker {
    /** Cuántas veces se intentó hablar con la red. */
    var tries = 0
        private set

    /** Lo que pasa con cada pregunta antes de contestar: con mala cobertura, puede no acabar nunca. */
    var before: suspend () -> Unit = {}

    private suspend fun <T> ask(question: suspend () -> ChainResult<T>): ChainResult<T> {
        tries++
        before()
        return if (hasSignal()) question() else ChainResult.Failed(ChainFailure.Network("sin red"))
    }

    override suspend fun simulate(call: ContractCall): ChainResult<AtLedger<SCValXdr>> = ask { chain.simulate(call) }

    override suspend fun submit(call: ContractCall, signer: TxSigner, journal: TxJournal?): ChainResult<TxOutcome<SubmittedCall>> =
        ask { chain.submit(call, signer, journal) }

    override suspend fun events(query: EventQuery): ChainResult<EventSweep<ContractEvent>> = ask { chain.events(query) }

    override suspend fun transaction(txHash: String): ChainResult<TxOutcome<SubmittedCall>> = ask { chain.transaction(txHash) }

    override suspend fun latestLedger(): ChainResult<Long> = ask { chain.latestLedger() }

    override suspend fun entry(contractId: String, key: SCValXdr): ChainResult<AtLedger<SCValXdr?>> = ask { chain.entry(contractId, key) }
}
