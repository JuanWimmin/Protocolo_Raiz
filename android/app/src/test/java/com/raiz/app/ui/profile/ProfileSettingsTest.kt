package com.raiz.app.ui.profile

import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.raiz.app.R
import com.raiz.app.a11y.AppLanguage
import com.raiz.app.a11y.Sample
import com.raiz.app.a11y.ScreenRule
import com.raiz.app.a11y.inBothLanguages
import com.raiz.app.data.model.UserRole
import com.raiz.app.data.model.WalletAuthMethod
import com.raiz.app.data.model.WalletState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.ParameterizedRobolectricTestRunner.Parameters

/** La configuración del perfil, entera. */
@RunWith(ParameterizedRobolectricTestRunner::class)
class ProfileSettingsTest(private val sample: Sample<ProfileUiState>, language: AppLanguage) {

    @get:Rule
    val screen = ScreenRule(language)

    @Test
    fun `lo que se puede pulsar tiene texto o descripcion, y se abre lo que conviene saber`() {
        var opened = 0
        screen.assertLabeled("configuración", sample) { state ->
            ConfigTab(
                state = state,
                unfinished = null,
                appLockEnabled = false,
                appLockAvailable = true,
                onToggleLock = {},
                onRisks = { opened++ },
                onLogout = {},
                onFinishDeposit = {},
                onBecomeMerchant = {},
                onRedeemInvite = {},
            )
        }
        screen.compose.onNodeWithText(screen.compose.activity.getString(R.string.risks_title)).performClick()
        assertEquals(1, opened)
    }

    companion object {
        private val payer = ProfileUiState(WalletState("G…", null, xlmBalanceStroops = 0, points = null, WalletAuthMethod.SEED_PHRASE))

        @JvmStatic
        @Parameters(name = "{0} · {1}")
        fun parameters(): List<Array<Any>> = listOf(
            Sample("de quien paga", controls = 6, payer),
            Sample("de un comercio", controls = 4, payer.copy(savedRole = UserRole.MERCHANT)),
        ).inBothLanguages()
    }
}
