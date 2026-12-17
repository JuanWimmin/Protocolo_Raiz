package com.raiz.app.data.stellar

import com.raiz.app.data.chain.ChainFailure
import com.raiz.app.data.chain.ChainResult
import com.raiz.app.data.chain.DeploymentsV2Source
import com.raiz.app.data.chain.FakeContractInvoker
import com.raiz.app.data.chain.GovernanceClient
import com.raiz.app.data.chain.PoolClient
import com.raiz.app.data.chain.ScWrite
import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.chain.V2Fixtures.GOVERNANCE
import com.raiz.app.data.chain.V2Fixtures.MERCHANT
import com.raiz.app.data.chain.V2Fixtures.POOL
import com.raiz.app.data.chain.V2Fixtures.SIGNER
import com.raiz.app.data.chain.V2Fixtures.TERRITORY
import com.raiz.app.data.chain.asXdr
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.model.RoleContext
import com.raiz.app.data.model.UserRole
import com.raiz.app.data.wallet.DeviceSignerWallet
import com.raiz.app.data.wallet.FakeSignerWallet
import com.raiz.app.ui.dashboard.DashboardFixtures
import com.raiz.app.ui.dashboard.OTHER_TERRITORY
import com.raiz.app.ui.dashboard.isFor
import com.raiz.app.ui.governance.GovernanceFixtures.credentialValue
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * C6, apartado 4: el rol de la wallet contra v2. Residente por su credencial en Governance, con el
 * canje reciente de respaldo mientras la red no la muestra; comercio por `get_merchant`, sin recorrer
 * los territorios; pagador si no es ninguna de las dos.
 */
class RoleResolverTest {
    private val fake = FakeContractInvoker()

    private val tourist = RoleContext(UserRole.TOURIST)
    private val unconfirmed = RoleContext(UserRole.TOURIST, confirmed = false)
    private val resident = RoleContext(UserRole.RESIDENT, TERRITORY, "La Candelaria")

    init {
        fake.onSimulate("get_territory") { call ->
            ChainResult.Ok(DashboardFixtures.territory(name = if (call.isFor(TERRITORY)) "La Candelaria" else "Getsemaní"))
        }
        notAResident()
        notAMerchant()
    }

    private fun notAResident() = fake.simulateFails("get_credential", 203L, GOVERNANCE)

    private fun notAMerchant() = fake.simulateFails("get_merchant", 104L, POOL)

    private fun down(function: String) = fake.onSimulate(function) { ChainResult.Failed(ChainFailure.Network("sin red")) }

    private fun resolver(redeemed: Map<String, String> = emptyMap()) = RoleResolver(
        GovernanceClient(fake, V2Fixtures.source),
        PoolClient(fake, V2Fixtures.source),
        FakeSignerWallet(signer = null, redeemed = redeemed),
    )

    private fun functions() = fake.calls.map { it.function }

    @Test
    fun `es residente por su credencial en la red`() = runTest {
        fake.simulateReturns("get_credential", credentialValue(SIGNER, issuedAt = 500L))
        val resolver = resolver()

        assertEquals(resident, resolver.resolve(SIGNER))
        assertEquals(GovernanceClient.GET_CREDENTIAL.call(GOVERNANCE, ScWrite.address(SIGNER)).asXdr(), fake.calls.first().asXdr())
        assertTrue("la credencial basta: no se pregunta si es comercio", "get_merchant" !in functions())

        val reads = fake.records.size
        assertEquals(resident, resolver.resolve(SIGNER))
        assertEquals("lo que dijo la red queda en memoria", reads, fake.records.size)
    }

    @Test
    fun `si la red y el canje no coinciden manda la red`() = runTest {
        fake.simulateReturns("get_credential", credentialValue(SIGNER, issuedAt = 500L, territory = OTHER_TERRITORY))
        assertEquals(
            RoleContext(UserRole.RESIDENT, OTHER_TERRITORY, "Getsemaní"),
            resolver(redeemed = mapOf(SIGNER to TERRITORY)).resolve(SIGNER),
        )
    }

    @Test
    fun `el canje reciente vale mientras la credencial no se ve, y no se queda en memoria`() = runTest {
        val resolver = resolver(redeemed = mapOf(SIGNER to TERRITORY.uppercase()))
        assertEquals("la red dice que aún no hay credencial", resident, resolver.resolve(SIGNER))
        down("get_credential")
        assertEquals("la red no contesta", resident, resolver.resolve(SIGNER))

        // En cuanto se ve, manda la de la red, también en la misma sesión.
        fake.simulateReturns("get_credential", credentialValue(SIGNER, issuedAt = 500L, territory = OTHER_TERRITORY))
        assertEquals(RoleContext(UserRole.RESIDENT, OTHER_TERRITORY, "Getsemaní"), resolver.resolve(SIGNER))
    }

