package com.raiz.app.data.relayer

import com.raiz.app.data.log.AppLog
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.model.v2.GeoPointE3
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.HttpRequestData
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import java.io.IOException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests JVM puros de [RelayerClient] con Ktor MockEngine (sin red real).
 * Cubre el mapeo HTTP → [RaizResult] descrito en
 * `raiz-relayer/docs/SESION_B_APP.md` § 2, la forma exacta de los bodies
 * (tipos string/numérico que espera el zod del relayer), la semántica de
 * `idempotency-key` por intento (H1) y que ninguna petición lleva credenciales
 * (el relayer es público: la app no envía cabeceras de autenticación).
 */
class RelayerClientTest {

    private val barrioId = "a".repeat(64)
    private val txHash64 = "abcdef0123456789".repeat(4)
    private val cell = GeoPointE3(10_422, -75_548)
    private val consent = "c0".repeat(32)

    private fun jsonHeaders() = headersOf(HttpHeaders.ContentType, listOf("application/json"))

    private fun buildClient(engine: MockEngine, baseUrl: String = BASE_URL, log: AppLog = AppLog.Logcat): RelayerClient {
        val http = HttpClient(engine) {
            // Mismo Json que el HttpClient de producción (DataModule) — una sola definición.
            install(ContentNegotiation) { json(RelayerJson) }
        }
        return RelayerClient(http, baseUrl = baseUrl, log = log)
    }

    /** El registro, para leerlo: en los tests JVM `android.util.Log` no escribe nada. */
    private class RecordingLog : AppLog {
        val lines = mutableListOf<String>()
        override fun i(message: String) { lines += message }
        override fun w(message: String) { lines += message }
        override fun e(message: String) { lines += message }
    }

    /** Body JSON tal como sale por el cable (lo que verá el zod del relayer). */
    private fun bodyOf(request: HttpRequestData): JsonObject =
        Json.parseToJsonElement((request.body as TextContent).text).jsonObject

    private fun okEngine(content: String = """{"ok":true,"txHash":"abc123","ledger":42}""") = MockEngine {
        respond(content = content, status = HttpStatusCode.OK, headers = jsonHeaders())
    }

    private fun errorEngine(status: HttpStatusCode, code: String, message: String, details: String? = null) =
        MockEngine {
            val detailsJson = details?.let { ""","details":$it""" } ?: ""
            respond(
                content = """{"ok":false,"error":{"code":"$code","message":"$message","retryable":false$detailsJson}}""",
                status = status,
                headers = jsonHeaders(),
            )
        }

    // ── Éxitos ──────────────────────────────────────────────────────────

    @Test
    fun registerMerchant200DevuelveSuccessConTxHash() = runTest {
        val client = buildClient(okEngine())

        val result = client.registerMerchant(
            address = "GABCDEF",
            territoryId = barrioId,
            name = "Cafe Don Aurelio",
            category = "cafe",
            location = cell,
            consent = consent,
        )

        assertTrue(result is RaizResult.Success)
        assertEquals("abc123", (result as RaizResult.Success).data)
    }

    @Test
    fun registerMerchantEnviaElCuerpoDeR3ConClavesExactasYTiposCorrectos() = runTest {
        val bodies = mutableListOf<JsonObject>()
        val engine = MockEngine { request ->
            bodies += bodyOf(request)
            respond(content = """{"ok":true,"txHash":"abc123","ledger":1}""", status = HttpStatusCode.OK, headers = jsonHeaders())
        }
        val client = buildClient(engine)

        client.registerMerchant("GABCDEF", barrioId, "Cafe Don Aurelio", "cafe", cell, consent)
        client.registerMerchant("GABCDEF", barrioId, null, "cafe", cell, consent)

        val json = bodies[0]
        // Claves EXACTAS del cuerpo estricto de R3 (registerMerchantV2Body): ni una más, ni una menos.
        assertEquals(setOf("address", "territoryId", "name", "category", "latE3", "lngE3", "consent"), json.keys)
        assertEquals("GABCDEF", json.getValue("address").jsonPrimitive.content)
        assertEquals(barrioId, json.getValue("territoryId").jsonPrimitive.content)
        assertEquals("Cafe Don Aurelio", json.getValue("name").jsonPrimitive.content)
        assertEquals("cafe", json.getValue("category").jsonPrimitive.content)
        // latE3/lngE3 numéricos y enteros (no strings): el relayer los valida como int, y un decimal es 400.
        assertFalse("latE3 debe ser numérico", json.getValue("latE3").jsonPrimitive.isString)
        assertFalse("lngE3 debe ser numérico", json.getValue("lngE3").jsonPrimitive.isString)
        assertEquals("10422", json.getValue("latE3").jsonPrimitive.content)
        assertEquals("-75548", json.getValue("lngE3").jsonPrimitive.content)
        assertEquals(consent, json.getValue("consent").jsonPrimitive.content)
        // Sin nombre, el cuerpo no lleva la clave (R3 manda al contrato la cadena vacía).
        assertEquals(setOf("address", "territoryId", "category", "latE3", "lngE3", "consent"), bodies[1].keys)
    }

