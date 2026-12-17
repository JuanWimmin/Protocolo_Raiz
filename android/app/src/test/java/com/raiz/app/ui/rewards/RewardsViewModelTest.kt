package com.raiz.app.ui.rewards

import com.raiz.app.R
import com.raiz.app.data.chain.ChainFailure
import com.raiz.app.data.chain.ChainResult
import com.raiz.app.data.chain.FakeContractInvoker
import com.raiz.app.data.chain.FakeContractInvoker.Companion.TX_HASH
import com.raiz.app.data.chain.FakeSigner
import com.raiz.app.data.chain.FakeSmartAccountCaller
import com.raiz.app.data.chain.PoolClient
import com.raiz.app.data.chain.RewardsClient
import com.raiz.app.data.chain.ScWrite
import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.chain.V2Fixtures.MERCHANT
import com.raiz.app.data.chain.V2Fixtures.PAYER
import com.raiz.app.data.chain.V2Fixtures.REWARDS
import com.raiz.app.data.chain.V2Fixtures.SIGNER
import com.raiz.app.data.chain.V2Fixtures.TERRITORY
import com.raiz.app.data.chain.argXdr
import com.raiz.app.data.chain.asXdr
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.v2.Reward
import com.raiz.app.data.wallet.FakeSignerWallet
import com.raiz.app.data.wallet.WalletSigner
import com.raiz.app.ui.governance.GovernanceFixtures
import com.raiz.app.ui.governance.GovernanceFixtures.TERRITORY_NAME
import com.raiz.app.ui.i18n.UiText
import com.raiz.app.ui.pay.MainDispatcherRule
import com.soneso.stellar.sdk.scval.Scv
import com.soneso.stellar.sdk.xdr.SCValXdr
import com.soneso.stellar.sdk.xdr.toXdrBase64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * C5, apartado 3: los premios en Rewards v2. Los puntos son los de la wallet (`get_points`), el
 * catálogo sale de los territorios del Pool (`list_territories`) y de `list_rewards`, y el canje lo
 * firma la cuenta `G…` o lo autoriza la passkey por su kit.
 */
class RewardsViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    private val fake = FakeContractInvoker()
    private val rewards = RewardsClient(fake, V2Fixtures.source)
    private val pool = PoolClient(fake, V2Fixtures.source)

    private fun viewModel(signer: WalletSigner? = WalletSigner.Account(FakeSigner(SIGNER))) =
        RewardsViewModel(rewards, pool, FakeSignerWallet(signer))

    private val mochila = Reward(3L, TERRITORY, MERCHANT, "Mochila", "https://example.org/3.png", 100L, 2L)
    private val ruana = Reward(4L, TERRITORY, MERCHANT, "Ruana", "https://example.org/4.png", 900L, 0L)

    private fun rewardValue(reward: Reward): SCValXdr = V2Fixtures.structValue(
        mapOf(
            "artisan" to ScWrite.address(reward.artisan),
            "id" to Scv.toUint64(reward.id.toULong()),
            "image_ref" to Scv.toString(reward.imageRef),
            "name" to Scv.toString(reward.name),
            "points_cost" to Scv.toUint64(reward.pointsCost.toULong()),
            "stock" to Scv.toUint32(reward.stock.toUInt()),
            "territory_id" to ScWrite.bytes32(reward.territoryId),
        ),
    )

    private fun seedChain(points: Long = 250L) {
        fake.simulateReturns("list_territories", Scv.toVec(listOf(ScWrite.bytes32(TERRITORY))))
        fake.simulateReturns("get_territory", GovernanceFixtures.territoryValue())
        fake.simulateReturns("list_rewards", Scv.toVec(listOf(rewardValue(mochila), rewardValue(ruana))))
        fake.simulateReturns("get_points", Scv.toUint64(points.toULong()))
    }

    private fun simulated(function: String) =
        fake.records.filterIsInstance<FakeContractInvoker.Simulated>().map { it.call }.filter { it.function == function }

    @Test
    fun `lo que se muestra sale de las lecturas`() {
        seedChain(points = 250L)

        val vm = viewModel()

        val state = vm.state.value
        assertEquals(250L, state.points)
        assertEquals(listOf(RewardSection(TERRITORY, TERRITORY_NAME, listOf(mochila, ruana))), state.sections)
        assertNull(state.error)
        assertEquals(ScWrite.address(SIGNER).toXdrBase64(), simulated("get_points").single().argXdr("payer"))
        assertEquals(ScWrite.bytes32(TERRITORY).toXdrBase64(), simulated("list_rewards").single().argXdr("territory_id"))
        assertTrue("solo lee", fake.records.all { it is FakeContractInvoker.Simulated })
    }

    @Test
    fun `una cuenta G canjea con los argumentos exactos`() {
        seedChain()
        val redeemTx = "cd".repeat(32)
        fake.submitConfirms("redeem", Scv.toUint64(77uL), txHash = redeemTx)
        val vm = viewModel()

        vm.redeem(mochila)

        val sent = fake.records.filterIsInstance<FakeContractInvoker.Submitted>().single()
        assertEquals(SIGNER, sent.signer)
        assertEquals(RewardsClient.REDEEM.call(REWARDS, ScWrite.address(SIGNER), ScWrite.u64(3L)).asXdr(), sent.call.asXdr())
        assertEquals(RedeemStatus.Ok(77L, redeemTx), vm.state.value.redeemState[3L])
    }

    @Test
    fun `una wallet passkey canjea por su kit`() {
        val kit = FakeSmartAccountCaller(PAYER)
        seedChain()
        fake.transactionConfirms(Scv.toUint64(78uL))
        val vm = viewModel(signer = WalletSigner.SmartAccount(PAYER) { kit })
        assertEquals("los puntos son los del C… de la wallet", ScWrite.address(PAYER).toXdrBase64(), simulated("get_points").single().argXdr("payer"))

        vm.redeem(mochila)

        assertEquals(RewardsClient.REDEEM.call(REWARDS, ScWrite.address(PAYER), ScWrite.u64(3L)).asXdr(), kit.calls.single().asXdr())
        assertTrue(fake.records.none { it is FakeContractInvoker.Submitted || it is FakeContractInvoker.Refused })
        assertEquals(RedeemStatus.Ok(78L, TX_HASH), vm.state.value.redeemState[3L])
    }

    @Test
    fun `sin puntos suficientes se muestra el texto de su codigo`() {
        seedChain()
        fake.submitFails("redeem", 403L, REWARDS)
        val vm = viewModel()

        vm.redeem(mochila)

        val failed = vm.state.value.redeemState[3L] as RedeemStatus.Failed
        assertEquals(RaizErrorCode.INSUFFICIENT_POINTS, failed.code)
        assertEquals(UiText.Resource(R.string.error_insufficient_points), failed.text)
    }

    @Test
    fun `un canje pendiente no invita a canjear otra vez`() {
        seedChain()
        fake.submitPending("redeem", txHash = "ab".repeat(32))
        val vm = viewModel()

        vm.redeem(mochila)
        vm.redeem(mochila)

        assertEquals(RedeemStatus.Pending("ab".repeat(32)), vm.state.value.redeemState[3L])
        assertEquals(1, fake.records.count { it is FakeContractInvoker.Submitted })
    }

    @Test
    fun `unos puntos que no se pudieron leer no se muestran como cero`() {
        seedChain()
        fake.onSimulate("get_points") { ChainResult.Failed(ChainFailure.Network("sin red")) }

        val vm = viewModel()

        assertNull(vm.state.value.points)
        assertEquals(1, vm.state.value.sections.size)
    }

    @Test
    fun `sin la lista de territorios se muestra el error de su codigo`() {
        fake.onSimulate("list_territories") { ChainResult.Failed(ChainFailure.Network("sin red")) }
        fake.simulateReturns("get_points", Scv.toUint64(1uL))

        val vm = viewModel()

        assertEquals(UiText.Resource(R.string.error_network_error), vm.state.value.error)
        assertTrue(vm.state.value.sections.isEmpty())
    }

    @Test
    fun `si no se pueden leer los premios no se dice que no los hay`() {
        seedChain()
        down("list_rewards")

        val vm = viewModel()
        assertEquals(UiText.Resource(R.string.error_network_error), vm.state.value.error)

        // "Reintentar", con la red de vuelta.
        seedChain()
        vm.refresh()
        assertNull(vm.state.value.error)
        assertEquals(listOf(mochila, ruana), vm.state.value.sections.single().rewards)
    }

    @Test
    fun `al volver a la pantalla se releen los puntos, y lo que no se puede leer se queda como estaba`() {
        seedChain(points = 0L)
        val vm = viewModel()
        assertEquals(0L, vm.state.value.points)

        seedChain(points = 2L)
        vm.refresh()
        assertEquals(2L, vm.state.value.points)

        val before = vm.state.value
        for (functions in listOf(listOf("list_territories"), listOf("list_rewards"), listOf("get_points", "list_territories"))) {
            seedChain(points = 2L)
            functions.forEach(::down)
            vm.refresh()
            assertEquals("$functions", before, vm.state.value)
        }
    }

    private fun down(function: String) = fake.onSimulate(function) { ChainResult.Failed(ChainFailure.Network("sin red")) }
}
