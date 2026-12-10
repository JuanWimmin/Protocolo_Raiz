package com.raiz.app.ui.invite

import androidx.lifecycle.SavedStateHandle
import com.raiz.app.R
import com.raiz.app.data.chain.DeploymentsV2Loader
import com.raiz.app.data.chain.DeploymentsV2Source
import com.raiz.app.data.chain.FakeContractInvoker
import com.raiz.app.data.chain.GovernanceClient
import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.invite.ResidencyStore
import com.raiz.app.data.log.AppLog
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.relayer.RelayerClient
import com.raiz.app.data.relayer.RelayerJson
import com.raiz.app.ui.i18n.UiText
import com.soneso.stellar.sdk.Address
import com.soneso.stellar.sdk.scval.Scv
import com.soneso.stellar.sdk.xdr.SCValXdr
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * El canje del código de invitación ([RedeemInviteViewModel]) con el relayer de mentira (Ktor
 * `MockEngine`) detrás del [RelayerClient] de verdad, y Governance v2 con la puerta falsa.
 *
 * Lo que vigila: el camino feliz con el territorio guardado y la credencial releída (con despliegue
 * v2 y sin él); que un código mal escrito no llegue al relayer; el texto de cada código de error y
 * si se puede reintentar; que reintentar (tras `INVITE_IN_USE`, `RATE_LIMITED` o una respuesta
 * perdida) mande el mismo código; y que el código, que es un secreto al portador, no llegue al
 * registro, al estado guardado ni al texto del estado.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RedeemInviteViewModelTest {

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    // ── Los dobles ────────────────────────────────────────────────────────────────────────────

    /** El registro, para leerlo: en los tests JVM `android.util.Log` no escribe nada. */
    private class RecordingLog : AppLog {
        val lines = mutableListOf<String>()
        override fun i(message: String) { lines += message }
        override fun w(message: String) { lines += message }
        override fun e(message: String) { lines += message }
    }

    private class FakeResidency(var address: String? = ADDRESS) : ResidencyStore {
        val saved = mutableListOf<Pair<String, String>>()
        override fun activeAddress(): String? = address
        override fun saveResidentTerritory(address: String, territoryId: String) {
            saved += address to territoryId
        }
    }

    /** Lo que responde el relayer de mentira, una respuesta por petición y en orden. */
    private sealed interface Answer {
        data class Body(val status: HttpStatusCode, val json: String) : Answer
        data class Fails(val error: Throwable) : Answer
    }

    private val answers = ArrayDeque<Answer>()

    /** El cuerpo de cada petición que llegó al relayer, tal como salió. */
    private val bodies = mutableListOf<String>()

    private val engine = MockEngine { request ->
        bodies += (request.body as TextContent).text
        when (val answer = answers.removeFirstOrNull() ?: throw AssertionError("el relayer falso no esperaba la petición ${bodies.size}")) {
            is Answer.Body -> respond(answer.json, answer.status, headersOf(HttpHeaders.ContentType, "application/json"))
            is Answer.Fails -> throw answer.error
        }
    }

    private val log = RecordingLog()
    private val residency = FakeResidency()
    private val invoker = FakeContractInvoker()
    private val noDeployment = DeploymentsV2Source { RaizResult.Error(RaizErrorCode.NOT_FOUND, DeploymentsV2Loader.NO_DEPLOYMENT) }

    private fun viewModel(
        saved: SavedStateHandle = SavedStateHandle(),
        relayerUrl: String = BASE_URL,
        v2: Boolean = true,
    ): RedeemInviteViewModel {
        val http = HttpClient(engine) { install(ContentNegotiation) { json(RelayerJson) } }
        val deployments = if (v2) V2Fixtures.source else noDeployment
        return RedeemInviteViewModel(
            savedStateHandle = saved,
            relayer = RelayerClient(http, baseUrl = relayerUrl, log = log),
            residency = residency,
            governance = GovernanceClient(invoker, deployments),
            deployments = deployments,
            log = log,
        )
    }

    private fun ok(territory: String = TERRITORY, txHash: String? = TX_HASH) =
        Answer.Body(HttpStatusCode.OK, """{"ok":true,"txHash":${txHash?.let { "\"$it\"" } ?: "null"},"ledger":42,"territoryId":"$territory"}""")

    private fun error(status: HttpStatusCode, code: String, details: String? = null) = Answer.Body(
        status,
        """{"ok":false,"error":{"code":"$code","message":"mensaje del relayer","retryable":false${details?.let { ""","details":$it""" } ?: ""}}}""",
    )

    private fun credential(territory: String) = V2Fixtures.structValue(
        mapOf<String, SCValXdr>(
            "issued_at" to Scv.toUint64(1_765_000_000uL),
            "resident" to Address(ADDRESS).toSCVal(),
            "territory_id" to Scv.toBytes(territory.chunked(2).map { it.toInt(16).toByte() }.toByteArray()),
        ),
    )

    private fun sentCode(body: String): String = Json.parseToJsonElement(body).jsonObject.getValue("code").jsonPrimitive.content

    // ── El camino feliz ───────────────────────────────────────────────────────────────────────

    @Test
    fun `canjea el codigo tecleado, guarda el territorio y relee la credencial en la cadena`() = runTest {
        invoker.simulateReturns("get_credential", credential(TERRITORY))
        answers += ok()
        val vm = viewModel()

        vm.onTyped(TYPED)
        assertEquals("04HMA-SW9NF-6YY09-38NKM", vm.state.value.grouped)
        vm.redeem().join()

        // Al relayer va el código normalizado y la dirección de la wallet activa, nada más.
        assertEquals(1, bodies.size)
        val body = Json.parseToJsonElement(bodies.single()).jsonObject
        assertEquals(setOf("code", "address"), body.keys)
        assertEquals(CODE, body.getValue("code").jsonPrimitive.content)
        assertEquals(ADDRESS, body.getValue("address").jsonPrimitive.content)
        // El territorio de la respuesta es el de la credencial, guardado para la dirección.
        assertEquals(listOf(ADDRESS to TERRITORY), residency.saved)
        // Y la credencial se relee en Governance v2, de esa dirección.
        assertEquals(listOf("get_credential"), invoker.calls.map { it.function })
        assertTrue(V2Fixtures.same(Address(ADDRESS).toSCVal(), invoker.calls.single().args.single().value))
        val state = vm.state.value
        assertEquals(RedeemPhase.Redeemed(TERRITORY, CredentialOnChain.CONFIRMED), state.phase)
        assertNull(state.error)
        // El código ya no hace falta: no se queda en la memoria del estado.
        assertEquals("", state.typed)
    }

    @Test
    fun `sin despliegue v2 el canje funciona igual y no se lee la cadena`() = runTest {
        answers += ok()
        val vm = viewModel(v2 = false)

        vm.onTyped(TYPED)
        vm.redeem().join()

        assertEquals(listOf(ADDRESS to TERRITORY), residency.saved)
        assertTrue(invoker.records.toString(), invoker.records.isEmpty())
        assertEquals(RedeemPhase.Redeemed(TERRITORY, CredentialOnChain.NOT_CHECKED), vm.state.value.phase)
    }

    @Test
    fun `si la cadena todavia no muestra la credencial el canje vale y queda pendiente de verse`() = runTest {
        invoker.simulateFails("get_credential", 203L, V2Fixtures.GOVERNANCE)
        answers += ok()
        val vm = viewModel()

        vm.onTyped(TYPED)
        vm.redeem().join()

        assertEquals(listOf(ADDRESS to TERRITORY), residency.saved)
        assertEquals(RedeemPhase.Redeemed(TERRITORY, CredentialOnChain.PENDING), vm.state.value.phase)
    }

    @Test
    fun `si la cadena dice otro territorio vale el de la cadena`() = runTest {
        val other = "ab".repeat(32)
        invoker.simulateReturns("get_credential", credential(other))
        answers += ok()
        val vm = viewModel()

        vm.onTyped(TYPED)
        vm.redeem().join()

        // Primero lo que confirmó el relayer; después, lo que dice la cadena.
        assertEquals(listOf(ADDRESS to TERRITORY, ADDRESS to other), residency.saved)
        assertEquals(RedeemPhase.Redeemed(other, CredentialOnChain.CONFIRMED), vm.state.value.phase)
    }

    @Test
    fun `un canje repetido que el relayer responde sin txHash tambien termina bien`() = runTest {
        invoker.simulateReturns("get_credential", credential(TERRITORY))
        answers += ok(txHash = null)
        val vm = viewModel()

        vm.onTyped(CODE)
        vm.redeem().join()

        assertEquals(RedeemPhase.Redeemed(TERRITORY, CredentialOnChain.CONFIRMED), vm.state.value.phase)
    }

    @Test
    fun `el canje hecho vuelve del estado guardado`() {
        val saved = SavedStateHandle(
            mapOf(RedeemInviteViewModel.KEY_TERRITORY to TERRITORY, RedeemInviteViewModel.KEY_ON_CHAIN to CredentialOnChain.CONFIRMED.name),
        )

        val vm = viewModel(saved = saved)

        assertEquals(RedeemPhase.Redeemed(TERRITORY, CredentialOnChain.CONFIRMED), vm.state.value.phase)
        assertTrue(bodies.isEmpty())
    }

    // ── Antes de llamar al relayer ────────────────────────────────────────────────────────────

    @Test
    fun `un codigo mal escrito se dice en la pantalla sin llamar al relayer`() = runTest {
        val cases = listOf(
            "" to UiText.Resource(R.string.invite_redeem_check_empty),
            " - " to UiText.Resource(R.string.invite_redeem_check_empty),
            "04HMA-SW9NF-6YY09-38NK" to UiText.Plural(R.plurals.invite_redeem_check_length, 19),
            "04HMA-SW9NF-6YY09-38NKM0" to UiText.Plural(R.plurals.invite_redeem_check_length, 21),
            "04HMA" to UiText.Plural(R.plurals.invite_redeem_check_length, 5),
            "04HMA-SW9NF-6YY09-38NKN" to UiText.Resource(R.string.invite_redeem_check_symbol),
            "U4HMA-SW9NF-6YY09-38NKM" to UiText.Resource(R.string.invite_redeem_check_characters),
            "04HMA-SW9NF-6YY09-38NK!" to UiText.Resource(R.string.invite_redeem_check_characters),
            "04HMA SW9NF-6YY09-38NKM" to UiText.Resource(R.string.invite_redeem_check_characters),
            "04HMA-SW9NF-6YY09-38NKM".padEnd(65, ' ') to UiText.Resource(R.string.invite_redeem_check_too_long),
        )
        val vm = viewModel()
        for ((typed, text) in cases) {
            vm.onTyped(typed)
            vm.redeem().join()

            val state = vm.state.value
            assertEquals("\"$typed\"", text, state.error)
            assertFalse("\"$typed\"", state.retryable)
            assertEquals("\"$typed\"", RedeemPhase.Editing, state.phase)
        }
        assertTrue("el relayer recibió ${bodies.size} peticiones", bodies.isEmpty())
        assertTrue(residency.saved.isEmpty())
    }

    @Test
    fun `sin wallet activa no se llama al relayer`() = runTest {
        residency.address = null
        val vm = viewModel()

        vm.onTyped(TYPED)
        vm.redeem().join()

        assertEquals(UiText.Resource(R.string.invite_redeem_error_no_wallet), vm.state.value.error)
        assertTrue(bodies.isEmpty())
    }

    @Test
    fun `sin relayer configurado no se llama al relayer`() = runTest {
        val vm = viewModel(relayerUrl = "")

        assertFalse(vm.state.value.relayerConfigured)
        vm.onTyped(TYPED)
        vm.redeem().join()

        assertEquals(UiText.Resource(R.string.common_relayer_missing), vm.state.value.error)
        assertTrue(bodies.isEmpty())
    }

    @Test
    fun `escribir quita el error y agrupa lo que se lleva escrito`() = runTest {
        val vm = viewModel()
        vm.onTyped("04HMA")
        vm.redeem().join()
        assertTrue(vm.state.value.error != null)

        vm.onTyped("04hma sw9")

        assertNull(vm.state.value.error)
        assertEquals("04HMA-SW9", vm.state.value.grouped)
    }

    // ── Los errores del relayer ───────────────────────────────────────────────────────────────

    private class Case(val answer: Answer, val text: UiText, val retryable: Boolean)

    @Test
    fun `cada codigo de error del relayer tiene su texto y dice si se puede reintentar`() = runTest {
        fun res(id: Int) = UiText.Resource(id)
        val cases = mapOf(
            "INVITE_MALFORMED" to Case(error(HttpStatusCode.BadRequest, "INVITE_MALFORMED"), res(R.string.error_invite_malformed), false),
            "INVITE_NOT_FOUND" to Case(error(HttpStatusCode.NotFound, "INVITE_NOT_FOUND"), res(R.string.error_invite_not_found), false),
            "INVITE_REVOKED" to Case(error(HttpStatusCode.Gone, "INVITE_REVOKED"), res(R.string.error_invite_revoked), false),
            "INVITE_EXPIRED" to Case(error(HttpStatusCode.Gone, "INVITE_EXPIRED"), res(R.string.error_invite_expired), false),
            "INVITE_ISSUER_RETIRED" to Case(error(HttpStatusCode.Gone, "INVITE_ISSUER_RETIRED"), res(R.string.error_invite_issuer_retired), false),
            "INVITE_ALREADY_REDEEMED" to
                Case(error(HttpStatusCode.Conflict, "INVITE_ALREADY_REDEEMED"), res(R.string.error_invite_already_redeemed), false),
            "INVITE_IN_USE" to Case(error(HttpStatusCode.Conflict, "INVITE_IN_USE"), res(R.string.error_invite_in_use), true),
            "ALREADY_RESIDENT" to Case(error(HttpStatusCode.Conflict, "ALREADY_RESIDENT"), res(R.string.error_already_resident), false),
            "TERRITORY_NOT_FOUND" to
                Case(error(HttpStatusCode.NotFound, "TERRITORY_NOT_FOUND"), res(R.string.invite_redeem_error_territory_not_found), false),
            "NOT_ISSUING_AUTHORITY territory_admin" to Case(
                error(HttpStatusCode.Forbidden, "NOT_ISSUING_AUTHORITY", """{"reason":"territory_admin"}"""),
                res(R.string.invite_redeem_error_territory_admin),
                false,
            ),
            "NOT_ISSUING_AUTHORITY operator_changed" to Case(
                error(HttpStatusCode.Forbidden, "NOT_ISSUING_AUTHORITY", """{"reason":"operator_changed"}"""),
                res(R.string.invite_redeem_error_operator_changed),
                false,
            ),
            "NOT_ISSUING_AUTHORITY sin motivo" to
                Case(error(HttpStatusCode.Forbidden, "NOT_ISSUING_AUTHORITY"), res(R.string.error_not_issuing_authority), false),
            "BARRIO_ADMIN_NOT_SET" to
                Case(error(HttpStatusCode.NotFound, "BARRIO_ADMIN_NOT_SET"), res(R.string.error_not_issuing_authority), false),
            "RATE_LIMITED 45 s" to Case(
                error(HttpStatusCode.TooManyRequests, "RATE_LIMITED", """{"retryAfterSeconds":45}"""),
                UiText.Plural(R.plurals.invite_redeem_error_wait_seconds, 45, listOf(45L)),
                true,
            ),
            "RATE_LIMITED 1 s" to Case(
                error(HttpStatusCode.TooManyRequests, "RATE_LIMITED", """{"retryAfterSeconds":1}"""),
                UiText.Plural(R.plurals.invite_redeem_error_wait_seconds, 1, listOf(1L)),
                true,
            ),
            "RATE_LIMITED 1800 s" to Case(
                error(HttpStatusCode.TooManyRequests, "RATE_LIMITED", """{"retryAfterSeconds":1800}"""),
                UiText.Plural(R.plurals.invite_redeem_error_wait_minutes, 30, listOf(30L)),
                true,
            ),
            "RATE_LIMITED 61 s" to Case(
                error(HttpStatusCode.TooManyRequests, "RATE_LIMITED", """{"retryAfterSeconds":61}"""),
                UiText.Plural(R.plurals.invite_redeem_error_wait_minutes, 2, listOf(2L)),
                true,
            ),
            "RATE_LIMITED sin segundos" to Case(error(HttpStatusCode.TooManyRequests, "RATE_LIMITED"), res(R.string.error_rate_limited), true),
            "NOT_FOUND (relayer sin invitaciones)" to
                Case(error(HttpStatusCode.NotFound, "NOT_FOUND"), res(R.string.invite_redeem_error_unavailable), false),
            "RPC_UNREACHABLE" to Case(error(HttpStatusCode.ServiceUnavailable, "RPC_UNREACHABLE"), res(R.string.invite_redeem_error_network), true),
            "QUEUE_FULL" to Case(error(HttpStatusCode.ServiceUnavailable, "QUEUE_FULL"), res(R.string.invite_redeem_error_network), true),
            "TX_TIMEOUT" to Case(error(HttpStatusCode.ServiceUnavailable, "TX_TIMEOUT"), res(R.string.invite_redeem_error_network), true),
            "TX_OUTCOME_UNKNOWN" to Case(error(HttpStatusCode.ServiceUnavailable, "TX_OUTCOME_UNKNOWN"), res(R.string.error_network_error), false),
            "VALIDATION_ERROR" to Case(error(HttpStatusCode.BadRequest, "VALIDATION_ERROR"), res(R.string.error_parse_error), false),
            "TX_FAILED" to Case(error(HttpStatusCode.BadGateway, "TX_FAILED"), res(R.string.error_simulation_failed), false),
            "INTERNAL" to Case(error(HttpStatusCode.InternalServerError, "INTERNAL"), res(R.string.error_unknown), false),
            "401" to Case(error(HttpStatusCode.Unauthorized, "UNAUTHORIZED_APP"), res(R.string.error_unauthorized), false),
            "200 sin territorio" to Case(
                Answer.Body(HttpStatusCode.OK, """{"ok":true,"txHash":"$TX_HASH","ledger":42}"""),
                res(R.string.error_parse_error),
                false,
            ),
            "respuesta perdida" to Case(
                Answer.Fails(HttpRequestTimeoutException("$BASE_URL/v1/invites/redeem", 95_000L)),
                res(R.string.invite_redeem_error_network),
                true,
            ),
            "sin red" to Case(Answer.Fails(IOException("no hay red")), res(R.string.invite_redeem_error_network), true),
        )
        for ((name, case) in cases) {
            answers += case.answer
            val vm = viewModel()
            vm.onTyped(TYPED)

            vm.redeem().join()

            val state = vm.state.value
            assertEquals(name, case.text, state.error)
            assertEquals(name, case.retryable, state.retryable)
            assertEquals(name, RedeemPhase.Editing, state.phase)
            // El código sigue escrito: reintentar es pulsar otra vez.
            assertEquals(name, TYPED, state.typed)
        }
        assertEquals(cases.size, bodies.size)
        assertTrue(residency.saved.isEmpty())
        // Ningún texto sale del mensaje del servidor: todos son recursos de la app.
        assertFalse(log.lines.any { it.contains("mensaje del relayer") })
    }

    // ── Reintentar con el mismo código ────────────────────────────────────────────────────────

    @Test
    fun `INVITE_IN_USE se reintenta con el mismo codigo`() = runTest {
        invoker.simulateReturns("get_credential", credential(TERRITORY))
        answers += error(HttpStatusCode.Conflict, "INVITE_IN_USE")
        answers += ok()
        val vm = viewModel()
        vm.onTyped(TYPED)

        vm.redeem().join()
        assertTrue(vm.state.value.retryable)
        vm.redeem().join()

        assertEquals(2, bodies.size)
        assertEquals(bodies[0], bodies[1])
        assertEquals(CODE, sentCode(bodies[1]))
        assertEquals(RedeemPhase.Redeemed(TERRITORY, CredentialOnChain.CONFIRMED), vm.state.value.phase)
    }

    @Test
    fun `RATE_LIMITED se reintenta con el mismo codigo`() = runTest {
        invoker.simulateReturns("get_credential", credential(TERRITORY))
        answers += error(HttpStatusCode.TooManyRequests, "RATE_LIMITED", """{"limit":"redeem_failures_por_ip","retryAfterSeconds":30}""")
        answers += ok()
        val vm = viewModel()
        vm.onTyped(TYPED)

        vm.redeem().join()
        assertTrue(vm.state.value.retryable)
        assertEquals(UiText.Plural(R.plurals.invite_redeem_error_wait_seconds, 30, listOf(30L)), vm.state.value.error)
        vm.redeem().join()

        assertEquals(2, bodies.size)
        assertEquals(bodies[0], bodies[1])
        assertEquals(RedeemPhase.Redeemed(TERRITORY, CredentialOnChain.CONFIRMED), vm.state.value.phase)
    }

    @Test
    fun `si la respuesta se pierde se reintenta con el mismo codigo y el relayer responde por el canje`() = runTest {
        invoker.simulateReturns("get_credential", credential(TERRITORY))
        // El canje se hizo, pero la respuesta no llegó; el reintento recibe el resultado de ese canje.
        answers += Answer.Fails(HttpRequestTimeoutException("$BASE_URL/v1/invites/redeem", 95_000L))
        answers += ok(txHash = null)
        val vm = viewModel()
        vm.onTyped(TYPED)

        vm.redeem().join()
        val lost = vm.state.value
        assertEquals(UiText.Resource(R.string.invite_redeem_error_network), lost.error)
        assertTrue(lost.retryable)
        assertEquals(RedeemPhase.Editing, lost.phase)
        assertTrue(residency.saved.isEmpty())
        vm.redeem().join()

        assertEquals(2, bodies.size)
        assertEquals(bodies[0], bodies[1])
        assertEquals(listOf(ADDRESS to TERRITORY), residency.saved)
        assertEquals(RedeemPhase.Redeemed(TERRITORY, CredentialOnChain.CONFIRMED), vm.state.value.phase)
    }

    @Test
    fun `despues de un canje hecho no se vuelve a canjear`() = runTest {
        invoker.simulateReturns("get_credential", credential(TERRITORY))
        answers += ok()
        val vm = viewModel()
        vm.onTyped(TYPED)
        vm.redeem().join()

        vm.onTyped(TYPED)
        vm.redeem().join()

        assertEquals(1, bodies.size)
        assertEquals("", vm.state.value.typed)
    }

    // ── El código es un secreto al portador ───────────────────────────────────────────────────

    /** Las formas en que el código podría aparecer: tal como se tecleó, normalizado y en grupos. */
    private val codeForms = listOf(TYPED, CODE, "04HMA-SW9NF-6YY09-38NKM", "38NKM", "SW9NF6YY09")

    private fun assertNoCode(where: String, text: String) {
        for (form in codeForms) assertFalse("$where contiene \"$form\": $text", text.contains(form, ignoreCase = true))
    }

    private fun savedText(saved: SavedStateHandle): String = saved.keys().joinToString { "$it=${saved.get<Any?>(it)}" }

    @Test
    fun `el codigo no llega al registro, ni al estado guardado, ni al texto del estado`() = runTest {
        invoker.simulateReturns("get_credential", credential(TERRITORY))
        answers += error(HttpStatusCode.Conflict, "INVITE_IN_USE")
        answers += Answer.Fails(IOException("no hay red"))
        answers += ok()
        val saved = SavedStateHandle()
        val vm = viewModel(saved = saved)

        vm.onTyped(TYPED)
        // Control: el código está en la memoria del estado mientras se edita (la búsqueda no es ciega).
        assertEquals(TYPED, vm.state.value.typed)
        assertNoCode("el estado", vm.state.value.toString())
        assertNoCode("el estado guardado", savedText(saved))
        vm.redeem().join()
        assertNoCode("el estado", vm.state.value.toString())
        vm.redeem().join()
        assertNoCode("el estado", vm.state.value.toString())
        vm.redeem().join()

        assertEquals(RedeemPhase.Redeemed(TERRITORY, CredentialOnChain.CONFIRMED), vm.state.value.phase)
        assertNoCode("el estado", vm.state.value.toString())
        // Control: hubo registro y hay estado guardado (el canje hecho), y en ninguno está el código.
        assertTrue(log.lines.size >= 3)
        for (line in log.lines) assertNoCode("el registro", line)
        assertEquals(TERRITORY, saved.get<String>(RedeemInviteViewModel.KEY_TERRITORY))
        assertNoCode("el estado guardado", savedText(saved))
    }

    private companion object {
        const val BASE_URL = "https://relayer.test"

        /** Un vector del Anexo A, como lo teclea una persona, y normalizado. */
        const val TYPED = "o4hma sw9nf-6yyo9 38nkm"
        const val CODE = "04HMASW9NF6YY0938NKM"

        val ADDRESS: String = V2Fixtures.SIGNER
        val TERRITORY = "c0ffee".repeat(10) + "0042"
        val TX_HASH = "ab".repeat(32)
    }
}
