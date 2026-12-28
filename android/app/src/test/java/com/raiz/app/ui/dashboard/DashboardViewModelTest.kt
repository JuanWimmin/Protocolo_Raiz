package com.raiz.app.ui.dashboard

import com.raiz.app.R
import com.raiz.app.data.chain.ChainFailure
import com.raiz.app.data.chain.ChainResult
import com.raiz.app.data.chain.ContractCall
import com.raiz.app.data.chain.ContractEvent
import com.raiz.app.data.chain.ContractInvoker
import com.raiz.app.data.chain.DeploymentsV2Source
import com.raiz.app.data.chain.EventSweep
import com.raiz.app.data.chain.FakeContractInvoker
import com.raiz.app.data.chain.FakeContractInvoker.Companion.contractError
import com.raiz.app.data.chain.FakeSigner
import com.raiz.app.data.chain.FakeSmartAccountCaller
import com.raiz.app.data.chain.GovernanceClient
import com.raiz.app.data.chain.LedgerEvent
import com.raiz.app.data.chain.PoolClient
import com.raiz.app.data.chain.ScWrite
import com.raiz.app.data.chain.SmartAccountSubmission
import com.raiz.app.data.chain.TreasuryClient
import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.chain.V2Fixtures.ASSET
import com.raiz.app.data.chain.V2Fixtures.GOVERNANCE
import com.raiz.app.data.chain.V2Fixtures.PAYER
import com.raiz.app.data.chain.V2Fixtures.POOL
import com.raiz.app.data.chain.V2Fixtures.SIGNER
import com.raiz.app.data.chain.V2Fixtures.TERRITORY
import com.raiz.app.data.chain.V2Fixtures.TREASURY
import com.raiz.app.data.chain.argXdr
import com.raiz.app.data.chain.asXdr
import com.raiz.app.data.local.FakeMerchantCache
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.model.v2.ProposalStatus
import com.raiz.app.data.wallet.FakeSignerWallet
import com.raiz.app.data.wallet.WalletSigner
import com.raiz.app.ui.dashboard.DashboardFixtures.execution
import com.raiz.app.ui.dashboard.DashboardFixtures.executionEvent
import com.raiz.app.ui.dashboard.DashboardFixtures.merchant
import com.raiz.app.ui.dashboard.DashboardFixtures.refHash
import com.raiz.app.ui.dashboard.DashboardFixtures.talliedEvent
import com.raiz.app.ui.dashboard.DashboardFixtures.territory
import com.raiz.app.ui.dashboard.DashboardFixtures.txHash
import com.raiz.app.ui.governance.GovernanceFixtures.proposalValue
import com.raiz.app.ui.governance.GovernanceFixtures.status
import com.raiz.app.ui.i18n.StringResourceCheck
import com.raiz.app.ui.i18n.UiText
import com.raiz.app.ui.i18n.toUiText
import com.raiz.app.ui.pay.MainDispatcherRule
import com.raiz.app.ui.territory.TerritoryChoice
import com.soneso.stellar.sdk.StrKey
import com.soneso.stellar.sdk.scval.Scv
import com.soneso.stellar.sdk.xdr.SCValXdr
import com.soneso.stellar.sdk.xdr.toXdrBase64
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * C6, apartado 2: el panel contra Pool, Governance y Treasury v2, con la puerta falsa de C1. Los
 * territorios y sus nombres salen de la cadena; cada cifra, de su lectura; el enlace de una ejecución,
 * de su evento y nunca de su `ref_hash`; una propuesta aprobada que cerró otra persona se encuentra por
 * los eventos de recuento; y contar o ejecutar lo firma la cuenta `G…` o lo autoriza la passkey.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DashboardViewModelTest {

    private val dispatcher = UnconfinedTestDispatcher()

    @get:Rule
    val main = MainDispatcherRule(dispatcher)

    private val fake = FakeContractInvoker()
    private val savedMerchants = FakeMerchantCache()
    private val seedWallet = WalletSigner.Account(FakeSigner(SIGNER))

    // Lo que hay en la red. Las listas se leen en cada llamada: un test las cambia entre lecturas.
    private var active: List<SCValXdr> = emptyList()
    private var log: List<SCValXdr> = emptyList()
    private var executionEvents: List<LedgerEvent<ContractEvent>> = emptyList()
    private var talliedEvents: List<LedgerEvent<ContractEvent>> = emptyList()

    /** El estado que devuelve `get_proposal` por número. */
    private var proposals: Map<Long, SCValXdr> = emptyMap()

    init {
        fake.simulateReturns("list_territories", Scv.toVec(listOf(ScWrite.bytes32(OTHER_TERRITORY), ScWrite.bytes32(TERRITORY))))
        fake.onSimulate("get_territory") { call ->
            ChainResult.Ok(if (call.isFor(OTHER_TERRITORY)) territory(OTHER_TERRITORY, "Getsemaní", payments = 7L) else territory())
        }
        fake.onSimulate("get_pool_balance") { call -> ChainResult.Ok(ScWrite.i128(if (call.isFor(OTHER_TERRITORY)) 333L else 700_000L)) }
        fake.simulateReturns("list_merchants", Scv.toVec(emptyList()))
        fake.onSimulate("list_active_proposals") { call -> ChainResult.Ok(Scv.toVec(if (call.isFor(TERRITORY)) active else emptyList())) }
        fake.onSimulate("get_execution_log") { call -> ChainResult.Ok(Scv.toVec(if (call.isFor(TERRITORY)) log else emptyList())) }
        fake.onSimulate("get_proposal") { call ->
            proposals.entries.firstOrNull { (id, _) -> call.argXdr("proposal_id") == ScWrite.u64(id).toXdrBase64() }
                ?.let { ChainResult.Ok(it.value) } ?: ChainResult.Failed(contractError(205L, GOVERNANCE))
        }
        fake.simulateReturns("get_vault_shares", ScWrite.i128(0L))
        fake.onEvents = { query -> sweep(if (query.contractId == TREASURY) executionEvents else talliedEvents) }
    }

    private fun sweep(events: List<LedgerEvent<ContractEvent>>, complete: Boolean = true) =
        ChainResult.Ok(EventSweep(events, latestLedger = 200L, complete = complete))

    private fun viewModel(
        signer: WalletSigner? = seedWallet,
        hashes: FakeExecutionHashes = FakeExecutionHashes(),
        source: DeploymentsV2Source = V2Fixtures.source,
        invoker: ContractInvoker = fake,
    ) = DashboardViewModel(
        pool = PoolClient(invoker, source),
        governance = GovernanceClient(invoker, source),
        treasury = TreasuryClient(invoker, source),
        wallet = FakeSignerWallet(signer),
        deployments = source,
        hashes = hashes,
        savedMerchants = savedMerchants,
        nowSec = { NOW },
    )

    private fun passkey(kit: FakeSmartAccountCaller) = WalletSigner.SmartAccount(PAYER) { kit }

    private val DashboardViewModel.ui: DashboardUiState get() = state.value

    private fun DashboardViewModel.open(id: Long): ProposalCard =
        ui.openCards.singleOrNull { it.proposal.id == id } ?: throw AssertionError("la $id no está entre las activas: $ui")

    private fun DashboardViewModel.approved(id: Long): ProposalCard =
        ui.approvedCards.singleOrNull { it.proposal.id == id } ?: throw AssertionError("la $id no está entre las aprobadas: $ui")

    private fun DashboardViewModel.link(id: Long): ExecutionLink = ui.executions.single { it.execution.proposalId == id }.link

    private fun simulated(function: String): List<ContractCall> =
        fake.records.filterIsInstance<FakeContractInvoker.Simulated>().map { it.call }.filter { it.function == function }

    private fun signed() = fake.records.filterIsInstance<FakeContractInvoker.Submitted>()

    private fun eventQueries() = fake.records.filterIsInstance<FakeContractInvoker.EventsRead>().map { it.query }

    private fun nothingSent() = fake.records.none {
        it is FakeContractInvoker.Submitted || it is FakeContractInvoker.Refused || it is FakeContractInvoker.TransactionRead
    }

    /** El aviso que lleva el principio y el final de un hash. */
    private fun txText(id: Int, hash: String) = UiText.Resource(id, listOf(hash.take(8), hash.takeLast(6)))

    // ── territorios y cifras ───────────────────────────────────────────────

    @Test
    fun `los territorios y sus nombres salen de la cadena y se abre el ultimo registrado`() {
        val vm = viewModel()

        assertEquals(
            listOf(TerritoryChoice(OTHER_TERRITORY, "Getsemaní"), TerritoryChoice(TERRITORY, "La Candelaria")),
            vm.ui.territories,
        )
        assertEquals(TERRITORY, vm.ui.selectedTerritoryId)
        assertEquals("La Candelaria", vm.ui.territory?.name)
        assertFalse(vm.ui.loading)

        vm.selectTerritory(OTHER_TERRITORY)
        assertEquals(OTHER_TERRITORY, vm.ui.selectedTerritoryId)
        assertEquals("Getsemaní", vm.ui.territory?.name)
        assertEquals(333L, vm.ui.poolBalance)
        assertEquals(7L, vm.ui.territory?.paymentCount)
    }

    @Test
    fun `cada cifra sale de su lectura de v2`() {
        val page = (0 until 52).map { merchant(StrKey.encodeEd25519PublicKey(ByteArray(32) { i -> (it + i).toByte() })) }
        fake.onSimulate("list_merchants") { call ->
            val first = call.argXdr("start") == ScWrite.u32(0L).toXdrBase64()
            ChainResult.Ok(Scv.toVec(if (first) page.take(50) else page.drop(50)))
        }
        fake.simulateReturns("get_vault_shares", ScWrite.i128(1_234L))
        fake.simulateReturns("get_vault_value", ScWrite.i128(5_000_000L))
        active = listOf(proposalValue(1L), proposalValue(2L))
        log = listOf(execution(8L, NOW - 30 * DAY, amount = 2_000_000L), execution(9L, NOW - 30 * DAY, amount = 3_000_000L))

        val ui = viewModel().ui

        assertEquals("el fondo es get_pool_balance, no el campo del territorio (111)", 700_000L, ui.poolBalance)
        assertEquals(20_000_000L, ui.territory?.totalCollected)
        assertEquals(12L, ui.territory?.paymentCount)
        assertEquals("los comercios se cuentan por páginas de 50", 52, ui.merchantCount)
        assertEquals(2, simulated("list_merchants").size)
        assertEquals(1_234L, ui.vaultShares)
        assertEquals(5_000_000L, ui.vaultValue)
        assertEquals(listOf(1L, 2L), ui.proposals.map { it.id })
        assertEquals(2, ui.activeCount)
        assertEquals(listOf(8L, 9L), ui.executions.map { it.execution.proposalId }.sorted())
        assertEquals(5_000_000L, ui.totalExecuted)
        assertEquals(25, ui.usedPct)
        assertEquals(V2Fixtures.deployments.contracts, ui.contracts)
    }

    @Test
    fun `sin participaciones en el vault no se pide su valor`() {
        val ui = viewModel().ui
        assertEquals(0L, ui.vaultShares)
        assertNull(ui.vaultValue)
        assertTrue(simulated("get_vault_value").isEmpty())
    }

    @Test
    fun `sin despliegue de v2 lo dice y no inventa territorios`() {
        val vm = viewModel(source = { RaizResult.Error(RaizErrorCode.NOT_FOUND, "deployments.v2") })
        assertTrue(vm.ui.noDeployment)
        assertFalse(vm.ui.loading)
        assertNull(vm.ui.territories)
        assertNull(vm.ui.territory)
        assertNull("sin despliegue no hay contratos que enlazar", vm.ui.contracts)
        assertNull(vm.ui.error)
        assertTrue("ni una lectura", fake.records.isEmpty())
    }

    @Test
    fun `un Pool sin territorios no es un error`() {
        fake.simulateReturns("list_territories", Scv.toVec(emptyList()))
        val ui = viewModel().ui
        assertEquals(emptyList<TerritoryChoice>(), ui.territories)
        assertNull(ui.territory)
        assertNull(ui.error)
        assertFalse(ui.loading)
    }

    @Test
    fun `si la lista de territorios no se puede leer se dice por que y refrescar la recupera`() {
        fake.onSimulate("list_territories") { ChainResult.Failed(ChainFailure.Network("java.net.UnknownHostException: rpc")) }
        val vm = viewModel()
        assertEquals(RaizErrorCode.NETWORK_ERROR.toUiText(), vm.ui.error)
        assertFalse(vm.ui.loading)
        assertNull(vm.ui.territory)

        fake.simulateReturns("list_territories", Scv.toVec(listOf(ScWrite.bytes32(TERRITORY))))
        vm.refresh()
        assertNull(vm.ui.error)
        assertEquals("La Candelaria", vm.ui.territory?.name)
    }

    @Test
    fun `un territorio sin nombre legible sigue en la lista`() {
        fake.onSimulate("get_territory") { call ->
            when {
                call.isFor(OTHER_TERRITORY) -> ChainResult.Ok(territory(OTHER_TERRITORY, name = " "))
                else -> ChainResult.Ok(territory())
            }
        }
        assertEquals(
            listOf(TerritoryChoice(OTHER_TERRITORY, null), TerritoryChoice(TERRITORY, "La Candelaria")),
            viewModel().ui.territories,
        )
    }

    @Test
    fun `lo que no se pudo leer no se muestra como cero`() {
        val down = { _: ContractCall -> ChainResult.Failed(ChainFailure.Network("sin red")) }
        for (function in listOf("list_merchants", "list_active_proposals", "get_execution_log", "get_vault_shares")) fake.onSimulate(function, down)
        val ui = viewModel().ui

        assertNull(ui.merchantCount)
        assertTrue(ui.proposalsLoadFailed)
        assertNull("el título no dice que haya 0 activas", ui.activeCount)
        assertTrue(ui.executionsLoadFailed)
        assertNull(ui.vaultShares)
        // El saldo del territorio es el mismo dato que get_pool_balance: sirve si este falla.
        assertEquals(700_000L, ui.poolBalance)
        fake.onSimulate("get_pool_balance", down)
        assertEquals(111L, viewModel().ui.poolBalance)
    }

    @Test
    fun `si el territorio no se puede leer se ve el texto del error y nada del host`() {
        fake.onSimulate("get_territory") { ChainResult.Failed(ChainFailure.Network("HostError: Error(Storage, MissingValue)")) }
        val ui = viewModel().ui
        assertNull(ui.territory)
        assertEquals(RaizErrorCode.NETWORK_ERROR.toUiText(), ui.error)
        assertFalse(ui.loading)
    }

    @Test
    fun `si refrescar falla se conserva lo que habia y se dice`() {
        active = listOf(proposalValue(7L, votesFor = 4L, closesAt = NOW - 1))
        talliedEvents = listOf(talliedEvent(5L, "Passed"))
        proposals = mapOf(5L to proposalValue(5L, votesFor = 4L, closesAt = NOW - DAY, status = "Passed"))
        fake.submitConfirms("execute_proposal", Scv.toVoid())
        val vm = viewModel()
        vm.executeProposal(7L)

        val down = { _: ContractCall -> ChainResult.Failed(ChainFailure.Network("sin red")) }
        for (function in listOf("list_territories", "get_territory", "get_pool_balance", "list_active_proposals", "get_execution_log")) {
            fake.onSimulate(function, down)
        }
        fake.onEvents = { ChainResult.Failed(ChainFailure.Network("sin red")) }
        vm.refresh()

        with(vm.ui) {
            assertEquals(RaizErrorCode.NETWORK_ERROR.toUiText(), error)
            assertEquals("La Candelaria", territory?.name)
            assertNull("el fondo no se releyó: no se enseña el de antes como si fuera el de ahora", poolBalance)
            assertEquals(ApprovedSearch.INCOMPLETE, approvedSearch)
        }
        assertEquals("la transacción que se envió sigue a la vista", ProposalPhase.EXECUTED, vm.open(7L).phase)
        assertEquals("la aprobada que ya se encontró, también", 5L, vm.approved(5L).proposal.id)
    }

    @Test
    fun `una respuesta que llega tarde no pinta otro territorio`() {
        val gated = GatedInvoker(fake).apply { holdsCall = { it.function == "get_pool_balance" && it.isFor(TERRITORY) } }
        val vm = viewModel(invoker = gated)
        assertNull("aún espera al primero", vm.ui.territory)

        vm.selectTerritory(OTHER_TERRITORY)
        assertEquals(333L, vm.ui.poolBalance)
        gated.gate.complete(Unit)

        assertEquals(OTHER_TERRITORY, vm.ui.selectedTerritoryId)
        assertEquals("Getsemaní", vm.ui.territory?.name)
        assertEquals(333L, vm.ui.poolBalance)
    }

    @Test
    fun `al cambiar de territorio no queda nada del anterior mientras se lee`() {
        active = listOf(proposalValue(1L))
        log = listOf(execution(8L, NOW - 30 * DAY))
        talliedEvents = listOf(talliedEvent(5L, "Passed"))
        proposals = mapOf(5L to proposalValue(5L, status = "Passed"))
        val gated = GatedInvoker(fake).apply { holdsCall = { it.function == "get_pool_balance" && it.isFor(OTHER_TERRITORY) } }
        val vm = viewModel(invoker = gated)
        assertEquals(5L, vm.approved(5L).proposal.id)

        vm.selectTerritory(OTHER_TERRITORY)
        with(vm.ui) {
            assertTrue(loading)
            assertNull(territory)
            assertNull(poolBalance)
            assertTrue(openCards.isEmpty())
            assertTrue(approvedCards.isEmpty())
            assertEquals(ApprovedSearch.SEARCHING, approvedSearch)
            assertTrue(executions.isEmpty())
        }
    }

    // ── ejecuciones y su enlace ────────────────────────────────────────────

    @Test
    fun `una ejecucion enlaza la transaccion de su evento y nunca su ref_hash`() {
        log = listOf(execution(1L, NOW - DAY), execution(2L, NOW - 9 * DAY), execution(3L, NOW - 2 * DAY))
        executionEvents = listOf(executionEvent(1L))
        val hashes = FakeExecutionHashes()

        val vm = viewModel(hashes = hashes)

        assertEquals(ExecutionLink.Known(txHash(1L)), vm.link(1L))
        assertEquals("su evento ya no está en el RPC", ExecutionLink.Historical, vm.link(2L))
        assertEquals("el barrido fue completo y no estaba", ExecutionLink.Historical, vm.link(3L))
        val linked = vm.ui.executions.mapNotNull { (it.link as? ExecutionLink.Known)?.txHash }
        assertTrue(listOf(1L, 2L, 3L).none { refHash(it) in linked })
        assertEquals("el hash queda guardado para cuando el evento caduque", listOf(Triple(TREASURY, 1L, txHash(1L))), hashes.saved)

        val query = eventQueries().single { it.contractId == TREASURY }
        assertEquals(
            listOf(Scv.toSymbol("execution_v2").toXdrBase64(), ScWrite.bytes32(TERRITORY).toXdrBase64()),
            query.topics.map { it!!.toXdrBase64() },
        )
    }

    @Test
    fun `un hash ya conocido enlaza aunque su evento haya caducado`() {
        log = listOf(execution(1L, NOW - 30 * DAY), execution(2L, NOW - 30 * DAY), execution(3L, NOW - DAY))
        val vm = viewModel(
            hashes = FakeExecutionHashes(stored = mutableMapOf(1L to txHash(1L), 3L to txHash(3L)), archived = mapOf(1L to "77".repeat(32), 2L to txHash(2L))),
        )
        assertEquals(ExecutionLink.Known(txHash(1L), fromArchive = false), vm.link(1L))
        assertEquals(ExecutionLink.Known(txHash(2L), fromArchive = true), vm.link(2L))
        assertEquals(ExecutionLink.Known(txHash(3L), fromArchive = false), vm.link(3L))
        assertTrue("no queda ninguna por buscar", eventQueries().none { it.contractId == TREASURY })
    }

    @Test
    fun `si el barrido falla o no termina no se dice que la ejecucion sea historica`() {
        log = listOf(execution(1L, NOW - DAY), execution(2L, NOW - 9 * DAY))
        for (answer in listOf(ChainResult.Failed(ChainFailure.Network("sin red")), sweep(emptyList(), complete = false))) {
            fake.onEvents = { query -> if (query.contractId == TREASURY) answer else sweep(emptyList()) }
            val vm = viewModel()
            assertEquals(ExecutionLink.Unavailable, vm.link(1L))
            assertEquals("a los 9 días ya no puede estar en el RPC", ExecutionLink.Historical, vm.link(2L))
        }
    }

    @Test
    fun `mientras busca lo dice y a los 90 segundos deja de esperar`() {
        log = listOf(execution(1L, NOW - DAY), execution(2L, NOW - 9 * DAY))
        val gated = GatedInvoker(fake).apply { holdsEvents = { true } }
        val vm = viewModel(invoker = gated)

        // Los datos ya se ven: la búsqueda de eventos no los retiene.
        assertEquals("La Candelaria", vm.ui.territory?.name)
        assertFalse(vm.ui.loading)
        assertEquals(ExecutionLink.Searching, vm.link(1L))
        assertEquals(ExecutionLink.Historical, vm.link(2L))
        assertEquals(ApprovedSearch.SEARCHING, vm.ui.approvedSearch)
        assertNull("el título no dice que haya 0 aprobadas", vm.ui.waitingCount)

        dispatcher.scheduler.advanceTimeBy(89_999L)
        assertEquals(ExecutionLink.Searching, vm.link(1L))
        dispatcher.scheduler.advanceTimeBy(2L)
        assertEquals(ExecutionLink.Unavailable, vm.link(1L))
        assertEquals(ApprovedSearch.INCOMPLETE, vm.ui.approvedSearch)
    }

    // ── aprobadas que nadie ejecutó ────────────────────────────────────────

    @Test
    fun `una aprobada que cerro otra persona aparece con su boton y una ya ejecutada no`() {
        talliedEvents = listOf(
            talliedEvent(5L, "Passed"),
            talliedEvent(6L, "Passed"), // ya ejecutada, según get_proposal
            talliedEvent(7L, "Rejected"),
            talliedEvent(8L, "Passed"), // ya ejecutada, según el registro del Treasury
        )
        proposals = mapOf(
            5L to proposalValue(5L, votesFor = 4L, closesAt = NOW - DAY, status = "Passed"),
            6L to proposalValue(6L, votesFor = 4L, closesAt = NOW - DAY, status = "Executed"),
        )
        log = listOf(execution(8L, NOW - 30 * DAY))
        fake.submitConfirms("execute_proposal", Scv.toVoid(), txHash = "cd".repeat(32))

        val vm = viewModel()

        assertEquals(listOf(5L), vm.ui.approvedCards.map { it.proposal.id })
        assertTrue(vm.approved(5L).canExecute)
        assertTrue(vm.ui.openCards.isEmpty())
        assertEquals(ApprovedSearch.COMPLETE, vm.ui.approvedSearch)
        assertEquals(
            "solo se pregunta por las aprobadas sin ejecución registrada",
            listOf(ScWrite.u64(5L), ScWrite.u64(6L)).map { it.toXdrBase64() },
            simulated("get_proposal").map { it.argXdr("proposal_id") },
        )
        val query = eventQueries().single { it.contractId == GOVERNANCE }
        assertEquals(
            listOf(Scv.toSymbol("proposal_tallied").toXdrBase64(), ScWrite.bytes32(TERRITORY).toXdrBase64()),
            query.topics.map { it!!.toXdrBase64() },
        )

        vm.executeProposal(5L)
        assertEquals(TreasuryClient.EXECUTE_PROPOSAL.call(TREASURY, ScWrite.u64(5L)).asXdr(), signed().single().call.asXdr())
        assertEquals("sigue en su lista, ya ejecutada", ProposalPhase.EXECUTED, vm.approved(5L).phase)
    }

    @Test
    fun `si la busqueda no termina no se afirma que no haya ninguna`() {
        proposals = mapOf(5L to proposalValue(5L, votesFor = 4L, closesAt = NOW - DAY, status = "Passed"))
        val events = listOf(talliedEvent(5L, "Passed"))
        val down = ChainResult.Failed(ChainFailure.Network("sin red"))
        fun search(tallies: ChainResult<EventSweep<ContractEvent>>): DashboardUiState {
            fake.onEvents = { query -> if (query.contractId == GOVERNANCE) tallies else sweep(emptyList()) }
            return viewModel().ui
        }

        with(search(sweep(events, complete = false))) {
            assertEquals(ApprovedSearch.INCOMPLETE, approvedSearch)
            assertEquals("lo encontrado se ve", listOf(5L), approvedCards.map { it.proposal.id })
            assertEquals(1, waitingCount)
        }
        with(search(down)) {
            assertEquals(ApprovedSearch.INCOMPLETE, approvedSearch)
            assertTrue(approvedCards.isEmpty())
            assertNull("el título no dice que haya 0 aprobadas", waitingCount)
        }
        // Una que no se pudo leer puede seguir aprobada.
        with(search(sweep(events + talliedEvent(6L, "Passed")))) {
            assertEquals(ApprovedSearch.INCOMPLETE, approvedSearch)
            assertEquals(listOf(5L), approvedCards.map { it.proposal.id })
        }
        with(search(sweep(emptyList()))) {
            assertEquals(ApprovedSearch.COMPLETE, approvedSearch)
            assertEquals(0, waitingCount)
        }
    }

    @Test
    fun `mientras se vuelve a buscar no desaparecen las ya encontradas`() {
        talliedEvents = listOf(talliedEvent(5L, "Passed"), talliedEvent(6L, "Passed"))
        proposals = listOf(5L, 6L).associateWith { proposalValue(it, votesFor = 4L, closesAt = NOW - DAY, status = "Passed") }
        val gated = GatedInvoker(fake)
        val vm = viewModel(invoker = gated)
        assertEquals(listOf(5L, 6L), vm.ui.approvedCards.map { it.proposal.id })

        // Otra persona ejecuta la 6; el registro ya la trae y la búsqueda nueva aún no termina.
        log = listOf(execution(6L, NOW - 30 * DAY))
        gated.holdsEvents = { true }
        vm.refresh()
        assertEquals(ApprovedSearch.SEARCHING, vm.ui.approvedSearch)
        assertEquals(listOf(5L), vm.ui.approvedCards.map { it.proposal.id })
    }

    @Test
    fun `una ya encontrada se vuelve a comprobar aunque su evento ya no este`() {
        talliedEvents = listOf(talliedEvent(5L, "Passed"))
        proposals = mapOf(5L to proposalValue(5L, votesFor = 4L, closesAt = NOW - DAY, status = "Passed"))
        val vm = viewModel()
        assertEquals(5L, vm.approved(5L).proposal.id)

        // Su evento sale del RPC, otra persona la ejecuta y el registro de ejecuciones no se puede leer.
        talliedEvents = emptyList()
        proposals = mapOf(5L to proposalValue(5L, votesFor = 4L, closesAt = NOW - DAY, status = "Executed"))
        fake.onSimulate("get_execution_log") { ChainResult.Failed(ChainFailure.Network("sin red")) }
        vm.refresh()

        assertTrue(vm.ui.executionsLoadFailed)
        assertEquals(emptyList<Long>(), vm.ui.approvedCards.map { it.proposal.id })
    }

    // ── contar y ejecutar ──────────────────────────────────────────────────

    @Test
    fun `una cuenta G ejecuta con los argumentos exactos y la tarjeta queda con su transaccion`() {
        active = listOf(proposalValue(7L, votesFor = 4L, closesAt = NOW - 1))
        val tx = "cd".repeat(32)
        fake.submitConfirms("execute_proposal", Scv.toVoid(), txHash = tx)
        val hashes = FakeExecutionHashes()
        val vm = viewModel(hashes = hashes)
        assertTrue(vm.open(7L).canExecute)
        val reads = simulated("get_territory").size

        active = emptyList()
        log = listOf(execution(7L, NOW))
        vm.executeProposal(7L)

        val sent = signed().single()
        assertEquals(TreasuryClient.EXECUTE_PROPOSAL.call(TREASURY, ScWrite.u64(7L)).asXdr(), sent.call.asXdr())
        assertEquals(SIGNER, sent.signer)
        with(vm.open(7L)) {
            assertEquals(ProposalPhase.EXECUTED, phase)
            assertEquals(ProposalActionState.Sent(txText(R.string.dashboard_proposal_executed_tx, tx), tx, settled = true), action)
            assertFalse(canExecute)
            assertFalse(canCloseVoting)
        }
        assertTrue("se relee el territorio", simulated("get_territory").size > reads)
        assertEquals("la fila nueva enlaza la transacción que envió la app", ExecutionLink.Known(tx), vm.link(7L))
        assertEquals(listOf(Triple(TREASURY, 7L, tx)), hashes.saved)
    }

    @Test
    fun `una wallet passkey ejecuta por su kit con los argumentos exactos`() {
        active = listOf(proposalValue(7L, votesFor = 4L, closesAt = NOW - 1))
        val kit = FakeSmartAccountCaller(PAYER)
        fake.transactionConfirms(Scv.toVoid())
        val vm = viewModel(signer = passkey(kit))

        vm.executeProposal(7L)

        assertEquals(TreasuryClient.EXECUTE_PROPOSAL.call(TREASURY, ScWrite.u64(7L)).asXdr(), kit.calls.single().asXdr())
        assertTrue("nada sale por la puerta de las cuentas", signed().isEmpty())
        assertEquals(ProposalPhase.EXECUTED, vm.open(7L).phase)
        assertEquals(FakeContractInvoker.TX_HASH, (vm.open(7L).action as ProposalActionState.Sent).txHash)
    }

    @Test
    fun `una cuenta G cierra la votacion con los argumentos exactos y dice como quedo`() {
        active = listOf(proposalValue(3L, votesFor = 1L, closesAt = NOW - 1))
        val tx = "cd".repeat(32)
        fake.submitConfirms("tally", status("Rejected"), txHash = tx)
        val vm = viewModel()
        assertTrue(vm.open(3L).canCloseVoting)

        active = emptyList()
        vm.closeVoting(3L)

        val sent = signed().single()
        assertEquals(GovernanceClient.TALLY.call(GOVERNANCE, ScWrite.u64(3L)).asXdr(), sent.call.asXdr())
        assertEquals(SIGNER, sent.signer)
        with(vm.open(3L)) {
            assertEquals(ProposalPhase.REJECTED, phase)
            assertEquals(ProposalActionState.Sent(txText(R.string.dashboard_proposal_tally_rejected_tx, tx), tx, settled = true), action)
            assertFalse(canCloseVoting)
        }
    }

    @Test
    fun `una wallet passkey cierra la votacion por su kit y la aprobada queda lista para ejecutar`() {
        active = listOf(proposalValue(3L, votesFor = 1L, closesAt = NOW - 1))
        val kit = FakeSmartAccountCaller(PAYER)
        fake.transactionConfirms(status("Passed"))
        val vm = viewModel(signer = passkey(kit))

        active = emptyList()
        vm.closeVoting(3L)

        assertEquals(GovernanceClient.TALLY.call(GOVERNANCE, ScWrite.u64(3L)).asXdr(), kit.calls.single().asXdr())
        assertTrue(signed().isEmpty())
        assertTrue("ya no está entre las activas", vm.ui.openCards.isEmpty())
        with(vm.approved(3L)) {
            assertEquals(ProposalPhase.PASSED, phase)
            assertTrue(canExecute)
            assertEquals(
                ProposalActionState.Sent(txText(R.string.dashboard_proposal_tally_passed_tx, FakeContractInvoker.TX_HASH), FakeContractInvoker.TX_HASH, settled = true),
                action,
            )
        }

        fake.transactionConfirms(Scv.toVoid())
        vm.executeProposal(3L)
        assertEquals(TreasuryClient.EXECUTE_PROPOSAL.call(TREASURY, ScWrite.u64(3L)).asXdr(), kit.calls.last().asXdr())
        assertEquals(ProposalPhase.EXECUTED, vm.approved(3L).phase)
    }

    @Test
    fun `una wallet passkey sin su kit no envia nada`() {
        active = listOf(proposalValue(7L, votesFor = 4L, closesAt = NOW - 1))
        val vm = viewModel(signer = WalletSigner.SmartAccount(PAYER) { null })
        vm.executeProposal(7L)
        assertTrue(nothingSent())
        assertEquals(ProposalActionState.Failed(RaizErrorCode.UNAUTHORIZED.toUiText()), vm.open(7L).action)
    }

    @Test
    fun `sin wallet lo dice y no envia nada`() {
        active = listOf(proposalValue(7L, votesFor = 4L, closesAt = NOW - 1), proposalValue(8L, votesFor = 0L, closesAt = NOW - 1))
        val vm = viewModel(signer = null)
        vm.executeProposal(7L)
        vm.closeVoting(8L)
        assertTrue(nothingSent())
        assertEquals(UiText.Resource(R.string.dashboard_proposal_execute_error_no_wallet), (vm.open(7L).action as ProposalActionState.Failed).text)
        assertEquals(UiText.Resource(R.string.dashboard_proposal_close_error_no_wallet), (vm.open(8L).action as ProposalActionState.Failed).text)
    }

    @Test
    fun `un error del contrato se ve con su texto y deja cerrar la votacion`() {
        active = listOf(proposalValue(7L, votesFor = 4L, closesAt = NOW - 1))
        val noFunds = UiText.Resource(R.string.dashboard_proposal_execute_error_no_funds)
        val cases = listOf(
            Triple(106L, POOL, noFunds), // Pool.withdraw_to: el fondo no alcanza
            Triple(10L, ASSET, noFunds), // el contrato del activo
            Triple(301L, TREASURY, RaizErrorCode.PROPOSAL_NOT_PASSED.toUiText()),
            Triple(205L, GOVERNANCE, RaizErrorCode.PROPOSAL_NOT_FOUND.toUiText()),
        )
        val vm = viewModel()
        for ((number, contract, text) in cases) {
            fake.submitFails("execute_proposal", number, contract)
            val reads = simulated("get_territory").size
            vm.executeProposal(7L)
            assertEquals("$number", ProposalActionState.Failed(text), vm.open(7L).action)
            assertTrue("$number: se puede repetir", vm.open(7L).canExecute)
            assertTrue("$number: o dejarla contada", vm.open(7L).canCloseVoting)
            assertTrue("$number: pudo ejecutarla otra persona, se relee", simulated("get_territory").size > reads)
        }

        fake.submitFails("tally", 205L, GOVERNANCE)
        vm.closeVoting(7L)
        assertEquals(ProposalActionState.Failed(RaizErrorCode.PROPOSAL_NOT_FOUND.toUiText()), vm.open(7L).action)
        vm.refresh()
        assertNull("refrescar quita el aviso del fallo", vm.open(7L).action)
    }

    @Test
    fun `una transaccion sin veredicto no se repite hasta refrescar`() {
        active = listOf(proposalValue(7L, votesFor = 4L, closesAt = NOW - 1), proposalValue(8L, votesFor = 0L, closesAt = NOW - 1))
        fake.submitPending("execute_proposal")
        fake.submitPending("tally")
        val vm = viewModel()
        val pending = ProposalActionState.Sent(
            txText(R.string.dashboard_proposal_pending_tx, FakeContractInvoker.TX_HASH),
            FakeContractInvoker.TX_HASH,
            settled = false,
        )

        vm.executeProposal(7L)
        vm.closeVoting(8L)
        assertEquals(pending, vm.open(7L).action)
        assertEquals(pending, vm.open(8L).action)
        assertFalse(vm.open(7L).canExecute)
        assertFalse(vm.open(8L).canCloseVoting)

        vm.executeProposal(7L)
        vm.closeVoting(8L)
        assertEquals("cada una salió una sola vez", 2, signed().size)

        vm.refresh()
        assertTrue("la red dice que sigue activa: se ofrece otra vez", vm.open(7L).canExecute)
        assertTrue(vm.open(8L).canCloseVoting)
    }

    @Test
    fun `una ejecucion que entro sin valor legible cuenta como ejecutada`() {
        active = listOf(proposalValue(7L, votesFor = 4L, closesAt = NOW - 1))
        val tx = "cd".repeat(32)
        fake.submitConfirms("execute_proposal", Scv.toSymbol("otra_forma"), txHash = tx)
        val vm = viewModel()
        vm.executeProposal(7L)
        assertEquals(ProposalPhase.EXECUTED, vm.open(7L).phase)
        assertEquals(tx, (vm.open(7L).action as ProposalActionState.Sent).txHash)
    }

    @Test
    fun `un recuento que no dejo la votacion resuelta no se repite hasta refrescar`() {
        val tx = "cd".repeat(32)
        val cases = listOf(
            // La hora del teléfono va por delante de la red.
            status("Active") to R.string.dashboard_proposal_tally_open_tx,
            // Entró, pero su resultado no se pudo leer.
            Scv.toVoid() to R.string.dashboard_proposal_tally_done_tx,
        )
        for ((value, text) in cases) {
            active = listOf(proposalValue(8L, votesFor = 0L, closesAt = NOW - 1))
            fake.submitConfirms("tally", value, txHash = tx)
            val vm = viewModel()
            vm.closeVoting(8L)
            assertEquals(ProposalActionState.Sent(txText(text, tx), tx, settled = false), vm.open(8L).action)
            assertFalse(vm.open(8L).canCloseVoting)
            vm.refresh()
            assertTrue(vm.open(8L).canCloseVoting)
        }
    }

    @Test
    fun `si al cerrarla ya estaba ejecutada lo dice`() {
        active = listOf(proposalValue(8L, votesFor = 0L, closesAt = NOW - 1))
        fake.submitConfirms("tally", status("Executed"))
        val vm = viewModel()
        vm.closeVoting(8L)
        with(vm.open(8L)) {
            assertEquals(ProposalPhase.EXECUTED, phase)
            assertEquals(txText(R.string.dashboard_proposal_tally_executed_tx, FakeContractInvoker.TX_HASH), (action as ProposalActionState.Sent).text)
            assertFalse(canExecute)
        }
    }

    @Test
    fun `lo que la tarjeta no ofrece no se envia`() {
        active = listOf(
            proposalValue(1L, votesFor = 4L, closesAt = NOW + DAY), // abierta
            proposalValue(2L, votesFor = 0L, closesAt = NOW - 1), // cerrada sin votos
        )
        val vm = viewModel()
        vm.executeProposal(1L)
        vm.closeVoting(1L)
        vm.executeProposal(2L)
        vm.executeProposal(99L)
        assertTrue(nothingSent())
    }

    @Test
    fun `dos toques seguidos envian una sola vez`() {
        active = listOf(proposalValue(7L, votesFor = 4L, closesAt = NOW - 1))
        val kit = FakeSmartAccountCaller(PAYER)
        lateinit var vm: DashboardViewModel
        kit.answer = {
            // Segundo toque mientras la persona está ante el diálogo de la passkey.
            assertEquals(ProposalActionState.Submitting, vm.open(7L).action)
            vm.executeProposal(7L)
            SmartAccountSubmission.Applied(FakeContractInvoker.TX_HASH, FakeContractInvoker.LEDGER)
        }
        fake.transactionConfirms(Scv.toVoid())
        vm = viewModel(signer = passkey(kit))
        vm.executeProposal(7L)
        assertEquals(1, kit.calls.size)
    }

    @Test
    fun `una que aprobo mi recuento y ejecuto otra persona deja de ofrecerse`() {
        active = listOf(proposalValue(3L, votesFor = 1L, closesAt = NOW - 1))
        fake.submitConfirms("tally", status("Passed"))
        val vm = viewModel()
        active = emptyList()
        vm.closeVoting(3L)
        assertTrue(vm.approved(3L).canExecute)

        log = listOf(execution(3L, NOW))
        vm.refresh()
        assertEquals(ProposalPhase.EXECUTED, vm.approved(3L).phase)
        assertFalse(vm.approved(3L).canExecute)
    }

    @Test
    fun `lo enviado en un territorio no recarga ni cambia el que se esta viendo`() {
        active = listOf(proposalValue(7L, votesFor = 4L, closesAt = NOW - 1))
        fake.submitConfirms("execute_proposal", Scv.toVoid())
        val kit = FakeSmartAccountCaller(PAYER)
        lateinit var vm: DashboardViewModel
        kit.answer = {
            vm.selectTerritory(OTHER_TERRITORY)
            SmartAccountSubmission.Applied(FakeContractInvoker.TX_HASH, FakeContractInvoker.LEDGER)
        }
        fake.transactionConfirms(Scv.toVoid())
        vm = viewModel(signer = passkey(kit))
        vm.executeProposal(7L)

        assertEquals(OTHER_TERRITORY, vm.ui.selectedTerritoryId)
        assertEquals("Getsemaní", vm.ui.territory?.name)
        assertTrue(vm.ui.openCards.isEmpty())

        vm.selectTerritory(TERRITORY)
        assertEquals("al volver, su tarjeta sigue con su transacción", ProposalPhase.EXECUTED, vm.open(7L).phase)
    }

    // ── lo que sale de la interfaz ─────────────────────────────────────────

    @Test
    fun `no queda nada de visitantes unicos de verified ni de la comision`() {
        val gone = Regex("verified|verifiable|unique|tourist|fee|commission", RegexOption.IGNORE_CASE)
        val state = listOf(DashboardUiState::class, DashboardExecution::class, ProposalCard::class)
            .flatMap { type -> type.java.declaredFields.map { "${type.simpleName}.${it.name}" } }
        assertEquals(emptyList<String>(), state.filter(gone::containsMatchIn))

        val files = StringResourceCheck.readFolders()
        val texts = Regex("turistas? únicos?|unique payers|comisión|\\bfee\\b|verificable|verifiable", RegexOption.IGNORE_CASE)
        for (path in listOf("values/strings_dashboard.xml", "values-es/strings_dashboard.xml")) {
            val entries = StringResourceCheck.strings(files, path)
            assertEquals(path, emptySet<String>(), entries.filter { (key, text) -> key.endsWith("unique_payers") || texts.containsMatchIn(text) }.keys)
        }
    }

    @Test
    fun `el estado de una propuesta contada aqui sale del contrato`() {
        active = listOf(proposalValue(3L, votesFor = 0L, closesAt = NOW - 1))
        fake.submitConfirms("tally", status("Rejected"))
        val vm = viewModel()
        vm.closeVoting(3L)
        // La lista atrasada aún la trae como activa: manda el resultado de la transacción.
        assertEquals(ProposalStatus.REJECTED, vm.open(3L).proposal.status)
        assertFalse(vm.open(3L).canCloseVoting)
    }
}
