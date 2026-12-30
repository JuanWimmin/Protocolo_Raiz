package com.raiz.app.data.relayer

import com.raiz.app.data.log.AppLog
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.pocket.PocketFixtures
import com.raiz.app.data.pocket.PocketFixtures.POCKET
import com.raiz.app.data.pocket.PocketFixtures.POCKET_ID
import com.raiz.app.data.pocket.PocketFixtures.text
import com.raiz.app.data.pocket.PocketRef
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.io.IOException
import java.util.Base64
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Las dos rutas del pago sin señal y lo que dice de él `GET /v1/health`, según la referencia del relayer
 * (`docs/relayer-api.md`), sin red.
 */
class RelayerPocketTest {
    private val ref = PocketRef(PocketFixtures.deployment.networkPassphrase, POCKET, POCKET_ID)
    private val vector = PocketFixtures.valid("account_with_contribution")
    private val envelope = PocketFixtures.envelopeOf(vector)
    private val signature = vector.text("signature")
    private val txHash = "ab".repeat(32)

    private class Sent(val method: HttpMethod, val path: String, val headers: Set<String>, val body: JsonObject)

    private val sent = mutableListOf<Sent>()
    private val log = object : AppLog {
        val lines = mutableListOf<String>()
        override fun i(message: String) { lines += message }
        override fun w(message: String) { lines += message }
        override fun e(message: String) { lines += message }
    }

    private fun client(status: Int, body: String) = RelayerClient(
        HttpClient(
            MockEngine { request ->
                val text = request.body.toByteArray().decodeToString()
                sent += Sent(
                    method = request.method,
                    path = request.url.encodedPath,
                    headers = request.headers.names().map { it.lowercase() }.toSet(),
                    body = if (text.isEmpty()) JsonObject(emptyMap()) else Json.parseToJsonElement(text).jsonObject,
                )
                respond(body, HttpStatusCode.fromValue(status), headersOf(HttpHeaders.ContentType, "application/json"))
            },
        ) { relayerHttpConfig() },
        baseUrl = "https://relayer.test",
        log = log,
    )

    private fun error(code: String, details: String = "{}", retryable: Boolean = false) =
        """{"ok":false,"error":{"code":"$code","message":"mensaje de $code","retryable":$retryable,"details":$details}}"""

    private suspend fun settle(status: Int, body: String) = client(status, body).settleEnvelope(ref, envelope, signature)

    private suspend fun receipts(status: Int, body: String) = client(status, body).pocketReceipts(POCKET_ID, BUNDLE)

    // ── Salud ───────────────────────────────────────────────────────────────────────────────

    private suspend fun health(pocket: String?): RelayerHealth {
        val body = """{"ok":true,"network":"testnet","protocolVersion":30,"admin":"G","contracts":{},"faucet":{"enabled":true,""" +
            """"amountStroops":"300000000","signerAssetStroops":"7800000000","remainingToday":50},"limits":{},""" +
            """"vaultEndpoints":false,${pocket?.let { """"pocket":$it,""" }.orEmpty()}"version":"0.6.0","uptimeSeconds":3804}"""
        return (client(200, body).health() as RaizResult.Success).data
    }

    /** [TM-PKT-47] El primero es lo que respondió el relayer 0.6.0 de testnet el 27-dic-2026. */
    @Test
    fun `un relayer sin pocket no ofrece el pago sin señal`() = runTest {
        val contract = "CB3DKXZDCHI4PPX2FOPRXAEOJ3CJMDJ6EPXOURMI7H7ZAYRKWWHCKKZ3"
        val receiptKey = "GDVH7VG3BRN7VS4B7EILLXF5R4J3LRMCW2ALQHG3H5J47SE6TTLND2BI"
        val app = PocketFixtures.deployment.copy(contract = contract, receiptKeys = listOf(PocketFixtures.OPERATOR_KEY, receiptKey))
        assertTrue(app.servedBy(health("""{"contract":"$contract","receiptKey":"$receiptKey"}""")))

        assertFalse("apagado", app.servedBy(health("null")))
        assertFalse("anterior a la 0.6.0", app.servedBy(health(null)))
        assertFalse("cobra sobres, pero no firma recibos", app.servedBy(health("""{"contract":"$contract","receiptKey":null}""")))
        assertFalse("con otro contrato", app.servedBy(health("""{"contract":"$POCKET","receiptKey":"$receiptKey"}""")))
        assertFalse("con una clave que la app no trae", app.copy(receiptKeys = listOf(PocketFixtures.OPERATOR_KEY)).servedBy(health("""{"contract":"$contract","receiptKey":"$receiptKey"}""")))
    }

