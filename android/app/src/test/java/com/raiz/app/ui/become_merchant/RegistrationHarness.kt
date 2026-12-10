package com.raiz.app.ui.become_merchant

import com.ionspin.kotlin.bignum.integer.BigInteger
import com.raiz.app.data.chain.ChainResult
import com.raiz.app.data.chain.DeploymentsV2Source
import com.raiz.app.data.chain.FakeContractInvoker
import com.raiz.app.data.chain.PoolClient
import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.chain.hexToBytes
import com.raiz.app.data.chain.toHex
import com.raiz.app.data.consent.ConsentFiles
import com.raiz.app.data.consent.MerchantConsentSource
import com.raiz.app.data.relayer.RelayerClient
import com.raiz.app.data.relayer.relayerHttpConfig
import com.soneso.stellar.sdk.scval.Scv
import com.soneso.stellar.sdk.xdr.SCValXdr
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.io.File
import java.io.FileNotFoundException
import java.util.Collections
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * El registro de comercio entero sobre puertas de mentira, para `BecomeMerchantViewModelTest` y los
 * tests de `com.raiz.app.privacy`:
 *  - el invocador falso contesta `list_territories` y `get_territory` con [territories];
 *  - el relayer es Ktor `MockEngine` con la configuración HTTP de producción ([relayerHttpConfig]) y
 *    apunta cada petición en [requests], con sus cabeceras y su cuerpo tal como salen;
 *  - el consentimiento sale de los assets de la app (o de [consentRoot]).
 *
 * Quien lo usa pone `Dispatchers.setMain(StandardTestDispatcher())` antes y `resetMain()` después:
 * el ViewModel corre en el planificador de `runTest`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RegistrationHarness(
    private val test: TestScope,
    territories: List<Pair<String, String>> = listOf(V2Fixtures.TERRITORY to "La Candelaria", OTHER_TERRITORY to "Getsemaní"),
    var account: String? = V2Fixtures.MERCHANT,
    relayerUrl: String = RELAYER_URL,
    deployments: DeploymentsV2Source = V2Fixtures.source,
    addressSearch: AddressSearch = AddressSearch { AddressSearchResult.NetworkError },
    consentRoot: File = ConsentFiles.assetsRoot,
) {
    /** Una petición al relayer: ruta, cabeceras en minúsculas (también las del contenido) y cuerpo. */
    data class SentRequest(val path: String, val headers: Map<String, List<String>>, val body: String) {
        val json: JsonObject get() = Json.parseToJsonElement(body).jsonObject
    }

    val invoker = FakeContractInvoker()
    val requests: MutableList<SentRequest> = Collections.synchronizedList(mutableListOf())

    /** Las veces que el ViewModel avisó de un registro hecho (`RoleResolver.invalidate` en la app). */
    var registered = 0
        private set

    /** La respuesta del relayer a cada petición: por defecto, el 200 de R3. */
    var reply: (SentRequest) -> Pair<HttpStatusCode, String> = { OK_REPLY }

    private val names = territories.toMap()

    init {
        invoker.onSimulate("list_territories") {
            ChainResult.Ok(Scv.toVec(territories.map { (id, _) -> Scv.toBytes(id.hexToBytes()) }))
        }
        invoker.onSimulate("get_territory") { call ->
            val id = (call.args.single().value as SCValXdr.Bytes).value.value.toHex()
            val name = names[id] ?: return@onSimulate ChainResult.Failed(FakeContractInvoker.contractError(102, V2Fixtures.POOL))
            ChainResult.Ok(territoryData(id, name))
        }
    }

    private val engine = MockEngine { request ->
        val headers = linkedMapOf<String, List<String>>()
        request.headers.entries().forEach { (name, values) -> headers[name.lowercase()] = values }
        request.body.headers.entries().forEach { (name, values) -> headers[name.lowercase()] = values }
        request.body.contentType?.let { headers[HttpHeaders.ContentType.lowercase()] = listOf(it.toString()) }
        request.body.contentLength?.let { headers[HttpHeaders.ContentLength.lowercase()] = listOf(it.toString()) }
        val sent = SentRequest(request.url.encodedPath, headers, request.body.toByteArray().decodeToString())
        requests += sent
        val (status, body) = reply(sent)
        respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
    }

    val vm = BecomeMerchantViewModel(
        accountId = { account },
        onRegistered = { registered++ },
        relayerClient = RelayerClient(HttpClient(engine) { relayerHttpConfig() }, relayerUrl),
        poolClient = PoolClient(invoker, deployments),
        deployments = deployments,
        consentSource = MerchantConsentSource { path ->
            val file = File(consentRoot, path)
            if (!file.isFile) throw FileNotFoundException(path)
            file.inputStream()
        },
        addressSearch = addressSearch,
        ioDispatcher = StandardTestDispatcher(test.testScheduler),
    )

    val state get() = vm.state.value

    /** Las peticiones a `POST /v1/register-merchant`. */
    val registrations: List<SentRequest> get() = requests.filter { it.path == "/v1/register-merchant" }

    fun idle() = test.advanceUntilIdle()

    /** Muestra el consentimiento en [language], lo acepta y pasa a los datos del negocio. */
    fun acceptConsent(language: String = "es") {
        vm.onConsentLanguage(language)
        idle()
        vm.setConsentAccepted(true)
        vm.goToInfoStep()
        idle()
    }

    /** Del consentimiento al paso de ubicación, con [name] escrito en el campo del nombre. */
    fun throughInfo(name: String = "", territoryId: String? = null) {
        acceptConsent()
        vm.updateName(name)
        territoryId?.let(vm::selectTerritory)
        vm.goToLocationStep()
        idle()
    }

    /** Pulsa "Registrarme" y espera a que el envío termine (si es que empezó). */
    suspend fun submit() {
        vm.submit()
        vm.state.first { !it.submitting }
        idle()
    }

    companion object {
        const val RELAYER_URL = "https://relayer.test"
        val OTHER_TERRITORY = "a1".repeat(32)
        val TX_HASH = "cd".repeat(32)
        val OK_REPLY = HttpStatusCode.OK to
            """{"ok":true,"txHash":"$TX_HASH","ledger":77,"merchant":{"address":"${V2Fixtures.MERCHANT}","territoryId":"${V2Fixtures.TERRITORY}"}}"""

        /** El cuerpo de error del relayer: `{ ok: false, error: { code, message, retryable } }`. */
        fun errorReply(status: HttpStatusCode, code: String, message: String = "mensaje del servidor para $code") =
            status to """{"ok":false,"error":{"code":"$code","message":"$message","retryable":false}}"""

        fun territoryData(id: String, name: String): SCValXdr = V2Fixtures.structValue(
            mapOf(
                "id" to Scv.toBytes(id.hexToBytes()),
                "name" to Scv.toString(name),
                "payment_count" to Scv.toUint64(0uL),
                "pool_balance" to Scv.toInt128(BigInteger.ZERO),
                "total_collected" to Scv.toInt128(BigInteger.ZERO),
            ),
        )
    }
}