    @Test
    fun registerMerchantTraduceLosErroresDeSuRutaACodigosPropios() = runTest {
        val casos = listOf(
            Triple(HttpStatusCode.NotFound, "NOT_FOUND", RaizErrorCode.MERCHANT_REGISTRATION_OFF),
            Triple(HttpStatusCode.NotFound, "TERRITORY_NOT_FOUND", RaizErrorCode.TERRITORY_NOT_FOUND),
            Triple(HttpStatusCode.UnprocessableEntity, "CONSENT_NOT_ALLOWED", RaizErrorCode.CONSENT_NOT_ALLOWED),
            // El resultado del sobre no se sabe: puede haber entrado, como un TX_TIMEOUT.
            Triple(HttpStatusCode.ServiceUnavailable, "TX_OUTCOME_UNKNOWN", RaizErrorCode.NETWORK_ERROR),
            // Los demás, como en cualquier ruta.
            Triple(HttpStatusCode.UnprocessableEntity, "CONTRACT_ERROR", RaizErrorCode.SIMULATION_FAILED),
            Triple(HttpStatusCode.BadRequest, "VALIDATION_ERROR", RaizErrorCode.PARSE_ERROR),
            Triple(HttpStatusCode.Unauthorized, "CONSENT_NOT_ALLOWED", RaizErrorCode.UNAUTHORIZED),
        )
        for ((status, code, esperado) in casos) {
            val client = buildClient(errorEngine(status, code, "mensaje de $code"))

            val error = client.registerMerchant("GABCDEF", barrioId, null, "cafe", cell, consent) as RaizResult.Error

            assertEquals("$status $code", esperado, error.code)
        }
        // El NOT_FOUND de otra ruta sigue siendo NOT_FOUND: el registro apagado es solo de esta.
        val faucet = buildClient(errorEngine(HttpStatusCode.NotFound, "NOT_FOUND", "ruta inexistente")).faucet("GABCDEF") as RaizResult.Error
        assertEquals(RaizErrorCode.NOT_FOUND, faucet.code)
    }

    @Test
    fun vaultDepositEnviaAmountStroopsComoStringDecimal() = runTest {
        var body: JsonObject? = null
        val engine = MockEngine { request ->
            body = bodyOf(request)
            respond(content = """{"ok":true,"txHash":"abc123","ledger":1}""", status = HttpStatusCode.OK, headers = jsonHeaders())
        }
        val client = buildClient(engine)

        val result = client.vaultDeposit(barrioId, 20_000_000L)

        assertTrue(result is RaizResult.Success)
        val json = requireNotNull(body)
        assertEquals(setOf("barrioId", "amountStroops"), json.keys)
        val amount = json.getValue("amountStroops")
        // i128 como string decimal (README del relayer § vault): nunca un número JSON.
        assertTrue(amount is JsonPrimitive)
        assertTrue("amountStroops debe viajar como string", (amount as JsonPrimitive).isString)
        assertEquals("20000000", amount.content)
        assertEquals(barrioId, json.getValue("barrioId").jsonPrimitive.content)
    }

    @Test
    fun vaultRedeemEnviaSharesComoStringDecimal() = runTest {
        var body: JsonObject? = null
        val engine = MockEngine { request ->
            body = bodyOf(request)
            respond(content = """{"ok":true,"txHash":"abc123","ledger":1}""", status = HttpStatusCode.OK, headers = jsonHeaders())
        }
        val client = buildClient(engine)

        client.vaultRedeem(barrioId, 1_234_567L)

        val json = requireNotNull(body)
        assertEquals(setOf("barrioId", "shares"), json.keys)
        val shares = json.getValue("shares").jsonPrimitive
        assertTrue("shares debe viajar como string", shares.isString)
        assertEquals("1234567", shares.content)
    }

    // ── Éxitos idempotentes (409) ────────────────────────────────────────

    @Test
    fun registerMerchant409MerchantExistsEsSuccessNull() = runTest {
        val client = buildClient(
            errorEngine(HttpStatusCode.Conflict, "MERCHANT_EXISTS", "El comercio ya está registrado"),
        )

        val result = client.registerMerchant("GABCDEF", barrioId, "Cafe Don Aurelio", "cafe", cell, consent)

        // H3: el estado final deseado ya se cumple → éxito sin txHash, no un error.
        assertTrue("MERCHANT_EXISTS debe ser Success(null), fue $result", result is RaizResult.Success)
        assertNull((result as RaizResult.Success).data)
    }

    // ── Mapeo de errores (SESION_B_APP.md § 2) ───────────────────────────

    @Test
    fun faucet429RateLimitedIncluyeRetryAfterSeconds() = runTest {
        val client = buildClient(
            errorEngine(HttpStatusCode.TooManyRequests, "RATE_LIMITED", "Cupo agotado", details = """{"retryAfterSeconds":120}"""),
        )

        val result = client.faucet("GABCDEF")

        assertTrue(result is RaizResult.Error)
        val error = result as RaizResult.Error
        assertEquals(RaizErrorCode.RATE_LIMITED, error.code)
        assertTrue("mensaje debería incluir el retryAfterSeconds: ${error.message}", error.message.contains("120"))
    }

    @Test
    fun rateLimitedNoDuplicaElSufijoSiElRelayerYaDiceReintentaEn() = runTest {
        // Mensaje real del relayer (src/app.ts): ya trae la instrucción.
        val relayerMessage = "Cupo agotado (faucet_por_address). Reintenta en 120 s."
        val client = buildClient(
            errorEngine(HttpStatusCode.TooManyRequests, "RATE_LIMITED", relayerMessage, details = """{"retryAfterSeconds":120}"""),
        )

        val error = client.faucet("GABCDEF") as RaizResult.Error

        assertEquals(RaizErrorCode.RATE_LIMITED, error.code)
        assertEquals(relayerMessage, error.message)
        assertEquals(1, Regex("eintenta en").findAll(error.message).count())
    }