    // ── Recibos ─────────────────────────────────────────────────────────────────────────────

    @Test
    fun `los recibos se piden con el paquete entero, y nada mas`() = runTest {
        val body = """
            {"ok":true,"contract":"$POCKET","pocketId":"$POCKET_ID","asset":"C","cap":"50000000","validUntil":6217280,
             "redeemUntil":6251840,"keyId":"0c5b2a11","receipts":[
              {"keyIndex":0,"level":"B","observedLedger":6200100,"signature":"aa","publicKey":"04"},
              {"keyIndex":1,"level":"A","observedLedger":6200101,"signature":"bb","publicKey":"04"}]}
        """.trimIndent()
        val issued = listOf(IssuedReceipt(0, "B", 6_200_100L, "aa"), IssuedReceipt(1, "A", 6_200_101L, "bb"))
        assertEquals(PocketReceipts.Issued("0c5b2a11", issued), receipts(200, body))

        val request = sent.single()
        assertEquals(HttpMethod.Post to "/v1/pockets/$POCKET_ID/receipts", request.method to request.path)
        assertEquals(buildJsonObject { put("bundle", Base64.getEncoder().encodeToString(BUNDLE)) }, request.body)
        assertFalse("idempotency-key" in request.headers)
    }

    @Test
    fun `un rechazo trae los motivos y la llave`() = runTest {
        assertEquals(
            PocketReceipts.Rejected(listOf("software_key", "expired_certificate"), keyIndex = 3),
            receipts(422, error("ATTESTATION_REJECTED", """{"reasons":"software_key, expired_certificate","keyIndex":3}""")),
        )
        assertEquals(
            PocketReceipts.Rejected(listOf("wrong_bundle"), keyIndex = null),
            receipts(422, error("ATTESTATION_REJECTED", """{"reasons":"wrong_bundle"}""")),
        )
        assertEquals(PocketReceipts.Rejected(emptyList(), keyIndex = null), receipts(422, error("ATTESTATION_REJECTED")))
    }

    @Test
    fun `sin recibos se puede volver a pedir`() = runTest {
        val expected = listOf(
            Triple(404, "POCKET_NOT_FOUND", RaizErrorCode.POCKET_NOT_FOUND),
            Triple(404, "NOT_FOUND", RaizErrorCode.OFFLINE_PAYMENTS_OFF),
            Triple(503, "REVOCATION_LIST_UNAVAILABLE", RaizErrorCode.NETWORK_ERROR),
            Triple(503, "RPC_UNREACHABLE", RaizErrorCode.NETWORK_ERROR),
            Triple(400, "VALIDATION_ERROR", RaizErrorCode.PARSE_ERROR),
            Triple(413, "PAYLOAD_TOO_LARGE", RaizErrorCode.PARSE_ERROR),
            Triple(401, "RPC_UNREACHABLE", RaizErrorCode.UNAUTHORIZED),
            Triple(500, "ALGO_NUEVO", RaizErrorCode.UNKNOWN),
        )
        for ((status, code, wanted) in expected) assertEquals(code, PocketReceipts.Failed(wanted), receipts(status, error(code)))
        assertEquals(
            PocketReceipts.Failed(RaizErrorCode.RATE_LIMITED, retryAfterSeconds = 42),
            receipts(429, error("RATE_LIMITED", """{"retryAfterSeconds":42}""", retryable = true)),
        )
        // Un 200 que no es lo que dice la referencia no son recibos.
        for (body in listOf("", "<html>", """{"ok":true}""", """{"ok":true,"keyId":"00"}""", """{"ok":true,"receipts":[]}""")) {
            assertEquals(body, PocketReceipts.Failed(RaizErrorCode.NETWORK_ERROR), receipts(200, body))
        }
    }

    // ── Sobres ──────────────────────────────────────────────────────────────────────────────

