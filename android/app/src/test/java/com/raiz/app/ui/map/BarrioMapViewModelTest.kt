package com.raiz.app.ui.map

import com.raiz.app.R
import com.raiz.app.data.chain.ChainFailure
import com.raiz.app.data.chain.ChainResult
import com.raiz.app.data.chain.DeploymentsV2Source
import com.raiz.app.data.chain.FakeContractInvoker
import com.raiz.app.data.chain.PoolClient
import com.raiz.app.data.chain.ScWrite
import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.chain.V2Fixtures.MERCHANT
import com.raiz.app.data.chain.V2Fixtures.OTHER_MERCHANT
import com.raiz.app.data.chain.V2Fixtures.SIGNER
import com.raiz.app.data.chain.V2Fixtures.TERRITORY
import com.raiz.app.data.local.FakeMerchantCache
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.model.v2.GeoCell
import com.raiz.app.data.model.v2.GeoPointE3
import com.raiz.app.data.model.v2.Merchant
import com.raiz.app.ui.dashboard.DashboardFixtures
import com.raiz.app.ui.dashboard.OTHER_TERRITORY
import com.raiz.app.ui.dashboard.isFor
import com.raiz.app.ui.i18n.toUiText
import com.raiz.app.ui.pay.MainDispatcherRule
import com.raiz.app.ui.territory.TerritoryChoice
import com.soneso.stellar.sdk.scval.Scv
import com.soneso.stellar.sdk.xdr.SCValXdr
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * C6, apartado 3: los comercios del mapa salen del Pool v2, cada uno en su celda de una milésima de
 * grado, por territorio; el que no dio nombre se presenta con su categoría; y lo que no se pudo leer no
 * se cuenta como "0 comercios".
 */
class BarrioMapViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    private val fake = FakeContractInvoker()
    private val savedMerchants = FakeMerchantCache()

    private val candelaria = GeoPointE3(4_598, -74_076)
    private val chorro = GeoPointE3(4_599, -74_072)
    private val getsemani = GeoPointE3(10_422, -75_548)

    private var merchants: Map<String, List<SCValXdr>> = mapOf(
        TERRITORY to listOf(merchant(MERCHANT, candelaria), merchant(SIGNER, chorro)),
        OTHER_TERRITORY to listOf(merchant(OTHER_MERCHANT, getsemani, territory = OTHER_TERRITORY)),
    )

    init {
        fake.simulateReturns("list_territories", Scv.toVec(listOf(ScWrite.bytes32(TERRITORY), ScWrite.bytes32(OTHER_TERRITORY))))
        fake.onSimulate("get_territory") { call ->
            ChainResult.Ok(DashboardFixtures.territory(name = if (call.isFor(TERRITORY)) "La Candelaria" else "Getsemaní"))
        }
        fake.onSimulate("list_merchants") { call ->
            ChainResult.Ok(Scv.toVec(merchants.getValue(if (call.isFor(TERRITORY)) TERRITORY else OTHER_TERRITORY)))
        }
    }

    private fun merchant(address: String, cell: GeoPointE3, name: String = "Tienda", category: String = "cafe", territory: String = TERRITORY) =
        V2Fixtures.structValue(
            mapOf(
                "address" to ScWrite.address(address),
                "category" to Scv.toSymbol(category),
                "consent" to Scv.toBytes(ByteArray(32) { 1 }),
                "lat_e3" to Scv.toInt32(cell.latE3),
                "lng_e3" to Scv.toInt32(cell.lngE3),
                "name" to Scv.toString(name),
                "registered_at" to ScWrite.u64(42L),
                "territory_id" to ScWrite.bytes32(territory),
            ),
        )

    private fun viewModel(source: DeploymentsV2Source = V2Fixtures.source) = BarrioMapViewModel(PoolClient(fake, source), source, savedMerchants)

    private val BarrioMapViewModel.ui: BarrioMapUiState get() = state.value

    private fun BarrioMapViewModel.shown(): Map<GeoPointE3, List<String>> = ui.cells.associate { cell -> cell.cell to cell.merchants.map { it.address } }

    @Test
    fun `al abrir se ven los comercios de todos los territorios, cada uno en su celda`() {
        val vm = viewModel()
        assertEquals("y quedan guardados para pagar sin señal", setOf(TERRITORY, OTHER_TERRITORY), savedMerchants.saved.keys)
        assertEquals(listOf(TerritoryChoice(TERRITORY, "La Candelaria"), TerritoryChoice(OTHER_TERRITORY, "Getsemaní")), vm.ui.territories)
        assertNull(vm.ui.selectedTerritoryId)
        assertEquals(mapOf(candelaria to listOf(MERCHANT), chorro to listOf(SIGNER), getsemani to listOf(OTHER_MERCHANT)), vm.shown())
        assertEquals(MapStatus.Loaded(count = 3, incomplete = false), vm.ui.status)
    }

    @Test
    fun `la celda que se dibuja es el cuadrado de una milesima de grado que guarda el contrato`() {
        val ring = GeoCell.corners(viewModel().ui.cells.first { it.cell == candelaria }.cell)
        assertEquals(5, ring.size)
        assertEquals(ring.first(), ring.last())
        assertEquals(4.5975, ring.minOf { it.latitude }, 1e-9)
        assertEquals(4.5985, ring.maxOf { it.latitude }, 1e-9)
        assertEquals(-74.0765, ring.minOf { it.longitude }, 1e-9)
        assertEquals(-74.0755, ring.maxOf { it.longitude }, 1e-9)
    }

    @Test
    fun `elegir un territorio deja solo sus comercios y lleva alli la camara`() {
        val vm = viewModel()

        vm.selectTerritory(TERRITORY)
        assertEquals(mapOf(candelaria to listOf(MERCHANT), chorro to listOf(SIGNER)), vm.shown())
        assertEquals(MapStatus.Loaded(count = 2, incomplete = false), vm.ui.status)
        val first = vm.ui.camera!!
        assertTrue(first.chosen)
        assertEquals(listOf(candelaria, chorro), first.cells)

        // Volver a tocar el mismo chip vuelve a llevar la cámara.
        vm.selectTerritory(TERRITORY)
        val second = vm.ui.camera!!
        assertEquals(first.cells, second.cells)
        assertFalse(first == second)

        // "Todos" los enseña sin mover la cámara.
        vm.selectTerritory(null)
        assertEquals(3, vm.ui.cells.size)
        assertEquals(second, vm.ui.camera)
    }

    @Test
    fun `sin elegir, la camara apunta al ultimo territorio registrado con comercios`() {
        with(viewModel().ui.camera!!) {
            assertFalse("nadie lo eligió: solo vale si no se sigue la ubicación", chosen)
            assertEquals(listOf(getsemani), cells)
        }
        merchants = merchants + (OTHER_TERRITORY to emptyList())
        assertEquals("sin comercios en el último, el anterior", listOf(candelaria, chorro), viewModel().ui.camera!!.cells)
        merchants = merchants + (TERRITORY to emptyList())
        assertNull("sin comercios el mapa se queda donde abre", viewModel().ui.camera)
    }

    @Test
    fun `dos comercios en la misma celda comparten cuadro`() {
        merchants = mapOf(
            TERRITORY to listOf(merchant(MERCHANT, candelaria), merchant(SIGNER, candelaria)),
            OTHER_TERRITORY to emptyList(),
        )
        val vm = viewModel()
        assertEquals(mapOf(candelaria to listOf(MERCHANT, SIGNER)), vm.shown())
        assertEquals("se cuentan comercios, no cuadros", MapStatus.Loaded(count = 2, incomplete = false), vm.ui.status)
    }

    @Test
    fun `un comercio sin nombre se presenta con su categoria`() {
        fun heading(name: String, category: String) =
            merchantHeading(Merchant(MERCHANT, TERRITORY, name, category, candelaria, "00".repeat(32), 42L))

        assertEquals(MerchantHeading("Tienda", R.string.common_category_cafe), heading("Tienda", "cafe"))
        assertEquals(MerchantHeading(null, R.string.common_category_cafe), heading("", "cafe"))
        assertEquals(MerchantHeading(null, R.string.common_category_lodging), heading("  ", "hospedaje"))
        assertEquals("una categoría que la app no conoce", MerchantHeading(null, R.string.common_category_other), heading("", "barberia"))
    }

    @Test
    fun `lo que no se pudo leer no cuenta como cero comercios`() {
        fake.onSimulate("list_merchants") { call ->
            if (call.isFor(TERRITORY)) ChainResult.Failed(ChainFailure.Network("java.net.SocketTimeoutException"))
            else ChainResult.Ok(Scv.toVec(merchants.getValue(OTHER_TERRITORY)))
        }
        val vm = viewModel()
        assertEquals("falta un territorio", MapStatus.Loaded(count = 1, incomplete = true), vm.ui.status)
        assertEquals(listOf(getsemani), vm.ui.camera?.cells)

        vm.selectTerritory(OTHER_TERRITORY)
        assertEquals("el elegido se leyó entero", MapStatus.Loaded(count = 1, incomplete = false), vm.ui.status)
        val before = vm.ui.camera

        vm.selectTerritory(TERRITORY)
        assertEquals(MapStatus.Failed(RaizErrorCode.NETWORK_ERROR.toUiText()), vm.ui.status)
        assertEquals("sin celdas no hay adonde ir", before, vm.ui.camera)

        // Tocar la píldora reintenta, y la cámara va al territorio que se había elegido.
        fake.onSimulate("list_merchants") { call -> ChainResult.Ok(Scv.toVec(merchants.getValue(if (call.isFor(TERRITORY)) TERRITORY else OTHER_TERRITORY))) }
        vm.reload()
        assertEquals(TERRITORY, vm.ui.selectedTerritoryId)
        assertEquals(MapStatus.Loaded(count = 2, incomplete = false), vm.ui.status)
        assertEquals(listOf(candelaria, chorro), vm.ui.camera?.cells)
        assertEquals(true, vm.ui.camera?.chosen)
    }

    @Test
    fun `si la lista de territorios falla se dice por que y se puede reintentar`() {
        fake.onSimulate("list_territories") { ChainResult.Failed(ChainFailure.Network("sin red")) }
        val vm = viewModel()
        assertEquals(MapStatus.Failed(RaizErrorCode.NETWORK_ERROR.toUiText()), vm.ui.status)

        fake.simulateReturns("list_territories", Scv.toVec(listOf(ScWrite.bytes32(TERRITORY))))
        vm.reload()
        assertEquals(MapStatus.Loaded(count = 2, incomplete = false), vm.ui.status)

        // Si vuelve a fallar, los comercios ya leídos no se borran del mapa.
        fake.onSimulate("list_territories") { ChainResult.Failed(ChainFailure.Network("sin red")) }
        vm.reload()
        assertEquals(MapStatus.Loaded(count = 2, incomplete = true), vm.ui.status)
        assertEquals(2, vm.ui.cells.size)
    }

    @Test
    fun `sin despliegue de v2 el mapa lo dice y no inventa comercios`() {
        val vm = viewModel { RaizResult.Error(RaizErrorCode.NOT_FOUND, "deployments.v2") }
        assertEquals(MapStatus.NoDeployment, vm.ui.status)
        assertTrue(vm.ui.territories.isEmpty())
        assertTrue(vm.ui.cells.isEmpty())
        assertTrue(fake.records.isEmpty())
    }
}