    @Test
    fun faucet422NoTrustlineMapeaANotFoundConMensaje() = runTest {
        val client = buildClient(
            errorEngine(HttpStatusCode.UnprocessableEntity, "NO_TRUSTLINE", "Falta la trustline USDC"),
        )

        val error = client.faucet("GABCDEF") as RaizResult.Error

        assertEquals(RaizErrorCode.NOT_FOUND, error.code)
        assertEquals("Falta la trustline USDC", error.message)
    }

    @Test
    fun faucet503FaucetEmptyMapeaAInsufficientBalance() = runTest {
        val client = buildClient(
            errorEngine(HttpStatusCode.ServiceUnavailable, "FAUCET_EMPTY", "Sin USDC en el admin"),
        )

        val error = client.faucet("GABCDEF") as RaizResult.Error

        // H4: sin USDC en el faucet es saldo insuficiente, no fallo de red.
        assertEquals(RaizErrorCode.INSUFFICIENT_BALANCE, error.code)
        assertEquals("Sin USDC en el admin", error.message)
    }

    @Test
    fun trustlineDeauthorizedYUnauthorizedAdminMapeanAUnauthorizedConMensaje() = runTest {
        val casos = listOf(
            HttpStatusCode.UnprocessableEntity to "TRUSTLINE_DEAUTHORIZED",
            HttpStatusCode.BadGateway to "UNAUTHORIZED_ADMIN",
        )
        for ((status, code) in casos) {
            val client = buildClient(errorEngine(status, code, "mensaje de $code"))

            val error = client.faucet("GABCDEF") as RaizResult.Error

            assertEquals(code, RaizErrorCode.UNAUTHORIZED, error.code)
            assertEquals("mensaje de $code", error.message)
        }
    }

    @Test
    fun cualquier401MapeaAUnauthorizedConTextoPropio() = runTest {
        // Mapeo defensivo: el relayer es público y hoy no emite 401, pero si volviera a exigir
        // sesión la app debe verlo como UNAUTHORIZED sea cual sea el `error.code` — uno que aún
        // no conoce, o el `UNAUTHORIZED_APP` de un relayer desplegado sin actualizar.
        for (code in listOf("CODIGO_NUEVO_QUE_LA_APP_NO_CONOCE", "UNAUTHORIZED_APP")) {
            val relayerMessage = "mensaje técnico del relayer para $code"
            val client = buildClient(errorEngine(HttpStatusCode.Unauthorized, code, relayerMessage))

            val error = client.faucet("GABCDEF") as RaizResult.Error

            assertEquals(code, RaizErrorCode.UNAUTHORIZED, error.code)
            // Texto propio de la app, nunca el mensaje técnico del servidor.
            assertEquals(code, RelayerClient.MSG_RELAYER_UNAUTHORIZED, error.message)
            // No es "transacción en vuelo": reintentar con la misma key no lo arregla.
            assertFalse(code, RelayerClient.isPendingTransactionError(error))
        }
    }

    @Test
    fun codigoDesconocidoQueNoEs401SigueSiendoUnknownConElMensajeDelRelayer() = runTest {
        // El mapeo por status es SOLO para 401: el resto de códigos que la app no conoce
        // conservan el tratamiento genérico (UNKNOWN + mensaje del relayer).
        val client = buildClient(
            errorEngine(HttpStatusCode.Forbidden, "CODIGO_NUEVO_QUE_LA_APP_NO_CONOCE", "mensaje del relayer"),
        )

        val error = client.faucet("GABCDEF") as RaizResult.Error

        assertEquals(RaizErrorCode.UNKNOWN, error.code)
        assertEquals("mensaje del relayer", error.message)
    }

    @Test
    fun rpcUnreachableQueueFullYRestoreRequiredMapeanANetworkError() = runTest {
        for (code in listOf("RPC_UNREACHABLE", "QUEUE_FULL", "RESTORE_REQUIRED")) {
            val client = buildClient(errorEngine(HttpStatusCode.ServiceUnavailable, code, "mensaje de $code"))

            val error = client.vaultDeposit(barrioId, 1L) as RaizResult.Error

            assertEquals(code, RaizErrorCode.NETWORK_ERROR, error.code)
            assertEquals("mensaje de $code", error.message)
            // Estos NO son "transacción en vuelo": el cooldown de Yield no aplica.
            assertFalse(code, RelayerClient.isPendingTransactionError(error))
        }
    }

    @Test
    fun txTimeoutConTxHashEnDetailsIncluyeElHashAbreviado() = runTest {
        val client = buildClient(
            errorEngine(
                HttpStatusCode.ServiceUnavailable,
                "TX_TIMEOUT",
                "La operación superó el tiempo máximo del relayer.",
                details = """{"txHash":"$txHash64"}""",
            ),
        )

        val error = client.vaultDeposit(barrioId, 20_000_000L) as RaizResult.Error

        assertEquals(RaizErrorCode.NETWORK_ERROR, error.code)
        // Hash abreviado (8 primeros … 4 últimos), nunca el hash entero ni el mensaje genérico.
        assertTrue(error.message, error.message.contains("abcdef01…6789"))
        assertFalse(error.message, error.message.contains(txHash64))
        assertTrue(error.message, error.message.startsWith(RelayerClient.MSG_TX_PENDING_PREFIX))
        assertTrue(error.message, error.message.contains("mismo resultado"))
        assertTrue(RelayerClient.isPendingTransactionError(error))
    }