    @Test
    fun `un sobre va con sus campos y nada mas`() = runTest {
        assertEquals(EnvelopeSettlement.Paid(txHash, 6_479_845L), settle(200, """{"ok":true,"digest":"00","txHash":"$txHash","ledger":6479845}"""))
        val request = sent.single()
        assertEquals(HttpMethod.Post to "/v1/envelopes", request.method to request.path)
        val fields = buildJsonObject {
            put("contract", POCKET)
            put("pocketId", POCKET_ID)
            put("keyIndex", 0)
            put("merchant", envelope.merchant)
            put("amount", "125000000")
            put("contribute", true)
            put("signature", signature)
        }
        assertEquals(fields, request.body)
        assertFalse("idempotency-key" in request.headers)

        client(200, """{"ok":true,"txHash":null,"ledger":null}""").settleEnvelope(ref, envelope.copy(contribute = false), signature)
        assertEquals("sin aporte también se dice", fields + ("contribute" to Json.parseToJsonElement("false")), sent.last().body.toMap())
    }

    /** [TM-PKT-48] */
    @Test
    fun `txHash null se lee y no se inventa`() = runTest {
        assertEquals(EnvelopeSettlement.Paid(null, null), settle(200, """{"ok":true,"digest":"00","txHash":null,"ledger":null}"""))
        assertNull((settle(200, """{"ok":true}""") as EnvelopeSettlement.Paid).txHash)
    }

    /** [TM-PKT-49] Con los demás el sobre todavía se puede cobrar, aunque `retryable` sea `false`: darlo por perdido sería perderlo. */
    @Test
    fun `solo tres errores de un sobre son definitivos`() = runTest {
        val final = mapOf(
            "ENVELOPE_REJECTED" to (422 to RaizErrorCode.ENVELOPE_INVALID),
            "ENVELOPE_CONFLICT" to (409 to RaizErrorCode.ENVELOPE_USED),
            "ENVELOPE_EXPIRED" to (410 to RaizErrorCode.ENVELOPE_EXPIRED),
        )
        for ((code, wanted) in final) {
            assertEquals(code, EnvelopeSettlement.Rejected(wanted.second), settle(wanted.first, error(code)))
        }
        val notYet = listOf(
            // El relayer atiende otro contrato: no dice nada de si el bolsillo está en la red.
            Triple(404, "POCKET_NOT_FOUND", RaizErrorCode.OFFLINE_PAYMENTS_OFF),
            Triple(404, "MERCHANT_NOT_FOUND", RaizErrorCode.MERCHANT_NOT_FOUND),
            Triple(404, "NOT_FOUND", RaizErrorCode.OFFLINE_PAYMENTS_OFF),
            Triple(422, "NO_TRUSTLINE", RaizErrorCode.NO_TRUSTLINE),
            Triple(422, "TRUSTLINE_DEAUTHORIZED", RaizErrorCode.UNAUTHORIZED),
            Triple(422, "CONTRACT_ERROR", RaizErrorCode.SIMULATION_FAILED),
            Triple(502, "TX_FAILED", RaizErrorCode.SIMULATION_FAILED),
            Triple(502, "UNAUTHORIZED_ADMIN", RaizErrorCode.UNAUTHORIZED),
            Triple(503, "TX_OUTCOME_UNKNOWN", RaizErrorCode.OUTCOME_UNKNOWN),
            Triple(503, "RPC_UNREACHABLE", RaizErrorCode.NETWORK_ERROR),
            Triple(503, "QUEUE_FULL", RaizErrorCode.NETWORK_ERROR),
            Triple(503, "TX_TIMEOUT", RaizErrorCode.NETWORK_ERROR),
            Triple(503, "TX_EXPIRED", RaizErrorCode.NETWORK_ERROR),
            Triple(503, "RESTORE_REQUIRED", RaizErrorCode.NETWORK_ERROR),
            Triple(400, "VALIDATION_ERROR", RaizErrorCode.PARSE_ERROR),
            Triple(500, "ALGO_NUEVO", RaizErrorCode.UNKNOWN),
        )
        for ((status, code, wanted) in notYet) assertEquals(code, EnvelopeSettlement.NotYet(wanted), settle(status, error(code)))
        assertEquals(
            EnvelopeSettlement.NotYet(RaizErrorCode.RATE_LIMITED, retryAfterSeconds = 86_000),
            settle(429, error("RATE_LIMITED", """{"retryAfterSeconds":86000}""", retryable = true)),
        )
        for (body in listOf("", "<html>", """{"ok":false}""")) {
            assertEquals(body, EnvelopeSettlement.NotYet(RaizErrorCode.NETWORK_ERROR), settle(502, body))
        }
    }