    @Test
    fun `pasada la hora del canje manda la red`() = runTest {
        var now = 1_800_000_000_000L
        val prefs = FakeSharedPreferences()
        val territories = RedeemedTerritories({ prefs }, "territory:", "at:", now = { now })
        territories.save(SIGNER, TERRITORY)
        val wallet = DeviceSignerWallet({ false }, { SIGNER }, { null }, { null }, territories::recent)
        val resolver = RoleResolver(GovernanceClient(fake, V2Fixtures.source), PoolClient(fake, V2Fixtures.source), wallet)

        assertEquals(resident, resolver.resolve(SIGNER))
        now += 3_600_001L
        assertEquals("le revocaron la credencial: ya no es residente", tourist, resolver.resolve(SIGNER))
    }

    @Test
    fun `es comercio por get_merchant, sin recorrer los territorios`() = runTest {
        fake.simulateReturns("get_merchant", DashboardFixtures.merchant(MERCHANT))
        val resolver = resolver()

        assertEquals(RoleContext(UserRole.MERCHANT, TERRITORY, "La Candelaria"), resolver.resolve(MERCHANT))
        val asked = fake.calls.single { it.function == "get_merchant" }
        assertEquals(PoolClient.GET_MERCHANT.call(POOL, ScWrite.address(MERCHANT)).asXdr(), asked.asXdr())
        assertTrue(functions().none { it == "list_territories" || it == "list_merchants" })
    }

    @Test
    fun `un comercio que ademas es residente es residente`() = runTest {
        fake.simulateReturns("get_credential", credentialValue(SIGNER, issuedAt = 500L))
        fake.simulateReturns("get_merchant", DashboardFixtures.merchant(SIGNER))
        assertEquals(UserRole.RESIDENT, resolver().resolve(SIGNER).role)
    }

    @Test
    fun `es pagador si no es ninguna, y solo se recuerda si lo dijo la red`() = runTest {
        val sure = resolver()
        assertEquals(tourist, sure.resolve(SIGNER))
        val reads = fake.records.size
        assertEquals(tourist, sure.resolve(SIGNER))
        assertEquals(reads, fake.records.size)

        // Con la red caída no se sabe: se entra como pagador, pero se vuelve a preguntar.
        for (function in listOf("get_credential", "get_merchant")) {
            notAResident()
            notAMerchant()
            down(function)
            val unsure = resolver()
            assertEquals(unconfirmed, unsure.resolve(SIGNER))
            fake.simulateReturns("get_credential", credentialValue(SIGNER, issuedAt = 500L))
            assertEquals(function, resident, unsure.resolve(SIGNER))
        }
    }

    @Test
    fun `invalidar vuelve a preguntar`() = runTest {
        val resolver = resolver()
        assertEquals(tourist, resolver.resolve(SIGNER))
        fake.simulateReturns("get_credential", credentialValue(SIGNER, issuedAt = 500L))
        assertEquals("sin invalidar, lo que ya sabía", tourist, resolver.resolve(SIGNER))
        resolver.invalidate()
        assertEquals(resident, resolver.resolve(SIGNER))
    }

    @Test
    fun `sin el nombre del territorio queda el principio de su identificador`() = runTest {
        fake.simulateReturns("get_credential", credentialValue(SIGNER, issuedAt = 500L))
        down("get_territory")
        assertEquals(RoleContext(UserRole.RESIDENT, TERRITORY, TERRITORY.take(8) + "…"), resolver().resolve(SIGNER))
    }

    @Test
    fun `sin despliegue de v2 entra como pagador y no se recuerda`() = runTest {
        var deployed = false
        val source = DeploymentsV2Source {
            if (deployed) V2Fixtures.source.load() else RaizResult.Error(RaizErrorCode.NOT_FOUND, "deployments.v2")
        }
        val resolver = RoleResolver(GovernanceClient(fake, source), PoolClient(fake, source), FakeSignerWallet(null))
        assertEquals(unconfirmed, resolver.resolve(SIGNER))
        assertTrue(fake.records.isEmpty())

        deployed = true
        fake.simulateReturns("get_credential", credentialValue(SIGNER, issuedAt = 500L))
        assertEquals(resident, resolver.resolve(SIGNER))
    }
}