    @Test
    fun txTimeoutSinTxHashConservaElMensajeDelRelayer() = runTest {
        val relayerMessage = "La operación superó el tiempo máximo del relayer."
        val client = buildClient(
            errorEngine(HttpStatusCode.ServiceUnavailable, "TX_TIMEOUT", relayerMessage, details = """{"txHash":null}"""),
        )

        val error = client.vaultDeposit(barrioId, 20_000_000L) as RaizResult.Error

        assertEquals(RaizErrorCode.NETWORK_ERROR, error.code)
        assertEquals(relayerMessage, error.message)
    }

    // ── Transporte: red, timeouts y bodies no JSON ───────────────────────

    @Test
    fun excepcionDeRedMapeaANetworkErrorNoContactado() = runTest {
        val client = buildClient(MockEngine { throw IOException("no hay red") })

        val error = client.faucet("GABCDEF") as RaizResult.Error

        assertEquals(RaizErrorCode.NETWORK_ERROR, error.code)
        assertEquals(RelayerClient.MSG_RELAYER_UNREACHABLE, error.message)
        assertFalse(RelayerClient.isPendingTransactionError(error))
    }

    @Test
    fun timeoutDeKtorMapeaANetworkErrorSigueProcesando() = runTest {
        val client = buildClient(
            MockEngine { throw HttpRequestTimeoutException("$BASE_URL/v1/faucet", 95_000L) },
        )

        val error = client.faucet("GABCDEF") as RaizResult.Error

        assertEquals(RaizErrorCode.NETWORK_ERROR, error.code)
        // No "no se pudo contactar": la tx puede estar firmándose; se reintenta con la MISMA key.
        assertTrue(error.message, error.message.contains("sigue procesando"))
        assertTrue(error.message, error.message.contains("mismo intento"))
        assertTrue(RelayerClient.isPendingTransactionError(error))
    }

    @Test
    fun respuesta502HtmlDelProxyMapeaANetworkError() = runTest {
        val engine = MockEngine {
            respond(
                content = "<html><body><h1>502 Bad Gateway</h1></body></html>",
                status = HttpStatusCode.BadGateway,
                headers = headersOf(HttpHeaders.ContentType, listOf("text/html")),
            )
        }
        val client = buildClient(engine)

        val result = client.faucet("GABCDEF")

        assertTrue("debe ser Error, fue $result", result is RaizResult.Error)
        assertEquals(RaizErrorCode.NETWORK_ERROR, (result as RaizResult.Error).code)
    }

    @Test
    fun respuesta200ConBodyVacioMapeaANetworkError() = runTest {
        val client = buildClient(okEngine(content = ""))

        val result = client.vaultDeposit(barrioId, 1L)

        assertTrue("debe ser Error, fue $result", result is RaizResult.Error)
        assertEquals(RaizErrorCode.NETWORK_ERROR, (result as RaizResult.Error).code)
    }

    // ── Headers e idempotencia ───────────────────────────────────────────

    @Test
    fun enviaIdempotencyKeyDeMaximo64Chars() = runTest {
        var capturedIdempotencyKey: String? = null
        val engine = MockEngine { request ->
            capturedIdempotencyKey = request.headers[IDEMPOTENCY_HEADER]
            respond(content = """{"ok":true,"txHash":"abc123","ledger":1}""", status = HttpStatusCode.OK, headers = jsonHeaders())
        }
        val client = buildClient(engine)

        client.registerMerchant("GABCDEF", barrioId, "Cafe Don Aurelio", "cafe", cell, consent)

        val key = requireNotNull(capturedIdempotencyKey)
        assertTrue("idempotency-key vacía", key.isNotBlank())
        assertTrue("idempotency-key de ${key.length} chars supera el límite de 64", key.length <= 64)
    }

    @Test
    fun mismaIdempotencyKeyLlegaIgualEnDosRequestsYPorDefectoCambia() = runTest {
        val captured = mutableListOf<String?>()
        val engine = MockEngine { request ->
            captured += request.headers[IDEMPOTENCY_HEADER]
            respond(content = """{"ok":true,"txHash":"abc123","ledger":1}""", status = HttpStatusCode.OK, headers = jsonHeaders())
        }
        val client = buildClient(engine)
        val attemptKey = RelayerClient.newIdempotencyKey()

        // Mismo intento de usuario (reintento): la key viaja tal cual las dos veces.
        client.faucet("GABCDEF", idempotencyKey = attemptKey)
        client.faucet("GABCDEF", idempotencyKey = attemptKey)
        // Intentos distintos (sin key explícita): keys distintas.
        client.faucet("GABCDEF")
        client.faucet("GABCDEF")

        assertEquals(4, captured.size)
        assertEquals(attemptKey, captured[0])
        assertEquals(attemptKey, captured[1])
        assertNotNull(captured[2])
        assertNotNull(captured[3])
        assertNotEquals(captured[2], captured[3])
        assertNotEquals(attemptKey, captured[2])
    }

    @Test
    fun idempotencyKeyDeMasDe64CharsNoSeEnviaYDevuelveError() = runTest {
        var requests = 0
        val engine = MockEngine {
            requests++
            respond(content = """{"ok":true,"txHash":"abc123","ledger":1}""", status = HttpStatusCode.OK, headers = jsonHeaders())
        }
        val client = buildClient(engine)

        val result = client.faucet("GABCDEF", idempotencyKey = "x".repeat(65))

        assertTrue(result is RaizResult.Error)
        assertEquals(RaizErrorCode.PARSE_ERROR, (result as RaizResult.Error).code)
        assertEquals("no debe salir ninguna request con key inválida", 0, requests)
    }

    // ── Sin credenciales (relayer público) ───────────────────────────────