    /** [TM-PKT-260] Con una espera sin fin, un relayer estropeado dejaría sin usar el camino que paga RAÍZ. */
    @Test
    fun `el relayer no puede pedir que se espere mas de un dia`() = runTest {
        suspend fun wait(seconds: String) =
            (settle(429, error("RATE_LIMITED", """{"retryAfterSeconds":$seconds}""", retryable = true)) as EnvelopeSettlement.NotYet).retryAfterSeconds
        assertEquals(86_400L, wait("86400"))
        assertEquals(86_400L, wait("86401"))
        assertEquals(86_400L, wait("${Long.MAX_VALUE}"))
        for (none in listOf("0", "-1", "null", "\"pronto\"")) assertNull(none, wait(none))
    }

    /** Un POST sin respuesta pudo llegar. Repetirlo no cobra dos veces. */
    @Test
    fun `sin respuesta no se sabe, y se puede repetir`() = runTest {
        val silent = RelayerClient(HttpClient(MockEngine { throw IOException("sin red $POCKET_ID") }) { relayerHttpConfig() }, "https://relayer.test", log)
        assertEquals(EnvelopeSettlement.NotYet(RaizErrorCode.NETWORK_ERROR), silent.settleEnvelope(ref, envelope, signature))
        assertEquals(PocketReceipts.Failed(RaizErrorCode.NETWORK_ERROR), silent.pocketReceipts(POCKET_ID, BUNDLE))
        assertPrivate()
    }

    /** [TM-PKT-248] Un cobro tiene otro camino, y quien lo mira está esperando. Los recibos solo los da el relayer. */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `al relayer se le espera medio minuto por un cobro, y mas por los recibos`() = runTest {
        val engine = MockEngineConfig().apply {
            dispatcher = StandardTestDispatcher(testScheduler)
            addHandler { awaitCancellation() }
        }
        val silent = RelayerClient(HttpClient(MockEngine(engine)) { relayerHttpConfig() }, "https://relayer.test", log)
        assertEquals(EnvelopeSettlement.NotYet(RaizErrorCode.NETWORK_ERROR), silent.settleEnvelope(ref, envelope, signature))
        assertEquals(30_000L, testScheduler.currentTime)
        assertEquals(PocketReceipts.Failed(RaizErrorCode.NETWORK_ERROR), silent.pocketReceipts(POCKET_ID, BUNDLE))
        assertEquals(30_000L + 95_000L, testScheduler.currentTime)
    }

    @Test
    fun `cancelar no es un fallo de la red`() = runTest {
        val waiting = RelayerClient(HttpClient(MockEngine { awaitCancellation() }) { relayerHttpConfig() }, "https://relayer.test", log)
        var answer: EnvelopeSettlement? = null
        val job = launch { answer = waiting.settleEnvelope(ref, envelope, signature) }
        testScheduler.runCurrent()
        job.cancelAndJoin()
        assertNull("quien ya se fue no recibe respuesta", answer)
    }

    /** [TM-PKT-50] `pocketId` une los pagos de una persona y lleva a la cuenta que abrió el bolsillo. */
    @Test
    fun `el registro no dice de que bolsillo, sobre ni comercio se trata`() = runTest {
        settle(200, """{"ok":true,"digest":"${vector.text("digest")}","txHash":"$txHash","ledger":1}""")
        settle(409, error("ENVELOPE_CONFLICT", """{"paidDigest":"${vector.text("digest")}"}"""))
        settle(502, "<html>$POCKET_ID")
        receipts(200, """{"ok":true,"pocketId":"$POCKET_ID","keyId":"00","receipts":[]}""")
        receipts(422, error("ATTESTATION_REJECTED", """{"reasons":"wrong_bundle"}"""))
        assertTrue(log.lines.toString(), log.lines.any { "ENVELOPE_CONFLICT" in it } && log.lines.any { "ATTESTATION_REJECTED" in it })
        assertPrivate()
    }

    private fun assertPrivate() {
        assertTrue(log.lines.isNotEmpty())
        val secrets = listOf(POCKET_ID, vector.text("digest"), envelope.merchant, signature, Base64.getEncoder().encodeToString(BUNDLE))
        for (line in log.lines) assertTrue(line, secrets.none { it.take(8) in line })
    }

    private companion object {
        /** Bytes cualesquiera, con alguno que en base64 da `+` y `/`. */
        val BUNDLE = ByteArray(64) { (it * 251).toByte() }
    }
}
