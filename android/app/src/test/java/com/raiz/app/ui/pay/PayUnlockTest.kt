package com.raiz.app.ui.pay

import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.raiz.app.a11y.AppLanguage
import com.raiz.app.a11y.ScreenRule
import com.raiz.app.data.chain.FakeContractInvoker
import com.raiz.app.data.chain.FakeSigner
import com.raiz.app.data.chain.PoolClient
import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.network.ConnectivityMonitor
import com.raiz.app.data.pocket.PayerWorld
import com.raiz.app.ui.pocket.OfflineHomeViewModel
import com.raiz.app.ui.pocket.inbox
import com.raiz.app.ui.security.DeviceConfirm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** Con el bloqueo de la app encendido, un pago con señal no sale sin la huella, el rostro o el PIN. La pantalla va entera, como en la app. */
@RunWith(RobolectricTestRunner::class)
class PayUnlockTest {

    @get:Rule(order = 0)
    val main = MainDispatcherRule()

    @get:Rule(order = 1)
    val screen = ScreenRule(AppLanguage.SPANISH)

    private val chain = FakeContractInvoker()
    private val offline = PayerWorld()

    /** Lo que se pidió confirmar, y lo que sigue si se confirma. */
    private val asked = mutableListOf<Pair<String, () -> Unit>>()

    private fun sent() = chain.records.count { it is FakeContractInvoker.Submitted }

    /** 4,2 USDC de una orden de cobro, y el botón de confirmar. */
    private fun confirms(unlock: Boolean) {
        PayFixtures.seed(chain)
        chain.simulateReturns("pay_merchant", PayFixtures.amount(840_000L))
        chain.submitPending("pay_merchant")
        val wallet = FakePayerWallet(Payer.Account(FakeSigner(V2Fixtures.SIGNER)), unlock)
        val viewModel = PayViewModel(PayFixtures.handle(42_000_000L), PoolClient(chain, V2Fixtures.source), wallet)
        val connectivity = ConnectivityMonitor(RuntimeEnvironment.getApplication(), offline.log)
        val home = OfflineHomeViewModel(offline.inbox(), offline.app.signer, offline.app.clock, offline.phone, connectivity)
        screen.show {
            PayScreen(viewModel = viewModel, offline = home, confirm = DeviceConfirm { title, _, onSuccess -> asked += title to onSuccess })
        }
        screen.compose.onNode(hasText("Confirmar pago")).performScrollTo().performClick()
    }

    /** [TM-PKT-276] */
    @Test
    fun `con el bloqueo encendido, el pago no sale hasta que la persona se identifica`() {
        confirms(unlock = true)
        assertEquals(listOf("Confirmar pago"), asked.map { it.first })
        assertEquals(0, sent())
        screen.compose.run {
            runOnUiThread { asked.single().second() }
            waitForIdle()
        }
        assertEquals(1, sent())
    }

    @Test
    fun `con el bloqueo apagado sale sin pedir nada`() {
        confirms(unlock = false)
        assertEquals(1, sent())
        assertTrue(asked.isEmpty())
    }
}