    @Test
    fun ningunaPeticionLlevaCabecerasDeCredenciales() = runTest {
        // El relayer es público (cupos del lado del servidor): la app no manda ninguna credencial
        // propia en ningún endpoint. Vigila que no reaparezca la cabecera de clave de aplicación
        // retirada (vivía bajo el prefijo propio `x-raiz-`) ni ninguna otra.
        val headersPorRuta = linkedMapOf<String, Set<String>>()
        // El tipo del cuerpo no va en `request.headers`: Ktor lo lleva en el contenido (`body.contentType`).
        val tipoDelCuerpoPorRuta = linkedMapOf<String, ContentType?>()
        val engine = MockEngine { request ->
            headersPorRuta[request.url.encodedPath] = request.headers.names().map { it.lowercase() }.toSet()
            tipoDelCuerpoPorRuta[request.url.encodedPath] = request.body.contentType?.withoutParameters()
            // La respuesta da igual: aquí solo se mira lo que SALE hacia el relayer.
            respond(content = """{"ok":true,"txHash":"abc123","ledger":1}""", status = HttpStatusCode.OK, headers = jsonHeaders())
        }
        val client = buildClient(engine)

        client.registerMerchant("GABCDEF", barrioId, "Cafe Don Aurelio", "cafe", cell, consent)
        client.redeemInvite(INVITE_CODE, ADDRESS)
        client.faucet("GABCDEF")
        client.vaultDeposit(barrioId, 1L)
        client.vaultRedeem(barrioId, 1L)
        client.health()

        // El canje no manda idempotency-key: el relayer no la lee (la llave es el par código, dirección).
        val rutasConLlave = setOf(
            "/v1/register-merchant",
            "/v1/faucet",
            "/v1/vault/deposit",
            "/v1/vault/redeem",
        )
        assertEquals(rutasConLlave + REDEEM_PATH + "/v1/health", headersPorRuta.keys)
        for ((ruta, nombres) in headersPorRuta) {
            assertTrue("$ruta lleva cabeceras propias x-raiz-*: $nombres", nombres.none { it.startsWith("x-raiz-") })
            // Nada fuera de negociación de contenido e idempotencia: ni Authorization, ni cookies, ni claves.
            assertEquals("$ruta lleva cabeceras inesperadas", emptySet<String>(), nombres - CABECERAS_PERMITIDAS)
            // Control: las cabeceras que el cliente sí añade llegan al engine (la captura no es ciega).
            if (ruta in rutasConLlave) {
                assertTrue("$ruta debería llevar $IDEMPOTENCY_HEADER: $nombres", IDEMPOTENCY_HEADER in nombres)
            }
        }
        assertFalse("$REDEEM_PATH lleva $IDEMPOTENCY_HEADER", IDEMPOTENCY_HEADER in headersPorRuta.getValue(REDEEM_PATH))
        // El canje sí manda su cuerpo como JSON.
        assertEquals("$REDEEM_PATH: tipo del cuerpo", ContentType.Application.Json, tipoDelCuerpoPorRuta[REDEEM_PATH])
    }

    // ── POST /v1/invites/redeem ──────────────────────────────────────────

    private val territoryId = "c0ffee".repeat(10) + "0042"

