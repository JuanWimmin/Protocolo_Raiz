package com.raiz.app.ui.become_merchant

import com.raiz.app.R
import com.raiz.app.data.chain.ChainResult
import com.raiz.app.data.chain.DeploymentsV2Loader
import com.raiz.app.data.chain.DeploymentsV2Source
import com.raiz.app.data.chain.FakeContractInvoker
import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.chain.V2Fixtures.MERCHANT
import com.raiz.app.data.chain.V2Fixtures.POOL
import com.raiz.app.data.chain.V2Fixtures.TERRITORY
import com.raiz.app.data.chain.hexToBytes
import com.raiz.app.data.consent.ConsentFiles
import com.raiz.app.data.consent.ConsentMarkdown
import com.raiz.app.data.consent.MerchantConsentSource
import com.raiz.app.data.model.MerchantCategory
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.model.v2.GeoPointE3
import com.raiz.app.ui.become_merchant.RegistrationHarness.Companion.OTHER_TERRITORY
import com.raiz.app.ui.become_merchant.RegistrationHarness.Companion.TX_HASH
import com.raiz.app.ui.become_merchant.RegistrationHarness.Companion.errorReply
import com.raiz.app.ui.i18n.UiText
import com.raiz.app.ui.i18n.toUiText
import com.soneso.stellar.sdk.scval.Scv
import io.ktor.http.HttpStatusCode
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * El registro de comercio contra v2 (plan 9.4, "Registro de comercio"), de punta a punta sobre
 * [RegistrationHarness]: el paso de consentimiento que no se salta, los territorios de v2, el nombre
 * opcional con las reglas del contrato, la celda en vez del punto, el cuerpo de R3 y los errores
 * como códigos. La frontera de privacidad tiene sus propios tests en `com.raiz.app.privacy`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BecomeMerchantViewModelTest {

    private val manifestSha256: String =
        ConsentFiles.sha256Hex(File(ConsentFiles.docs, "merchant-v${MerchantConsentSource.CURRENT_VERSION}.json").readBytes())

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    // ── Consentimiento ──────────────────────────────────────────────────────────────────────

    @Test
    fun elConsentimientoVaPrimeroEnElIdiomaDeLaApp() = runTest {
        val h = RegistrationHarness(this)
        assertEquals(OnboardingStep.CONSENT, h.state.step)
        assertFalse(h.state.consentAccepted)
        for ((language, shown) in listOf("es" to "es", "en" to "en", "fr" to MerchantConsentSource.DEFAULT_LANGUAGE)) {
            h.vm.onConsentLanguage(language)
            h.idle()
            val ready = h.state.consent as ConsentState.Ready
            assertEquals(language, shown, ready.consent.language)
            assertEquals(File(ConsentFiles.docs, "merchant-v1.$shown.md").readText(), ready.consent.text)
            assertEquals(ConsentMarkdown.parse(ready.consent.text), ready.blocks)
            assertEquals(manifestSha256, ready.consent.manifestSha256)
        }
    }

    @Test
    fun sinAceptarElConsentimientoNoSeAvanzaNiSeEnviaNada() = runTest {
        val h = RegistrationHarness(this)
        h.vm.onConsentLanguage("es")
        h.idle()
        h.vm.goToInfoStep()
        assertEquals(OnboardingStep.CONSENT, h.state.step)
        // Con todo lo demás listo, sin la aceptación no sale ninguna petición.
        h.vm.updateName("Café Luna")
        h.vm.onMapTapped(10.421537, -75.547812, atOpeningView = false)
        assertFalse(h.state.canSubmit)
        h.submit()
        assertTrue(h.requests.isEmpty())
        // Aceptar, llegar al mapa, volver al consentimiento y retirar la aceptación: se bloquea otra vez.
        h.vm.setConsentAccepted(true)
        h.vm.goToInfoStep()
        h.vm.goToLocationStep()
        assertEquals(OnboardingStep.LOCATION, h.state.step)
        h.vm.backToInfoStep()
        h.vm.backToConsentStep()
        h.vm.setConsentAccepted(false)
        assertFalse(h.state.canSubmit)
        h.submit()
        assertTrue(h.requests.isEmpty())
        assertEquals(OnboardingStep.CONSENT, h.state.step)
    }

    @Test
    fun sinTextoNoHayConsentimientoQueAceptar() = runTest {
        val empty = Files.createTempDirectory("consent").toFile()
        try {
            val h = RegistrationHarness(this, consentRoot = empty)
            h.vm.onConsentLanguage("es")
            h.idle()
            assertTrue(h.state.consent is ConsentState.Failed)
            h.vm.setConsentAccepted(true)
            h.vm.goToInfoStep()
            assertFalse(h.state.consentAccepted)
            assertEquals(OnboardingStep.CONSENT, h.state.step)
        } finally {
            empty.deleteRecursively()
        }
    }

    @Test
    fun laAceptacionViveSoloEnElRegistroEnCurso() = runTest {
        val first = RegistrationHarness(this)
        first.acceptConsent()
        assertTrue(first.state.consentAccepted)
        // Un registro nuevo empieza sin aceptar: no hay nada guardado de antes.
        val second = RegistrationHarness(this)
        second.vm.onConsentLanguage("es")
        second.idle()
        assertFalse(second.state.consentAccepted)
        assertEquals(OnboardingStep.CONSENT, second.state.step)
    }

    // ── Territorios de v2 ───────────────────────────────────────────────────────────────────

    @Test
    fun losTerritoriosSalenDelPoolDeV2() = runTest {
        val h = RegistrationHarness(this)
        h.idle()
        val ready = h.state.territories as TerritoriesState.Ready
        assertEquals(listOf(TerritoryOption(TERRITORY, "La Candelaria"), TerritoryOption(OTHER_TERRITORY, "Getsemaní")), ready.options)
        assertEquals("el último registrado queda elegido", OTHER_TERRITORY, h.state.territoryId)
        assertEquals(listOf("list_territories", "get_territory", "get_territory"), h.invoker.calls.map { it.function })
        assertTrue(h.invoker.calls.all { it.contractId == POOL })
        h.vm.selectTerritory(TERRITORY)
        assertEquals(TERRITORY, h.state.territoryId)
        h.vm.selectTerritory("ff".repeat(32))
        assertEquals("un territorio que no está en la lista no se elige", TERRITORY, h.state.territoryId)
    }

    @Test
    fun sinDespliegueDeV2LaPantallaLoDiceYNoDejaRegistrar() = runTest {
        val none = DeploymentsV2Source { RaizResult.Error(RaizErrorCode.NOT_FOUND, DeploymentsV2Loader.NO_DEPLOYMENT) }
        val h = RegistrationHarness(this, deployments = none)
        h.throughInfo(name = "Café Luna")
        assertEquals(TerritoriesState.NoDeployment, h.state.territories)
        assertEquals(OnboardingStep.INFO, h.state.step)
        assertFalse(h.state.canGoNext)
        h.vm.onMapTapped(10.421537, -75.547812, atOpeningView = false)
        assertFalse(h.state.canSubmit)
        h.submit()
        assertTrue(h.requests.isEmpty())
        assertTrue(h.invoker.calls.isEmpty())
    }

    @Test
    fun unFalloAlLeerLosTerritoriosSePuedeReintentar() = runTest {
        val h = RegistrationHarness(this)
        // Un territorio de la lista no se puede leer: no se enseña una lista a medias.
        h.invoker.onSimulate("list_territories") {
            ChainResult.Ok(Scv.toVec(listOf(Scv.toBytes(TERRITORY.hexToBytes()), Scv.toBytes("ee".repeat(32).hexToBytes()))))
        }
        h.idle()
        assertTrue(h.state.territories is TerritoriesState.Failed)
        assertNull(h.state.territoryId)
        h.invoker.onSimulate("list_territories") { ChainResult.Ok(Scv.toVec(listOf(Scv.toBytes(TERRITORY.hexToBytes())))) }
        h.vm.retryTerritories()
        h.idle()
        assertEquals(TerritoriesState.Ready(listOf(TerritoryOption(TERRITORY, "La Candelaria"))), h.state.territories)
        assertEquals(TERRITORY, h.state.territoryId)
    }

    // ── Nombre ──────────────────────────────────────────────────────────────────────────────

    @Test
    fun elNombreEsOpcionalYSigueLasReglasDelContrato() = runTest {
        val h = RegistrationHarness(this)
        h.acceptConsent()
        for ((typed, valid) in listOf("" to true, "a" to false, "😀" to false, "ab" to true, "😀😀" to true, "x".repeat(45) to true)) {
            h.vm.updateName(typed)
            assertEquals("\"$typed\"", valid, h.state.canGoNext)
        }
        assertEquals("el campo no pasa de 40 caracteres", "x".repeat(40), h.state.name)
    }

    // ── Ubicación ───────────────────────────────────────────────────────────────────────────

    @Test
    fun alTocarElMapaQuedaLaCeldaNoElPunto() = runTest {
        val h = RegistrationHarness(this)
        h.throughInfo()
        assertFalse("sin ubicación no se registra", h.state.canSubmit)
        h.vm.onMapTapped(10.421537, -75.547812, atOpeningView = false)
        assertEquals(GeoPointE3(10_422, -75_548), h.state.cell)
        assertTrue(h.state.canSubmit)
        h.vm.onMapTapped(Double.NaN, 0.0, atOpeningView = false)
        assertEquals("una posición imposible no cambia la celda", GeoPointE3(10_422, -75_548), h.state.cell)
    }

    @Test
    fun unToqueConElMapaComoAbrioNoEligeCelda() = runTest {
        val h = RegistrationHarness(this)
        h.throughInfo()
        // Sin haber movido el mapa (abre en Cartagena), el toque no elige celda y el error dice qué hacer.
        h.vm.onMapTapped(10.421537, -75.547812, atOpeningView = true)
        assertNull(h.state.cell)
        assertEquals(UiText.Resource(R.string.become_merchant_location_move_map_first), h.state.error)
        assertFalse(h.state.canSubmit)
        h.submit()
        assertTrue("no sale ninguna petición", h.registrations.isEmpty())
        // Con el mapa movido, el mismo toque vale y el error se va.
        h.vm.onMapTapped(10.421537, -75.547812, atOpeningView = false)
        assertEquals(GeoPointE3(10_422, -75_548), h.state.cell)
        assertNull(h.state.error)
        assertTrue(h.state.canSubmit)
        // Un toque así tampoco cambia una celda ya elegida.
        h.vm.onMapTapped(4.597123, -74.072456, atOpeningView = true)
        assertEquals(GeoPointE3(10_422, -75_548), h.state.cell)
    }

    @Test
    fun alBuscarUnaDireccionQuedaLaCeldaNoElPunto() = runTest {
        var answer: AddressSearchResult = AddressSearchResult.Found(4.597123, -74.072456)
        val queries = mutableListOf<String>()
        val h = RegistrationHarness(this, addressSearch = AddressSearch { query -> queries += query; answer })
        h.throughInfo()
        h.vm.onAddressQueryChanged("  Carrera 7 # 12-34  ")
        h.vm.searchAddress()
        h.idle()
        assertEquals(listOf("Carrera 7 # 12-34"), queries)
        assertEquals(GeoPointE3(4_597, -74_072), h.state.cell)
        assertNull(h.state.error)

        val errors = listOf(
            AddressSearchResult.NotFound to UiText.Resource(R.string.become_merchant_location_address_not_found),
            AddressSearchResult.HttpError(503) to UiText.Resource(R.string.become_merchant_location_geocoding_failed, listOf(503)),
            AddressSearchResult.NetworkError to UiText.Resource(R.string.become_merchant_location_geocoding_network_error),
        )
        for ((result, text) in errors) {
            answer = result
            h.vm.searchAddress()
            h.idle()
            assertEquals(text, h.state.error)
            assertEquals("un fallo no borra la celda elegida", GeoPointE3(4_597, -74_072), h.state.cell)
            assertFalse(h.state.geocodingLoading)
        }
    }

    // ── Envío ───────────────────────────────────────────────────────────────────────────────

    @Test
    fun elEnvioLlevaElCuerpoDeR3ConElHashDelManifiesto() = runTest {
        val h = RegistrationHarness(this)
        h.acceptConsent()
        h.vm.updateName("Café Luna")
        h.vm.selectCategory(MerchantCategory.ARTESANIA)
        h.vm.selectTerritory(OTHER_TERRITORY)
        h.vm.goToLocationStep()
        h.vm.onMapTapped(10.421537, -75.547812, atOpeningView = false)
        h.submit()

        val sent = h.registrations.single()
        val body = sent.json
        assertEquals(setOf("address", "territoryId", "name", "category", "latE3", "lngE3", "consent"), body.keys)
        assertEquals(MERCHANT, body.getValue("address").jsonPrimitive.content)
        assertEquals(OTHER_TERRITORY, body.getValue("territoryId").jsonPrimitive.content)
        assertEquals("Café Luna", body.getValue("name").jsonPrimitive.content)
        assertEquals("artesania", body.getValue("category").jsonPrimitive.content)
        assertFalse("latE3 es un número", body.getValue("latE3").jsonPrimitive.isString)
        assertEquals(10_422, body.getValue("latE3").jsonPrimitive.int)
        assertEquals(-75_548, body.getValue("lngE3").jsonPrimitive.int)
        assertEquals(manifestSha256, body.getValue("consent").jsonPrimitive.content)
        assertTrue(sent.headers.getValue("idempotency-key").single().isNotBlank())

        assertTrue(h.state.success)
        assertEquals(TX_HASH, h.state.txHash)
        assertNull(h.state.successNote)
        assertNull(h.state.attemptKey)
        assertEquals(1, h.registered)
        // Nada más salió: ni otra petición al relayer ni un envío a la cadena.
        assertEquals(1, h.requests.size)
        assertTrue(h.invoker.records.none { it is FakeContractInvoker.Submitted || it is FakeContractInvoker.Refused })
    }

    @Test
    fun losErroresDeR3LleganALaPantallaComoCodigos() = runTest {
        val cases = listOf(
            errorReply(HttpStatusCode.NotFound, "NOT_FOUND") to RaizErrorCode.MERCHANT_REGISTRATION_OFF,
            errorReply(HttpStatusCode.NotFound, "TERRITORY_NOT_FOUND") to RaizErrorCode.TERRITORY_NOT_FOUND,
            errorReply(HttpStatusCode.UnprocessableEntity, "CONSENT_NOT_ALLOWED") to RaizErrorCode.CONSENT_NOT_ALLOWED,
            errorReply(HttpStatusCode.BadRequest, "VALIDATION_ERROR") to RaizErrorCode.PARSE_ERROR,
            errorReply(HttpStatusCode.UnprocessableEntity, "CONTRACT_ERROR") to RaizErrorCode.SIMULATION_FAILED,
            errorReply(HttpStatusCode.TooManyRequests, "RATE_LIMITED") to RaizErrorCode.RATE_LIMITED,
            errorReply(HttpStatusCode.BadGateway, "UNAUTHORIZED_ADMIN") to RaizErrorCode.UNAUTHORIZED,
            errorReply(HttpStatusCode.BadGateway, "TX_FAILED") to RaizErrorCode.SIMULATION_FAILED,
            errorReply(HttpStatusCode.ServiceUnavailable, "TX_TIMEOUT") to RaizErrorCode.NETWORK_ERROR,
            errorReply(HttpStatusCode.ServiceUnavailable, "TX_EXPIRED") to RaizErrorCode.UNKNOWN,
            errorReply(HttpStatusCode.ServiceUnavailable, "RPC_UNREACHABLE") to RaizErrorCode.NETWORK_ERROR,
            errorReply(HttpStatusCode.ServiceUnavailable, "QUEUE_FULL") to RaizErrorCode.NETWORK_ERROR,
            errorReply(HttpStatusCode.ServiceUnavailable, "TX_OUTCOME_UNKNOWN") to RaizErrorCode.NETWORK_ERROR,
            errorReply(HttpStatusCode.UnprocessableEntity, "IDEMPOTENCY_MISMATCH") to RaizErrorCode.UNKNOWN,
            errorReply(HttpStatusCode.InternalServerError, "INTERNAL") to RaizErrorCode.UNKNOWN,
        )
        for ((reply, code) in cases) {
            val h = RegistrationHarness(this)
            h.reply = { reply }
            h.throughInfo(name = "Café Luna")
            h.vm.onMapTapped(10.421537, -75.547812, atOpeningView = false)
            h.submit()
            assertEquals(reply.second, code.toUiText(), h.state.error)
            assertFalse(h.state.success)
            assertEquals(0, h.registered)
            assertFalse("el mensaje del servidor no llega al estado", h.state.toString().contains("mensaje del servidor"))
        }
    }

    @Test
    fun merchantExistsEsUnExitoSinTransaccionNueva() = runTest {
        val h = RegistrationHarness(this)
        h.reply = { errorReply(HttpStatusCode.Conflict, "MERCHANT_EXISTS") }
        h.throughInfo()
        h.vm.onMapTapped(10.421537, -75.547812, atOpeningView = false)
        h.submit()
        assertTrue(h.state.success)
        assertNull(h.state.txHash)
        assertEquals(UiText.Resource(R.string.become_merchant_success_already_registered), h.state.successNote)
        assertEquals(1, h.registered)
    }

    @Test
    fun unReintentoConElMismoFormularioUsaLaMismaLlave() = runTest {
        val h = RegistrationHarness(this)
        h.reply = { errorReply(HttpStatusCode.ServiceUnavailable, "TX_TIMEOUT") }
        h.throughInfo(name = "Café Luna")
        h.vm.onMapTapped(10.421537, -75.547812, atOpeningView = false)
        h.submit()
        h.submit()
        // Otra celda es otro cuerpo: llave nueva (con la misma, el relayer respondería IDEMPOTENCY_MISMATCH).
        h.vm.onMapTapped(10.43, -75.54, atOpeningView = false)
        h.submit()
        h.reply = { RegistrationHarness.OK_REPLY }
        h.submit()
        val keys = h.registrations.map { it.headers.getValue("idempotency-key").single() }
        assertEquals(4, keys.size)
        assertEquals(keys[0], keys[1])
        assertNotEquals(keys[1], keys[2])
        assertEquals(keys[2], keys[3])
        assertTrue(h.state.success)
        assertNull("con el éxito, la llave no se usa más", h.state.attemptKey)
    }

    @Test
    fun sinWalletOSinRelayerNoSeEnvia() = runTest {
        val noWallet = RegistrationHarness(this, account = null)
        noWallet.throughInfo()
        noWallet.vm.onMapTapped(10.421537, -75.547812, atOpeningView = false)
        noWallet.submit()
        assertEquals(UiText.Resource(R.string.become_merchant_location_no_wallet), noWallet.state.error)
        assertTrue(noWallet.requests.isEmpty())

        val noRelayer = RegistrationHarness(this, relayerUrl = "")
        noRelayer.throughInfo()
        noRelayer.vm.onMapTapped(10.421537, -75.547812, atOpeningView = false)
        assertFalse(noRelayer.state.relayerConfigured)
        assertFalse(noRelayer.state.canSubmit)
        noRelayer.submit()
        assertTrue(noRelayer.requests.isEmpty())
    }

    // ── Registros ───────────────────────────────────────────────────────────────────────────

    @Test
    fun losRegistrosNoLlevanNombreNiCoordenadas() {
        val sources = listOf("ui/become_merchant", "data/consent")
            .map { File(ConsentFiles.repoRoot, "android/app/src/main/java/com/raiz/app/$it") }
            .flatMap { dir -> dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList() }
        assertTrue(sources.size >= 3)
        val calls = sources.flatMap { file -> LogCalls.find(file.readText()).map { "${file.name}: $it" } }
        assertTrue("hay registros que mirar", calls.isNotEmpty())
        assertEquals(emptyList<String>(), calls.filter { LogCalls.leaks(it.substringAfter(": ")) })
    }

    @Test
    fun elBarridoDeRegistrosVeUnNombreOUnaCoordenada() {
        val bad = listOf(
            """Log.i(TAG, "registerMerchant name=${'$'}{s.name}")""",
            """Log.i(TAG, "lat=${'$'}latE6 lng=${'$'}lngE6")""",
            """Log.d(TAG, "celda ${'$'}{state.cell}")""",
            """Log.e(TAG, "Error geocodificando: ${'$'}{e.message}", e)""",
        )
        for (call in bad) assertTrue(call, LogCalls.leaks(LogCalls.find(call).single()))
        val fine = """Log.w(TAG, "registerMerchant falló: ${'$'}{result.code} intento=${'$'}{attemptKey.take(8)} ${'$'}{e.javaClass.simpleName}")"""
        assertFalse(LogCalls.leaks(LogCalls.find(fine).single()))
    }

    /** Las llamadas a `Log.x(…)` de un archivo y lo que interpolan. */
    private object LogCalls {
        /** Lo que no puede ir a un registro: el nombre, la posición, la búsqueda, el mensaje de una excepción. */
        private val FORBIDDEN = setOf(
            "name", "lat", "lng", "latitude", "longitude", "late3", "lnge3", "late6", "lnge6", "cell", "point",
            "center", "query", "addressquery", "placename", "message", "localizedmessage", "body",
        )

        fun find(source: String): List<String> {
            val calls = mutableListOf<String>()
            for (match in Regex("""\bLog\.[a-z]+\(""").findAll(source)) {
                var depth = 0
                var end = match.range.last
                while (end < source.length) {
                    when (source[end]) {
                        '(' -> depth++
                        ')' -> if (--depth == 0) break
                    }
                    end++
                }
                calls += source.substring(match.range.first, minOf(end + 1, source.length))
            }
            return calls
        }

        fun leaks(call: String): Boolean {
            val interpolated = Regex("""\$\{([^}]*)}|\$([A-Za-z_][A-Za-z0-9_]*)""").findAll(call)
                .flatMap { m -> Regex("""[A-Za-z_][A-Za-z0-9_]*""").findAll(m.groupValues[1] + m.groupValues[2]).map { it.value.lowercase() } }
            val throwable = Regex(""",\s*(e|t|ex|error|throwable|cause)\s*\)$""").containsMatchIn(call)
            return throwable || interpolated.any { it in FORBIDDEN }
        }
    }
}
