package com.raiz.app.ui.wallet

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.raiz.app.R
import com.raiz.app.a11y.AppLanguage
import com.raiz.app.a11y.ScreenRule
import com.raiz.app.data.chain.V2Fixtures.SIGNER
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.WalletAuthMethod
import com.raiz.app.data.model.WalletState
import com.raiz.app.data.receipts.PassportStats
import com.raiz.app.data.stellar.ClassicAccountSnapshot
import com.raiz.app.ui.i18n.UiText
import com.raiz.app.ui.i18n.toUiText
import com.raiz.app.ui.pocket.HomeLine
import com.raiz.app.ui.wallet.AccountSetupStep.ACTIVATE_TRUSTLINE
import com.raiz.app.ui.wallet.AccountSetupStep.DONE
import com.raiz.app.ui.wallet.AccountSetupStep.FUND_XLM
import com.raiz.app.ui.wallet.AccountSetupStep.REQUEST_USDC
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Inicio: lo que no se ha podido leer no se enseña como un cero, y cada cuenta ve el paso que le falta. */
@RunWith(RobolectricTestRunner::class)
class HomeTest {

    @get:Rule
    val screen = ScreenRule(AppLanguage.SPANISH)

    /** Recién abierta, antes de leer nada. */
    private val unread = WalletUiState.Ready(
        wallet = WalletState(SIGNER, usdcBalanceStroops = null, xlmBalanceStroops = 0L, points = null, WalletAuthMethod.SEED_PHRASE),
        poolBalanceLabel = UiText.Resource(R.string.wallet_pool_offline),
    )
    private var usdcRequests = 0
    private var pocketOpened = 0

    private fun show(state: WalletUiState.Ready, line: HomeLine = HomeLine.None) = screen.show {
        WalletReady(
            state = state,
            offlineLine = line,
            onScanAndPay = {},
            onTransparencyTap = {},
            onFundXlm = {},
            onActivateUsdc = {},
            onRequestUsdc = { usdcRequests++ },
            onNavigateDeposit = {},
            onNavigatePocket = { pocketOpened++ },
            contentPadding = PaddingValues(),
        )
    }

    private fun count(text: String) = screen.compose.onAllNodesWithText(text).fetchSemanticsNodes().size

    @Test
    fun `sin red no hay ceros ni se pide activar la cuenta`() {
        show(unread)
        assertEquals("el saldo, los puntos y el aporte", 3, count("—"))
        assertEquals(0, count("0 USDC"))
        assertEquals(0, count("0"))
        assertEquals(0, count("Paso 1 · Activa tu cuenta"))
    }

    @Test
    fun `sin red el aporte se ve, porque sale del telefono`() {
        val offline = unread.withPassport(SIGNER, PassportStats(contributionStroops = 5_000_000L, merchantsPaid = 1, territories = emptyList()))
        assertNull("el pasaporte enseña los puntos, que no se saben", offline.passport)
        show(offline)
        assertEquals(1, count("0,5 USDC"))
        assertEquals("el saldo y los puntos", 2, count("—"))
    }

    @Test
    fun `lo leido se ensena, tambien si es cero`() {
        show(
            unread.withAccount(balanceStroops = 0L, anchorBalanceStroops = 0L, step = DONE)
                .let { it.copy(wallet = it.wallet.copy(points = 0L)) }
                .withPassport(SIGNER, PassportStats(contributionStroops = 0L, merchantsPaid = 0, territories = emptyList())),
        )
        assertEquals(0, count("—"))
        assertTrue("saldo y aporte", count("0 USDC") >= 2)
    }

    @Test
    fun `el paso que falta sale de la cuenta leida`() {
        fun account(fund: Long?) = ClassicAccountSnapshot(sequence = 1L, xlmStroops = 100L, anchorUsdcStroops = null, fundUsdcStroops = fund)
        assertEquals("no existe en la red", FUND_XLM, setupStep(null))
        assertEquals("sin línea de confianza", ACTIVATE_TRUSTLINE, setupStep(account(fund = null)))
        assertEquals("sin saldo", REQUEST_USDC, setupStep(account(fund = 0L)))
        assertEquals(DONE, setupStep(account(fund = 1L)))
    }

    @Test
    fun `el paso espera a que acabe la accion en marcha, y su error se va al avanzar`() {
        val funding = unread.copy(setupStep = FUND_XLM, setupInProgress = true)
        assertEquals(FUND_XLM, funding.withAccount(0L, 0L, ACTIVATE_TRUSTLINE).setupStep)

        val failed = funding.copy(setupInProgress = false, setupError = RaizErrorCode.NETWORK_ERROR.toUiText())
        assertEquals("sigue en el mismo paso", failed.setupError, failed.withAccount(0L, 0L, FUND_XLM).setupError)
        val next = failed.withAccount(0L, 0L, ACTIVATE_TRUSTLINE)
        assertEquals(ACTIVATE_TRUSTLINE, next.setupStep)
        assertNull(next.setupError)
    }

    @Test
    fun `los 20 USDC de prueba se piden en el paso 3`() {
        show(unread.withAccount(0L, 0L, REQUEST_USDC))
        screen.compose.onNodeWithText(FAUCET).performScrollTo().assertIsEnabled().performClick()
        assertEquals(1, usdcRequests)
        assertEquals("el depósito sigue siendo el botón principal", 1, count("Depositar (anchor de prueba)"))
    }

    @Test
    fun `sin relayer configurado se dice y no se puede pedir`() {
        show(unread.copy(relayerConfigured = false).withAccount(0L, 0L, REQUEST_USDC))
        screen.compose.onNodeWithText(FAUCET).performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun `sin red tambien se ve la fila del pago sin señal, con los pagos que quedan`() {
        show(unread, HomeLine.Ready(count = 5, cap = 260_000_000))
        screen.compose.onNodeWithText("5 pagos listos, de hasta 26 USDC cada uno").performScrollTo().performClick()
        assertEquals(1, pocketOpened)
        assertEquals(1, count("Pagar sin señal · Mis sobres"))
    }

    @Test
    fun `la app publicada ensena las mismas pantallas que la de desarrollo`() {
        // Estos tests corren con la de desarrollo: un botón que solo saliera en ella pasaría por bueno.
        val ui = File("src/main/java/com/raiz/app/ui").walkTopDown().filter { it.extension == "kt" }.toList()
        assertTrue("no encuentro el código de las pantallas", ui.size > 30)
        assertEquals(emptyList<String>(), ui.filter { "BuildConfig.DEBUG" in it.readText() }.map { it.name })
    }

    private companion object {
        const val FAUCET = "USDC demo (Blend) · relayer"
    }
}
