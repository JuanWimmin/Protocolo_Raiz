package com.raiz.app.ui.territory

import com.raiz.app.data.chain.ChainFailure
import com.raiz.app.data.chain.ChainResult
import com.raiz.app.data.chain.DeploymentsV2Source
import com.raiz.app.data.chain.FakeContractInvoker
import com.raiz.app.data.chain.PoolClient
import com.raiz.app.data.chain.ScWrite
import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.chain.V2Fixtures.TERRITORY
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.ui.dashboard.DashboardFixtures
import com.raiz.app.ui.dashboard.OTHER_TERRITORY
import com.raiz.app.ui.dashboard.isFor
import com.soneso.stellar.sdk.scval.Scv
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * C6, apartado 1: la lista de territorios del panel y del mapa sale de `list_territories`, con el
 * nombre que trae cada `get_territory`. Sin despliegue de v2 no hay lista, y no se inventa.
 */
class TerritoriesTest {
    private val fake = FakeContractInvoker()

    private suspend fun read(source: DeploymentsV2Source = V2Fixtures.source) = readTerritories(source, PoolClient(fake, source))

    @Test
    fun `son los registrados en el Pool, en su orden y con su nombre`() = runTest {
        fake.simulateReturns("list_territories", Scv.toVec(listOf(ScWrite.bytes32(OTHER_TERRITORY), ScWrite.bytes32(TERRITORY))))
        fake.onSimulate("get_territory") { call ->
            ChainResult.Ok(DashboardFixtures.territory(name = if (call.isFor(TERRITORY)) "La Candelaria" else "Getsemaní"))
        }
        assertEquals(
            TerritoryList.Ready(listOf(TerritoryChoice(OTHER_TERRITORY, "Getsemaní"), TerritoryChoice(TERRITORY, "La Candelaria"))),
            read(),
        )
    }

    @Test
    fun `un nombre que no se puede leer no esconde el territorio`() = runTest {
        fake.simulateReturns("list_territories", Scv.toVec(listOf(ScWrite.bytes32(OTHER_TERRITORY), ScWrite.bytes32(TERRITORY))))
        fake.onSimulate("get_territory") { call ->
            if (call.isFor(TERRITORY)) ChainResult.Ok(DashboardFixtures.territory(name = "")) else ChainResult.Failed(ChainFailure.Network("sin red"))
        }
        assertEquals(
            TerritoryList.Ready(listOf(TerritoryChoice(OTHER_TERRITORY, null), TerritoryChoice(TERRITORY, null))),
            read(),
        )
    }

    @Test
    fun `si la lista falla devuelve por que y no una lista vacia`() = runTest {
        fake.onSimulate("list_territories") { ChainResult.Failed(ChainFailure.Network("sin red")) }
        assertEquals(TerritoryList.Failed(RaizErrorCode.NETWORK_ERROR), read())
    }

    @Test
    fun `sin despliegue de v2 no lee nada`() = runTest {
        assertEquals(TerritoryList.NoDeployment, read { RaizResult.Error(RaizErrorCode.NOT_FOUND, "deployments.v2") })
        assertTrue(fake.records.isEmpty())
    }

    @Test
    fun `un despliegue que no se puede leer es un error y no una app sin v2`() = runTest {
        assertEquals(
            TerritoryList.Failed(RaizErrorCode.PARSE_ERROR),
            read { RaizResult.Error(RaizErrorCode.PARSE_ERROR, "deployments.v2") },
        )
        assertTrue(fake.records.isEmpty())
    }
}