    private fun redeemOk(txHash: String? = txHash64, ledger: Long? = 42L, territory: String? = territoryId): String {
        val fields = buildList {
            add(""""ok":true""")
            add(""""txHash":${txHash?.let { "\"$it\"" } ?: "null"}""")
            add(""""ledger":${ledger ?: "null"}""")
            if (territory != null) add(""""territoryId":"$territory"""")
        }
        return fields.joinToString(",", "{", "}")
    }

    @Test
    fun redeemInviteEnviaSoloCodeYAddressALaRutaDelCanje() = runTest {
        var body: JsonObject? = null
        var path: String? = null
        val engine = MockEngine { request ->
            body = bodyOf(request)
            path = request.url.encodedPath
            respond(content = redeemOk(), status = HttpStatusCode.OK, headers = jsonHeaders())
        }
        val client = buildClient(engine)

        client.redeemInvite(INVITE_CODE, ADDRESS)

        assertEquals(REDEEM_PATH, path)
        val json = requireNotNull(body)
        // Claves EXACTAS del schema de /v1/invites/redeem: el territorio no va, sale de la invitación.
        assertEquals(setOf("code", "address"), json.keys)
        assertEquals(INVITE_CODE, json.getValue("code").jsonPrimitive.content)
        assertEquals(ADDRESS, json.getValue("address").jsonPrimitive.content)
    }

    @Test
    fun redeemInvite200DevuelveElTerritorioDeLaInvitacion() = runTest {
        val client = buildClient(okEngine(redeemOk()))

        val result = client.redeemInvite(INVITE_CODE, ADDRESS)

        assertEquals(InviteRedemption.Redeemed(territoryId, txHash64, 42L), result)
    }

    @Test
    fun redeemInviteRepetidoResponde200SinTxHashYTambienEsElCanje() = runTest {
        // El mismo código con la misma dirección responde por el canje que ya se hizo.
        val client = buildClient(okEngine(redeemOk(txHash = null, ledger = null)))

        val result = client.redeemInvite(INVITE_CODE, ADDRESS)

        assertEquals(InviteRedemption.Redeemed(territoryId, null, null), result)
    }

    @Test
    fun redeemInviteTerritorioEnMayusculasLlegaEnMinusculas() = runTest {
        val client = buildClient(okEngine(redeemOk(territory = territoryId.uppercase())))

        val result = client.redeemInvite(INVITE_CODE, ADDRESS)

        assertEquals(InviteRedemption.Redeemed(territoryId, txHash64, 42L), result)
    }

    @Test
    fun redeemInvite200SinUnTerritorioValidoEsParseErrorNoReintentable() = runTest {
        // La credencial está emitida pero la app no sabe de qué territorio: repetir devolvería lo mismo.
        for (territory in listOf(null, "", "xyz", "a".repeat(63), "a".repeat(65), "g".repeat(64))) {
            val client = buildClient(okEngine(redeemOk(territory = territory)))

            val result = client.redeemInvite(INVITE_CODE, ADDRESS)

            assertEquals("territoryId=$territory", InviteRedemption.Failed(RaizErrorCode.PARSE_ERROR, retryable = false), result)
        }
    }

    @Test
    fun redeemInviteMapeaCadaCodigoDelRelayerSinSuMensaje() = runTest {
        val casos = listOf(
            Triple(HttpStatusCode.BadRequest, "INVITE_MALFORMED", RaizErrorCode.INVITE_MALFORMED),
            Triple(HttpStatusCode.NotFound, "INVITE_NOT_FOUND", RaizErrorCode.INVITE_NOT_FOUND),
            Triple(HttpStatusCode.Gone, "INVITE_REVOKED", RaizErrorCode.INVITE_REVOKED),
            Triple(HttpStatusCode.Gone, "INVITE_EXPIRED", RaizErrorCode.INVITE_EXPIRED),
            Triple(HttpStatusCode.Gone, "INVITE_ISSUER_RETIRED", RaizErrorCode.INVITE_ISSUER_RETIRED),
            Triple(HttpStatusCode.Conflict, "INVITE_ALREADY_REDEEMED", RaizErrorCode.INVITE_ALREADY_REDEEMED),
            Triple(HttpStatusCode.Conflict, "INVITE_IN_USE", RaizErrorCode.INVITE_IN_USE),
            Triple(HttpStatusCode.Conflict, "ALREADY_RESIDENT", RaizErrorCode.ALREADY_RESIDENT),
            Triple(HttpStatusCode.NotFound, "TERRITORY_NOT_FOUND", RaizErrorCode.TERRITORY_NOT_FOUND),
            Triple(HttpStatusCode.Forbidden, "NOT_ISSUING_AUTHORITY", RaizErrorCode.NOT_ISSUING_AUTHORITY),
            // Esquema 1: el barrio no tiene admin, o el relayer no es su admin. Como el 403 del esquema 2.
            Triple(HttpStatusCode.NotFound, "BARRIO_ADMIN_NOT_SET", RaizErrorCode.NOT_ISSUING_AUTHORITY),
            Triple(HttpStatusCode.BadGateway, "UNAUTHORIZED_ADMIN", RaizErrorCode.NOT_ISSUING_AUTHORITY),
            Triple(HttpStatusCode.TooManyRequests, "RATE_LIMITED", RaizErrorCode.RATE_LIMITED),
            // Un relayer sin llaves de operador para invitaciones: la ruta "no existe".
            Triple(HttpStatusCode.NotFound, "NOT_FOUND", RaizErrorCode.NOT_FOUND),
            Triple(HttpStatusCode.BadRequest, "VALIDATION_ERROR", RaizErrorCode.PARSE_ERROR),
            Triple(HttpStatusCode.PayloadTooLarge, "PAYLOAD_TOO_LARGE", RaizErrorCode.PARSE_ERROR),
            Triple(HttpStatusCode.ServiceUnavailable, "RPC_UNREACHABLE", RaizErrorCode.NETWORK_ERROR),
            Triple(HttpStatusCode.ServiceUnavailable, "QUEUE_FULL", RaizErrorCode.NETWORK_ERROR),
            Triple(HttpStatusCode.ServiceUnavailable, "RESTORE_REQUIRED", RaizErrorCode.NETWORK_ERROR),
            Triple(HttpStatusCode.ServiceUnavailable, "TX_TIMEOUT", RaizErrorCode.NETWORK_ERROR),
            Triple(HttpStatusCode.ServiceUnavailable, "TX_EXPIRED", RaizErrorCode.NETWORK_ERROR),
            Triple(HttpStatusCode.ServiceUnavailable, "RELAYER_RESTARTED", RaizErrorCode.NETWORK_ERROR),
            Triple(HttpStatusCode.ServiceUnavailable, "TX_OUTCOME_UNKNOWN", RaizErrorCode.NETWORK_ERROR),
            Triple(HttpStatusCode.UnprocessableEntity, "CONTRACT_ERROR", RaizErrorCode.SIMULATION_FAILED),
            Triple(HttpStatusCode.BadGateway, "TX_FAILED", RaizErrorCode.SIMULATION_FAILED),
            Triple(HttpStatusCode.InternalServerError, "INTERNAL", RaizErrorCode.UNKNOWN),
            Triple(HttpStatusCode.Forbidden, "CODIGO_NUEVO_QUE_LA_APP_NO_CONOCE", RaizErrorCode.UNKNOWN),
            // Cualquier 401, sea cual sea su código.
            Triple(HttpStatusCode.Unauthorized, "INVITE_IN_USE", RaizErrorCode.UNAUTHORIZED),
        )
        // Los que el relayer marca reintentables (src/errors.ts, RETRYABLE), más ninguno.
        val reintentables = setOf(
            "INVITE_IN_USE", "RATE_LIMITED", "RPC_UNREACHABLE", "QUEUE_FULL", "RESTORE_REQUIRED", "TX_TIMEOUT",
            "TX_EXPIRED", "RELAYER_RESTARTED",
        )
        for ((status, code, esperado) in casos) {
            val client = buildClient(errorEngine(status, code, "mensaje del relayer para $code"))

            val result = client.redeemInvite(INVITE_CODE, ADDRESS)

            val failed = result as? InviteRedemption.Failed ?: throw AssertionError("$code: $result")
            assertEquals(code, esperado, failed.code)
            assertEquals(code, status != HttpStatusCode.Unauthorized && code in reintentables, failed.retryable)
            assertNull(code, failed.retryAfterSeconds)
            assertNull(code, failed.reason)
            // Ningún mensaje del servidor llega a la app: el resultado ni lo lleva.
            assertFalse(code, result.toString().contains("mensaje del relayer"))
        }
    }

    @Test
    fun redeemInviteRateLimitedTraeLosSegundosDeEspera() = runTest {
        val client = buildClient(
            errorEngine(
                HttpStatusCode.TooManyRequests,
                "RATE_LIMITED",
                "Cupo agotado (redeem_failures_por_ip). Reintenta en 1800 s.",
                details = """{"limit":"redeem_failures_por_ip","retryAfterSeconds":1800}""",
            ),
        )

        val result = client.redeemInvite(INVITE_CODE, ADDRESS)

        assertEquals(InviteRedemption.Failed(RaizErrorCode.RATE_LIMITED, retryable = true, retryAfterSeconds = 1800L), result)
    }

    @Test
    fun redeemInviteNotIssuingAuthorityTraeElMotivo() = runTest {
        val casos = mapOf(
            "territory_admin" to NotIssuingReason.TERRITORY_ADMIN,
            "operator_changed" to NotIssuingReason.OPERATOR_CHANGED,
            "un_motivo_nuevo" to null,
        )
        for ((reason, esperado) in casos) {
            val client = buildClient(
                errorEngine(HttpStatusCode.Forbidden, "NOT_ISSUING_AUTHORITY", "mensaje", details = """{"reason":"$reason"}"""),
            )

            val result = client.redeemInvite(INVITE_CODE, ADDRESS)

            assertEquals(
                reason,
                InviteRedemption.Failed(RaizErrorCode.NOT_ISSUING_AUTHORITY, retryable = false, reason = esperado),
                result,
            )
        }
    }

    @Test
    fun redeemInviteSinRespuestaEsReintentable() = runTest {
        // La respuesta no llegó, o no se pudo leer: puede que el canje se haya hecho. Repetirlo con el
        // mismo código y la misma dirección devuelve lo que pasó, así que se ofrece reintentar.
        val engines = mapOf(
            "timeout" to MockEngine { throw HttpRequestTimeoutException("$BASE_URL$REDEEM_PATH", 95_000L) },
            "sin red" to MockEngine { throw IOException("no hay red") },
            "502 del proxy" to MockEngine {
                respond(
                    content = "<html><body><h1>502 Bad Gateway</h1></body></html>",
                    status = HttpStatusCode.BadGateway,
                    headers = headersOf(HttpHeaders.ContentType, listOf("text/html")),
                )
            },
            "200 vacío" to okEngine(content = ""),
        )
        for ((name, engine) in engines) {
            val result = buildClient(engine).redeemInvite(INVITE_CODE, ADDRESS)

            assertEquals(name, InviteRedemption.Failed(RaizErrorCode.NETWORK_ERROR, retryable = true), result)
        }
    }

    @Test
    fun redeemInviteNoEscribeElCodigoEnElRegistro() = runTest {
        val log = RecordingLog()
        val respuestas = listOf(
            HttpStatusCode.OK to redeemOk(),
            HttpStatusCode.OK to redeemOk(territory = null),
            HttpStatusCode.Gone to """{"ok":false,"error":{"code":"INVITE_REVOKED","message":"x","retryable":false}}""",
            HttpStatusCode.BadGateway to "<html>502</html>",
        )
        for ((status, content) in respuestas) {
            val engine = MockEngine { respond(content = content, status = status, headers = jsonHeaders()) }
            buildClient(engine, log = log).redeemInvite(INVITE_CODE, ADDRESS)
        }
        buildClient(MockEngine { throw IOException("no hay red") }, log = log).redeemInvite(INVITE_CODE, ADDRESS)

        // Control: el cliente sí escribe en el registro (la captura no es ciega).
        assertTrue(log.lines.toString(), log.lines.size >= respuestas.size + 1)
        for (line in log.lines) {
            assertFalse(line, line.contains(INVITE_CODE))
            assertFalse(line, line.contains(INVITE_CODE.chunked(5).joinToString("-")))
        }
    }

    @Test
    fun laPeticionDelCanjeNoMuestraElCodigoEnSuTexto() {
        val request = RedeemInviteRequest(INVITE_CODE, ADDRESS)

        assertFalse(request.toString(), request.toString().contains(INVITE_CODE))
        assertTrue(request.toString(), request.toString().contains(ADDRESS))
    }

    @Test
    fun isConfiguredDependeSoloDeLaUrl() {
        // Sin credenciales que configurar: basta con que haya URL del relayer.
        assertTrue(buildClient(okEngine()).isConfigured())
        assertFalse(buildClient(okEngine(), baseUrl = "").isConfigured())
        assertFalse(buildClient(okEngine(), baseUrl = "   ").isConfigured())
    }

    // ── GET /v1/health ───────────────────────────────────────────────────

    /**
     * El cuerpo es el que devolvió el relayer 0.5.0 de testnet el 17-dic-2026. El ejemplo que había aquí
     * era inventado, y por eso nadie vio que la app exigía un campo que el relayer ya no manda.
     */
    @Test
    fun health200ParseaLaRespuestaRealDelRelayer050() = runTest {
        val engine = MockEngine {
            respond(
                content = """
                    {"ok":true,"network":"testnet","deploymentsSchema":2,"release":"v0.5.0-alpha.1",
                     "protocolVersion":30,"protocolVerified":true,
                     "admin":"GA7MJL66BUIV7YFCAFHCIXMZXCTMITH4DBZXOOOOJRMKSDEHEKHX73IC",
                     "signerAccount":"GAQRE4SSI23EZZ7VXRNCSYOXAHPKFJWZIYUG775HSGIELBGU7C3TMSEX",
                     "signer":"GAQRE4SSI23EZZ7VXRNCSYOXAHPKFJWZIYUG775HSGIELBGU7C3TMSEX","signerAuthorized":true,
                     "contracts":{"pool":"CB5V3WABQNWMG7B4344HNUFHH3ORCQYZLX2AK4NQSVOE2XB2MFEX6C2N",
                     "governance":"CAH4G6PX3GIKUJ5XQ3XOCQ5SV4VL4VFFUQXPDESCDIU5MQDWSAESFYVS",
                     "treasury":"CC5KGCOMIRC4CM5V4BBOAEJ2D2W4A3WQNI7KUZPMTTYKC436XJZVRAUA",
                     "rewards":"CAVS33D7LB56FXQBHMVLNKSOKMZBOTHNFC2QXGXWNJXPE2OSKJXHULWQ",
                     "yield_adapter":"CACGUKZJXGLKJGUHAIVIP24MCK3AH56G5RRXXNHP6WKUQNV4454G5QRX"},"asset":{
                     "contract":"CAQCFVLOBK5GIULPNZRGATJJMIZL5BSP7X5YJVMGCPTUEPFM4AVSRCJU","code":"USDC",
                     "issuer":"GATALTGTWIOT6BUDBCZM3Q4OQ4BO2COLOAZ7IYSKPLC2PMSOPPGF5V56"},
                     "blendPool":"CCEBVDYM32YNYCVNRXQKDFFPISJJCV557CDZEIRBEE4NCV4KHPQ44HGF","faucet":{"enabled":true,
                     "amountStroops":"200000000","signerAssetStroops":"10000000000","remainingToday":50},"limits":{
                     "faucetPerAddressMinutes":10,"faucetDaily":50,"registerDaily":20,"mintDaily":20,"vaultDaily":20,
                     "faucetPerIpDaily":10,"registerPerIpDaily":10,"vaultPerIpDaily":20,
                     "redeemFailuresPerIpPerHour":10},"vaultEndpoints":false,"queue":{"pending":0},
                     "jobs":{"inFlight":0,"needsReview":0},"invites":{"enabled":true,
                     "audience":"testnet:GAQRE4SSI23EZZ7VXRNCSYOXAHPKFJWZIYUG775HSGIELBGU7C3TMSEX",
                     "rejected":{"malformed":0,"unknown":0}},"audit":{"count":3,
                     "head":"41e77bba8072a1bfc75174456d27a49a5b283f8f07b6f97a25deb6aa200a12fb"},
                     "events":{"enabled":true,"throughLedger":6292588,"gaps":0},"version":"0.5.0","uptimeSeconds":1121}
                """.trimIndent(),
                status = HttpStatusCode.OK,
                headers = jsonHeaders(),
            )
        }
        val client = buildClient(engine)

        val result = client.health()

        assertTrue("debe ser Success, fue $result", result is RaizResult.Success)
        val health = (result as RaizResult.Success).data
        assertTrue(health.ok)
        assertFalse(health.vaultEndpoints)
        assertTrue(health.faucet.enabled)
        assertEquals("200000000", health.faucet.amountStroops)
        assertEquals(50, health.faucet.remainingToday)
        assertEquals("testnet", health.network)
    }

    @Test
    fun health503ConEnvelopeMapeaANetworkErrorConElMensaje() = runTest {
        val client = buildClient(
            errorEngine(HttpStatusCode.ServiceUnavailable, "RPC_UNREACHABLE", "RPC o Horizon no responden"),
        )

        val result = client.health()

        assertTrue(result is RaizResult.Error)
        val error = result as RaizResult.Error
        assertEquals(RaizErrorCode.NETWORK_ERROR, error.code)
        assertEquals("RPC o Horizon no responden", error.message)
    }

    companion object {
        private const val BASE_URL = "https://relayer.test"
        private const val IDEMPOTENCY_HEADER = "idempotency-key"
        private const val REDEEM_PATH = "/v1/invites/redeem"

        /** Un vector del Anexo A (`raiz-invite-v1.json`), normalizado. */
        private const val INVITE_CODE = "04HMASW9NF6YY0938NKM"
        private const val ADDRESS = "GBLS7PL5Y65DHQIPMJO6HVQLX4FXEEHQDWHGSBUTGT4V6ZV2IOACYC2P"

        /**
         * Únicas cabeceras que la app puede mandar al relayer (en minúsculas): negociación de
         * contenido, las que Ktor añade por su cuenta y la de idempotencia. Ninguna lleva credenciales.
         */
        private val CABECERAS_PERMITIDAS = setOf(
            "accept",
            "accept-charset",
            "content-type",
            "content-length",
            "user-agent",
            IDEMPOTENCY_HEADER,
        )
    }
}
