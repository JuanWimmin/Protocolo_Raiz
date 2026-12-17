package com.raiz.app.a11y

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.raiz.app.R
import com.raiz.app.data.consent.ConsentBlock
import com.raiz.app.data.consent.MerchantConsent
import com.raiz.app.data.model.MerchantCategory
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.v2.GeoPointE3
import com.raiz.app.ui.become_merchant.BecomeMerchantContent
import com.raiz.app.ui.become_merchant.BecomeMerchantUiState
import com.raiz.app.ui.become_merchant.ConsentState
import com.raiz.app.ui.become_merchant.OnboardingStep
import com.raiz.app.ui.become_merchant.TerritoriesState
import com.raiz.app.ui.become_merchant.TerritoryOption
import com.raiz.app.ui.i18n.UiText
import com.raiz.app.ui.i18n.textRes
import com.raiz.app.ui.i18n.toUiText
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.ParameterizedRobolectricTestRunner.Parameters
import org.robolectric.RobolectricTestRunner

/**
 * El registro de comercio (C4): sus tres pasos y el éxito. El mapa del paso 3 no se monta (Mapbox es una
 * vista nativa): lo que se pulsa dentro de él queda fuera de este test.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
class BecomeMerchantA11yTest(private val sample: Sample<BecomeMerchantUiState>, language: AppLanguage) {

    @get:Rule
    val screen = ScreenRule(language)

    @Test
    fun `lo que se puede pulsar tiene texto o descripcion`() =
        screen.assertLabeled("registro de comercio", sample) { state -> Registration(state) }

    companion object {
        private val error = RaizErrorCode.NETWORK_ERROR.toUiText()

        private val consent = BecomeMerchantUiState(
            consent = ConsentState.Ready(
                MerchantConsent(version = 1, language = "es", text = "Texto de prueba", manifestSha256 = "ab".repeat(32)),
                blocks = listOf(ConsentBlock.Paragraph("Texto de prueba")),
            ),
        )

        internal val info = consent.copy(
            step = OnboardingStep.INFO,
            consentAccepted = true,
            territories = TerritoriesState.Ready(listOf(TerritoryOption("01", "Territorio uno"), TerritoryOption("02", "Territorio dos"))),
            territoryId = "01",
        )

        private val location = info.copy(step = OnboardingStep.LOCATION)
        private val placed = location.copy(cell = GeoPointE3(latE3 = 4_598, lngE3 = -74_076))

        private val STATES = listOf(
            Sample("consentimiento cargando", controls = 3, BecomeMerchantUiState()),
            Sample("consentimiento que no se pudo leer", controls = 3, BecomeMerchantUiState(consent = ConsentState.Failed(error))),
            Sample("consentimiento sin aceptar", controls = 3, consent),
            Sample("consentimiento aceptado", controls = 3, consent.copy(consentAccepted = true)),
            // Atrás, el nombre, las siete categorías y seguir; los dos territorios o, si no se leyeron, el reintento.
            Sample("datos con los territorios cargando", controls = 10, info.copy(territories = TerritoriesState.Loading)),
            Sample("datos con los territorios sin leer", controls = 11, info.copy(territories = TerritoriesState.Failed(error))),
            Sample("datos sin despliegue", controls = 10, info.copy(territories = TerritoriesState.NoDeployment)),
            Sample("datos vacíos", controls = 12, info),
            Sample("datos con el nombre escrito", controls = 12, info.copy(name = "Café de prueba")),
            Sample("ubicación vacía", controls = 4, location),
            Sample("ubicación con la dirección escrita", controls = 4, location.copy(addressQuery = "Calle 1")),
            Sample("ubicación buscando la dirección", controls = 4, location.copy(addressQuery = "Calle 1", geocodingLoading = true)),
            Sample("ubicación elegida", controls = 4, placed),
            Sample("ubicación con error", controls = 4, placed.copy(error = error)),
            Sample("enviando el registro", controls = 4, placed.copy(submitting = true)),
            Sample("registrado", controls = 2, placed.copy(success = true, txHash = "ab".repeat(32))),
            Sample(
                "ya registrado",
                controls = 1,
                placed.copy(success = true, successNote = UiText.Resource(R.string.become_merchant_success_already_registered)),
            ),
        )

        @JvmStatic
        @Parameters(name = "{0} · {1}")
        fun parameters(): List<Array<Any>> = STATES.inBothLanguages()
    }
}

/**
 * La categoría y el territorio elegidos se ven por su color. Un lector de pantalla no ve el color: tienen que
 * estar marcados como elegidos.
 */
@RunWith(RobolectricTestRunner::class)
class BecomeMerchantSelectionTest {

    @get:Rule
    val screen = ScreenRule(AppLanguage.SPANISH)

    @Test
    fun `lo elegido se anuncia como elegido, y solo eso`() {
        var category = ""
        val chosen = screen.selectedTexts {
            category = stringResource(MerchantCategory.ARTESANIA.textRes())
            Registration(BecomeMerchantA11yTest.info.copy(category = MerchantCategory.ARTESANIA))
        }
        assertEquals(listOf(category, "Territorio uno"), chosen)
    }
}

@Composable
private fun Registration(state: BecomeMerchantUiState) = BecomeMerchantContent(
    state = state,
    onBack = {},
    onDone = {},
    onAcceptConsent = {},
    onGoToInfo = {},
    onBackToConsent = {},
    onUpdateName = {},
    onSelectCategory = {},
    onSelectTerritory = {},
    onRetryTerritories = {},
    onGoToLocation = {},
    onBackToInfo = {},
    onAddressQueryChanged = {},
    onSearchAddress = {},
    onSubmit = {},
    map = {},
)
