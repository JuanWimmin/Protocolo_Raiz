package com.raiz.app.ui.treasury

import com.raiz.app.R
import com.raiz.app.data.chain.ChainFailure
import com.raiz.app.data.chain.ChainResult
import com.raiz.app.data.chain.FakeContractInvoker
import com.raiz.app.data.chain.PoolClient
import com.raiz.app.data.chain.ScWrite
import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.chain.V2Fixtures.TERRITORY
import com.raiz.app.data.chain.YieldSourceClient
import com.raiz.app.data.chain.argXdr
import com.raiz.app.data.model.v2.BlendReserve
import com.raiz.app.ui.governance.GovernanceFixtures
import com.raiz.app.ui.governance.GovernanceFixtures.TERRITORY_NAME
import com.raiz.app.ui.i18n.UiText
import com.raiz.app.ui.pay.MainDispatcherRule
import com.soneso.stellar.sdk.scval.Scv
import com.soneso.stellar.sdk.xdr.toXdrBase64
import java.lang.reflect.Modifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * C5, apartado 4: la tesorería que rinde, contra el Pool v2 y solo de lectura. Por territorio, su
 * fondo líquido, sus shares en el vault y su valor salen de las lecturas; del pool de Blend, lo
 * depositado, la parte en uso y el APY estimado, como en la 0.4.0. La pantalla no ofrece ninguna
 * acción: el relayer solo documenta el vault de v1 y en v2 lo firman el operador o el Treasury.
 */
class YieldViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    private val fake = FakeContractInvoker()
    private val pool = PoolClient(fake, V2Fixtures.source)
    private val source = YieldSourceClient(fake, V2Fixtures.source)

    private fun seedChain() {
        fake.simulateReturns("list_territories", Scv.toVec(listOf(ScWrite.bytes32(TERRITORY))))
        fake.simulateReturns("get_territory", GovernanceFixtures.territoryValue(poolBalance = 840_000L))
        fake.simulateReturns("get_vault_shares", GovernanceFixtures.amount(1_234_567L))
        fake.simulateReturns("get_vault_value", GovernanceFixtures.amount(5_678_900L))
        fake.simulateReturns("apy_hint", Scv.toUint32(1_863u))
        fake.simulateReturns("get_reserve", BLEND_RESERVE)
    }

    private fun simulated(function: String) =
        fake.records.filterIsInstance<FakeContractInvoker.Simulated>().map { it.call }.filter { it.function == function }

    @Test
    fun `lo que se muestra sale de las lecturas del Pool`() {
        seedChain()

        val vm = YieldViewModel(pool, source)

        assertEquals(listOf(TerritoryYield(TERRITORY, TERRITORY_NAME, 840_000L, 1_234_567L, 5_678_900L)), vm.state.value.territories)
        assertNull(vm.state.value.error)
        val territory = ScWrite.bytes32(TERRITORY).toXdrBase64()
        assertEquals(territory, simulated("get_vault_shares").single().argXdr("territory_id"))
        assertEquals(territory, simulated("get_vault_value").single().argXdr("territory_id"))
    }

    @Test
    fun `la pantalla es solo de lectura`() {
        seedChain()
        val vm = YieldViewModel(pool, source)

        vm.refresh()

        assertTrue("solo simula lecturas", fake.records.all { it is FakeContractInvoker.Simulated })
        assertEquals(2, simulated("list_territories").size)
        val public = YieldViewModel::class.java.declaredMethods
            .filter { Modifier.isPublic(it.modifiers) && !it.isSynthetic }
            .map { it.name }
            .toSet()
        assertEquals("ninguna acción: solo el estado y refrescar", setOf("getState", "refresh"), public)
    }

    @Test
    fun `un valor que no se pudo leer no se muestra como cero`() {
        seedChain()
        fake.onSimulate("get_vault_value") { ChainResult.Failed(ChainFailure.Network("sin red")) }

        val vm = YieldViewModel(pool, source)

        val territory = vm.state.value.territories.single()
        assertNull(territory.valueStroops)
        assertEquals(840_000L, territory.fundStroops)
        assertEquals(1_234_567L, territory.shares)
    }

    @Test
    fun `sin la lista de territorios se muestra el error de su codigo`() {
        seedChain()
        fake.onSimulate("list_territories") { ChainResult.Failed(ChainFailure.Network("sin red")) }

        val vm = YieldViewModel(pool, source)

        assertEquals(UiText.Resource(R.string.error_network_error), vm.state.value.error)
        assertTrue(vm.state.value.territories.isEmpty())
    }

    @Test
    fun `del pool de Blend se muestra lo depositado, la parte en uso y el APY estimado`() {
        seedChain()

        val state = YieldViewModel(pool, source).state.value

        assertEquals(BlendReserve(suppliedStroops = 2_200_000_000L, utilizationBps = 5_000L), state.blend)
        assertEquals(1_863L, state.apyBps)
    }

    @Test
    fun `sin leer Blend, los territorios se muestran igual y lo de Blend queda sin valor`() {
        seedChain()
        fake.onSimulate("get_reserve") { ChainResult.Failed(ChainFailure.Network("sin red")) }
        fake.onSimulate("apy_hint") { ChainResult.Failed(ChainFailure.Network("sin red")) }

        val state = YieldViewModel(pool, source).state.value

        assertNull("no es un cero", state.blend)
        assertNull("no es un cero", state.apyBps)
        assertNull(state.error)
        assertEquals(TERRITORY, state.territories.single().territoryId)
    }

    private companion object {
        /** 2 000 000 000 bTokens a 1,1 son 2 200 000 000 stroops (220 USDC); la mitad, prestada. */
        val BLEND_RESERVE = V2Fixtures.structValue(
            mapOf(
                "data" to V2Fixtures.structValue(
                    mapOf(
                        "b_rate" to ScWrite.i128(1_100_000_000_000L),
                        "b_supply" to ScWrite.i128(2_000_000_000L),
                        "d_rate" to ScWrite.i128(1_000_000_000_000L),
                        "d_supply" to ScWrite.i128(1_100_000_000L),
                    ),
                ),
            ),
        )
    }
}
