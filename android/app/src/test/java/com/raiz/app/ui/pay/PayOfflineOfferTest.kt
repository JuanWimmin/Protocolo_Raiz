package com.raiz.app.ui.pay

import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.raiz.app.a11y.AppLanguage
import com.raiz.app.a11y.ScreenRule
import com.raiz.app.data.chain.ChainFailure
import com.raiz.app.data.chain.ChainResult
import com.raiz.app.data.chain.FakeContractInvoker
import com.raiz.app.data.chain.FakeContractInvoker.Companion.contractError
import com.raiz.app.data.chain.FakeSigner
import com.raiz.app.data.chain.PoolClient
import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.model.RaizErrorCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Cuándo ofrece la pantalla de pagar hacerlo sin señal: solo si no llegó a empezar. Si algo pudo salir, se pagaría dos veces. */
@RunWith(RobolectricTestRunner::class)
class PayOfflineOfferTest {

    @get:Rule(order = 0)
    val main = MainDispatcherRule()

    @get:Rule(order = 1)
    val screen = ScreenRule(AppLanguage.SPANISH)

    private var offline = 0

    private val payOffline: () -> Unit = { offline++ }

    private fun show(state: PayUiState, canPay: Boolean = true) = screen.show {
        PayContent(
            state = state,
            onAmountChange = {},
            onToggleContribution = {},
            onRetryQuote = {},
            onConfirm = {},
            onDone = {},
            onHome = {},
            onPayOffline = payOffline.takeIf { canPay },
        )
    }

    private fun offers() = screen.compose.onAllNodesWithText("Pagar sin señal").fetchSemanticsNodes().size

    /** El estado al que llega la pantalla si al buscar el comercio pasa [failure]. */
    private fun loadedWith(failure: ChainFailure): PayUiState {
        val chain = FakeContractInvoker()
        chain.onSimulate("get_merchant") { ChainResult.Failed(failure) }
        val payer = Payer.Account(FakeSigner(V2Fixtures.SIGNER))
        return PayViewModel(PayFixtures.handle(), PoolClient(chain, V2Fixtures.source), FakePayerWallet(payer)).state.value
    }

    /** [TM-PKT-127] */
    @Test
    fun `si no hay red ni para empezar, se ofrece pagar sin señal`() {
        val state = loadedWith(ChainFailure.Network("sin red"))
        assertEquals(PayUiState.Error(RaizErrorCode.NETWORK_ERROR, neverStarted = true), state)
        show(state)
        screen.compose.onNodeWithText("Pagar sin señal").performClick()
        assertEquals(1, offline)
    }

    @Test
    fun `sin un pago listo no se ofrece`() {
        show(PayUiState.Error(RaizErrorCode.NETWORK_ERROR, neverStarted = true), canPay = false)
        assertEquals(0, offers())
    }

    @Test
    fun `con un comercio que no existe tampoco`() {
        val state = loadedWith(contractError(103, V2Fixtures.POOL))
        assertTrue("$state", state is PayUiState.Error && state.code != RaizErrorCode.NETWORK_ERROR && !state.neverStarted)
        show(state)
        assertEquals(0, offers())
    }

    /** [TM-PKT-128] */
    @Test
    fun `tras un pago pendiente no se ofrece pagar sin señal`() {
        show(PayUiState.Pending("ab".repeat(32)))
        assertEquals(0, offers())
    }

    @Test
    fun `si no se sabe si salio, tampoco`() {
        show(PayUiState.OutcomeUnknown)
        assertEquals(0, offers())
    }

    /** Un fallo de red al confirmar puede haber llegado tarde: esa transacción pudo salir. */
    @Test
    fun `tras confirmar, un fallo de red no lo ofrece`() {
        show(PayUiState.Error(RaizErrorCode.NETWORK_ERROR))
        assertEquals(0, offers())
    }
}
