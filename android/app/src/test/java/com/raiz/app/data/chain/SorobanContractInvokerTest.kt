package com.raiz.app.data.chain

import com.ionspin.kotlin.bignum.integer.BigInteger
import com.raiz.app.data.chain.PaymentVectors.replacing
import com.raiz.app.data.chain.V2Fixtures.ASSET
import com.raiz.app.data.chain.V2Fixtures.MERCHANT
import com.raiz.app.data.chain.V2Fixtures.PAYER
import com.raiz.app.data.chain.V2Fixtures.POOL
import com.raiz.app.data.chain.V2Fixtures.SIGNER
import com.raiz.app.data.chain.V2Fixtures.arr
import com.raiz.app.data.chain.V2Fixtures.obj
import com.raiz.app.data.chain.V2Fixtures.scVal
import com.raiz.app.data.chain.V2Fixtures.str
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.pocket.PocketFixtures
import com.raiz.app.data.stellar.TxJournal
import com.soneso.stellar.sdk.Address
import com.soneso.stellar.sdk.Network
import com.soneso.stellar.sdk.StrKey
import com.soneso.stellar.sdk.Transaction
import com.soneso.stellar.sdk.rpc.SorobanServer
import com.soneso.stellar.sdk.scval.Scv
import com.soneso.stellar.sdk.xdr.ContractDataDurabilityXdr
import com.soneso.stellar.sdk.xdr.ContractDataEntryXdr
import com.soneso.stellar.sdk.xdr.ContractEventBodyXdr
import com.soneso.stellar.sdk.xdr.ContractEventTypeXdr
import com.soneso.stellar.sdk.xdr.ContractEventV0Xdr
import com.soneso.stellar.sdk.xdr.ContractEventXdr
import com.soneso.stellar.sdk.xdr.ContractIDXdr
import com.soneso.stellar.sdk.xdr.DiagnosticEventXdr
import com.soneso.stellar.sdk.xdr.ExtensionPointXdr
import com.soneso.stellar.sdk.xdr.HashXdr
import com.soneso.stellar.sdk.xdr.Int64Xdr
import com.soneso.stellar.sdk.xdr.LedgerEntryChangesXdr
import com.soneso.stellar.sdk.xdr.LedgerEntryDataXdr
import com.soneso.stellar.sdk.xdr.LedgerKeyContractDataXdr
import com.soneso.stellar.sdk.xdr.LedgerKeyXdr
import com.soneso.stellar.sdk.xdr.OperationMetaV2Xdr
import com.soneso.stellar.sdk.xdr.SCAddressXdr
import com.soneso.stellar.sdk.xdr.SCErrorXdr
import com.soneso.stellar.sdk.xdr.SCValXdr
import com.soneso.stellar.sdk.xdr.SorobanAuthorizationEntryXdr
import com.soneso.stellar.sdk.xdr.SorobanAuthorizedInvocationXdr
import com.soneso.stellar.sdk.xdr.SorobanCredentialsXdr
import com.soneso.stellar.sdk.xdr.SorobanTransactionMetaExtXdr
import com.soneso.stellar.sdk.xdr.SorobanTransactionMetaV2Xdr
import com.soneso.stellar.sdk.xdr.TransactionMetaV4Xdr
import com.soneso.stellar.sdk.xdr.TransactionMetaXdr
import com.soneso.stellar.sdk.xdr.TransactionResultCodeXdr
import com.soneso.stellar.sdk.xdr.TransactionResultExtXdr
import com.soneso.stellar.sdk.xdr.TransactionResultResultXdr
import com.soneso.stellar.sdk.xdr.TransactionResultXdr
import com.soneso.stellar.sdk.xdr.Uint32Xdr
import com.soneso.stellar.sdk.xdr.toXdrBase64
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import java.io.IOException
import java.net.ServerSocket
import java.util.Collections
import kotlin.concurrent.thread
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Punto 4 de la verificación de C1: la puerta real, sin red. El SDK 1.6.0 acepta el cliente HTTP
 * del servidor (`SorobanServer(url, httpClient)`), así que [SorobanContractInvoker] recibe el
 * servidor por su constructor interno y aquí lleva uno sobre Ktor `MockEngine`, como
 * `AnchorClientTest`. El RPC de mentira contesta JSON-RPC con XDR armado en el test y apunta cada
 * petición; las esperas (`delay`) pasan en el tiempo virtual de `runTest`. Lo que recibe es lo que
 * recibiría el de verdad: el SDK arma el JSON de cada petición por su cuenta, y el cliente de mentira
 * lee las respuestas con la misma configuración que `SorobanServer.defaultHttpClient()`.
 *
 * Cubre el envío (pendiente y luego confirmada, duplicada, rechazada, sin respuesta al enviar,
 * vencida, sin veredicto, reintento), la precondición del firmante, la falta de despliegue, la
 * simulación y el barrido de eventos (cursor repetido, error de retención y otro error del RPC).
 * Desde C2, también la lectura de una transacción por su hash (la que envía el kit de una wallet
 * passkey): confirmada con sus eventos, desconocida, fallida con su error y sin respuesta del RPC. Y las
 * dos lecturas del pago sin señal: el último ledger y una entrada guardada por un contrato. Al final, con el
 * cliente HTTP de la app: qué excepciones salen de verdad cuando no hay red.
 */
class SorobanContractInvokerTest {

    /** Una petición que llegó al RPC de mentira. */
    private data class Request(val method: String, val params: JsonObject?)

    /** Un error JSON-RPC: el RPC de mentira lo devuelve en vez de `result`. */
    private class RpcError(val code: Int, override val message: String) : Exception(message)

    /** Contesta lo que hay delante del RPC: un código HTTP con una página, sin JSON. */
    private class HttpError(val status: HttpStatusCode) : Exception("HTTP $status")

    private val requests: MutableList<Request> = Collections.synchronizedList(mutableListOf())
    private var serversCreated = 0
    private val network = Network(V2Fixtures.deployments.networkPassphrase)

    private fun methods(): List<String> = requests.map { it.method }

    /**
     * La puerta real sobre el RPC de mentira. [answer] recibe cada petición y devuelve el JSON de su
     * `result`; lanza [RpcError] para un error JSON-RPC, [HttpError] si no contesta el RPC, o cualquier
     * otra excepción para un fallo de red.
     */
    private fun invoker(
        deployments: DeploymentsV2Source = V2Fixtures.source,
        answer: (Request) -> String,
    ): SorobanContractInvoker {
        val engine = MockEngine { request ->
            val body = Json.parseToJsonElement(request.body.toByteArray().decodeToString()).jsonObject
            val received = Request(body.getValue("method").jsonPrimitive.content, body["params"] as? JsonObject)
            requests += received
            val reply = try {
                """{"jsonrpc":"2.0","id":"1","result":${answer(received)}}"""
            } catch (e: RpcError) {
                """{"jsonrpc":"2.0","id":"1","error":{"code":${e.code},"message":"${e.message}"}}"""
            } catch (e: HttpError) {
                return@MockEngine respond("<html>${e.status}</html>", e.status, headersOf(HttpHeaders.ContentType, "text/html"))
            }
            respond(reply, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        }
        val http = HttpClient(engine) {
            install(ContentNegotiation) {
                json(
                    Json {
                        ignoreUnknownKeys = true
                        isLenient = true
                        encodeDefaults = false
                    },
                )
            }
        }
        return SorobanContractInvoker(deployments) { url ->
            serversCreated++
            SorobanServer(url, http)
        }
    }

    private fun unexpected(request: Request): Nothing = throw AssertionError("petición inesperada: ${request.method}")

    // ── Lo que contesta el RPC ──────────────────────────────────────────────────────────────

    private val call = ContractCall(
        contractId = POOL,
        function = "pay_merchant",
        args = listOf(
            CallArg("payer", Address(SIGNER).toSCVal()),
            CallArg("merchant", Address(MERCHANT).toSCVal()),
            CallArg("price", Scv.toInt128(BigInteger.fromLong(42_000_000L))),
            CallArg("contribute", Scv.toBoolean(true)),
        ),
    )

    /** El evento `payment_v2` del caso "contribution-on" de los vectores. */
    private val paymentVector: JsonObject = V2Fixtures.json("vectors/payment_v2.json").arr("cases")
        .map { it.jsonObject }.single { it.getValue("name").str() == "contribution-on" }.obj("event")
    private val paymentTopics: List<String> = paymentVector.arr("topics").map { it.jsonObject.getValue("xdr").str() }
    private val paymentData: String = paymentVector.obj("data").getValue("xdr").str()

    /** Ese evento como lo emite el contrato, en XDR. */
    private val paymentEvent = ContractEventXdr(
        ext = ExtensionPointXdr.Void,
        contractId = ContractIDXdr(HashXdr(StrKey.decodeContract(POOL))),
        type = ContractEventTypeXdr.CONTRACT,
        body = ContractEventBodyXdr.V0(ContractEventV0Xdr(paymentTopics.map(::scVal), scVal(paymentData))),
    )

    /** Cómo tiene que llegar ese evento a la app, como texto comparable. */
    private val expectedEvent = "${paymentVector.getValue("contract_id").str()} ${paymentTopics.joinToString(",")} $paymentData"

    private fun xdrOf(event: ContractEvent): String =
        "${event.contractId} ${event.topics.joinToString(",") { it.toXdrBase64() }} ${event.data.toXdrBase64()}"

    private fun ledgerEntries(): String =
        """{"entries":[{"key":"AAAAAA==","xdr":"${accountEntryXdr(SIGNER, SEQUENCE)}","lastModifiedLedgerSeq":900}],"latestLedger":$LATEST}"""

    private fun latestLedger(): String =
        """{"id":"${"ab".repeat(32)}","protocolVersion":23,"sequence":$LATEST,"closeTime":$NOW}"""

    private fun simulation(): String =
        """{"transactionData":"${sorobanDataXdr()}","minResourceFee":10000,"results":[{"auth":[],"xdr":"${RETURNED.toXdrBase64()}"}],"latestLedger":$LATEST}"""

    /** Las respuestas a los pasos de antes del envío: cuenta, hora de la red y simulación. */
    private fun beforeSending(request: Request): String? = when (request.method) {
        "getLedgerEntries" -> ledgerEntries()
        "getLatestLedger" -> latestLedger()
        "simulateTransaction" -> simulation()
        else -> null
    }

    private fun sent(status: String, extra: String = ""): String =
        """{"status":"$status","hash":"${"0".repeat(64)}","latestLedger":$LATEST,"latestLedgerCloseTime":$NOW$extra}"""

    private fun notFound(closeTime: Long): String =
        """{"status":"NOT_FOUND","latestLedger":$LATEST,"latestLedgerCloseTime":$closeTime,"oldestLedger":1,"oldestLedgerCloseTime":1}"""

    /**
     * La transacción entró. Sus eventos van en el campo `events` del RPC o, con [eventsInMeta], solo
     * en los metadatos V4 (por operación), como en un RPC sin ese campo.
     */
    private fun success(eventsInMeta: Boolean, events: List<ContractEventXdr> = listOf(paymentEvent)): String {
        val meta = TransactionMetaXdr.V4(
            TransactionMetaV4Xdr(
                ext = ExtensionPointXdr.Void,
                txChangesBefore = LedgerEntryChangesXdr(emptyList()),
                operations = listOf(
                    OperationMetaV2Xdr(
                        ext = ExtensionPointXdr.Void,
                        changes = LedgerEntryChangesXdr(emptyList()),
                        events = if (eventsInMeta) events else emptyList(),
                    ),
                ),
                txChangesAfter = LedgerEntryChangesXdr(emptyList()),
                sorobanMeta = SorobanTransactionMetaV2Xdr(ext = SorobanTransactionMetaExtXdr.Void, returnValue = RETURNED),
                events = emptyList(),
                diagnosticEvents = emptyList(),
            ),
        ).toXdrBase64()
        val rpcEvents = if (eventsInMeta) "" else {
            ",\"events\":{\"contractEventsXdr\":[[${events.joinToString(",") { "\"${it.toXdrBase64()}\"" }}]]}"
        }
        // El último ledger de la red ya va por delante del de la transacción: cuenta el de ella.
        return """{"status":"SUCCESS","latestLedger":${LEDGER + 3},"latestLedgerCloseTime":${NOW + 10},""" +
            """"ledger":$LEDGER,"createdAt":${NOW + 10},"applicationOrder":1,"resultMetaXdr":"$meta"$rpcEvents}"""
    }

    // ── Lo que comprueban los tests ─────────────────────────────────────────────────────────

    /** El sobre que llegó a `sendTransaction` (el primero, si hubo varios). */
    private fun sentEnvelope(): Transaction {
        val params = requests.first { it.method == "sendTransaction" }.params!!
        return Transaction.fromEnvelopeXdr(params.getValue("transaction").jsonPrimitive.content, network)
    }

    private fun polledHashes(): List<String> =
        requests.filter { it.method == "getTransaction" }.map { it.params!!.getValue("hash").jsonPrimitive.content }

    private fun confirmedOf(result: ChainResult<TxOutcome<SubmittedCall>>): TxOutcome.Confirmed<SubmittedCall> {
        if (result is ChainResult.Ok) {
            val outcome = result.value
            if (outcome is TxOutcome.Confirmed) return outcome
        }
        throw AssertionError("se esperaba una transacción confirmada: $result")
    }

    private fun <T> valueOf(result: ChainResult<T>): T =
        (result as? ChainResult.Ok)?.value ?: throw AssertionError("se esperaba un resultado: $result")

    private fun failureOf(result: ChainResult<*>): ChainFailure =
        (result as? ChainResult.Failed)?.failure ?: throw AssertionError("se esperaba un fallo: $result")

    private class RecordingJournal : TxJournal {
        val entries = mutableListOf<String>()

        override suspend fun signed(txHash: String, validUntilSec: Long, sequence: Long) {
            entries += "signed $txHash $validUntilSec $sequence"
        }

        override suspend fun settled(txHash: String) {
            entries += "settled $txHash"
        }
    }

    /** El diario de una transacción firmada con `maxTime` = hora de la red + 45 s y secuencia + 1. */
    private fun signedEntry(hash: String) = "signed $hash ${NOW + SorobanContractInvoker.TX_TIMEOUT_SEC} ${SEQUENCE + 1}"

    // ── Envío ───────────────────────────────────────────────────────────────────────────────

    @Test
    fun pendingThenSuccessIsConfirmedWithItsValueAndEvents() = runTest {
        var polls = 0
        val invoker = invoker { request ->
            beforeSending(request) ?: when (request.method) {
                "sendTransaction" -> sent("PENDING")
                "getTransaction" -> if (++polls == 1) notFound(closeTime = NOW + 5) else success(eventsInMeta = false)
                else -> unexpected(request)
            }
        }
        val journal = RecordingJournal()
        val signer = FakeSigner(SIGNER)
        val confirmed = confirmedOf(invoker.submit(call, signer, journal))

        val envelope = sentEnvelope()
        val hash = envelope.hashHex()
        assertEquals(
            listOf("getLedgerEntries", "getLatestLedger", "simulateTransaction", "sendTransaction", "getTransaction", "getTransaction"),
            methods(),
        )
        assertEquals(SIGNER, envelope.sourceAccount)
        assertEquals(SEQUENCE + 1, envelope.sequenceNumber)
        assertEquals(NOW + SorobanContractInvoker.TX_TIMEOUT_SEC, envelope.getTimeBounds()!!.maxTime)
        assertEquals(1, signer.signatures)
        assertEquals("se consulta el hash del sobre enviado", listOf(hash, hash), polledHashes())
        assertEquals(listOf(signedEntry(hash), "settled $hash"), journal.entries)
        assertEquals(hash, confirmed.txHash)
        assertEquals(LEDGER, confirmed.ledger)
        assertEquals(RETURNED.toXdrBase64(), confirmed.value.returnValue.toXdrBase64())
        assertEquals(listOf(expectedEvent), confirmed.value.events.map(::xdrOf))
    }

    @Test
    fun aDuplicateIsFollowedByHashAndTheEventsComeFromTheMetaWhenTheRpcDoesNotSendThem() = runTest {
        // Un evento de sistema en la misma operación: la app solo toma los de contrato.
        val system = paymentEvent.copy(type = ContractEventTypeXdr.SYSTEM)
        val invoker = invoker { request ->
            beforeSending(request) ?: when (request.method) {
                "sendTransaction" -> sent("DUPLICATE")
                "getTransaction" -> success(eventsInMeta = true, events = listOf(system, paymentEvent))
                else -> unexpected(request)
            }
        }
        val journal = RecordingJournal()
        val confirmed = confirmedOf(invoker.submit(call, FakeSigner(SIGNER), journal))

        val hash = sentEnvelope().hashHex()
        assertEquals(1, methods().count { it == "sendTransaction" })
        assertEquals(listOf(hash), polledHashes())
        assertEquals(hash, confirmed.txHash)
        assertEquals(listOf(expectedEvent), confirmed.value.events.map(::xdrOf))
        assertEquals(listOf(signedEntry(hash), "settled $hash"), journal.entries)
    }

    @Test
    fun anErrorFromSendIsARejectionWithTheJournalClosed() = runTest {
        val badSeq = TransactionResultXdr(
            feeCharged = Int64Xdr(100L),
            result = TransactionResultResultXdr.Void(TransactionResultCodeXdr.txBAD_SEQ),
            ext = TransactionResultExtXdr.Void,
        ).toXdrBase64()
        val invoker = invoker { request ->
            beforeSending(request) ?: when (request.method) {
                "sendTransaction" -> sent("ERROR", ",\"errorResultXdr\":\"$badSeq\"")
                else -> unexpected(request)
            }
        }
        val journal = RecordingJournal()
        val failure = failureOf(invoker.submit(call, FakeSigner(SIGNER), journal))

        val hash = sentEnvelope().hashHex()
        assertTrue("$failure", failure is ChainFailure.Rejected && "txBAD_SEQ" in failure.diagnostic && hash in failure.diagnostic)
        assertEquals("rechazada: ni está en vuelo ni puede entrar", listOf(signedEntry(hash), "settled $hash"), journal.entries)
        assertFalse("una transacción rechazada no se sondea", "getTransaction" in methods())
    }

    @Test
    fun aSendWithoutAnswerIsLookedUpByHashAndNotSentAgain() = runTest {
        val invoker = invoker { request ->
            beforeSending(request) ?: when (request.method) {
                "sendTransaction" -> throw IOException("connection reset")
                "getTransaction" -> success(eventsInMeta = false)
                else -> unexpected(request)
            }
        }
        val journal = RecordingJournal()
        val confirmed = confirmedOf(invoker.submit(call, FakeSigner(SIGNER), journal))

        val hash = sentEnvelope().hashHex()
        assertEquals("el envío pudo llegar: no se repite", 1, methods().count { it == "sendTransaction" })
        assertEquals(listOf(hash), polledHashes())
        assertEquals(hash, confirmed.txHash)
        assertEquals(listOf(signedEntry(hash), "settled $hash"), journal.entries)
    }

    @Test
    fun notFoundAfterMaxTimeIsExpiredWithTheJournalClosed() = runTest {
        var polls = 0
        val invoker = invoker { request ->
            beforeSending(request) ?: when (request.method) {
                "sendTransaction" -> sent("PENDING")
                // Primero la red está justo en maxTime (aún puede entrar); después ya cerró un ledger más tarde.
                "getTransaction" -> notFound(closeTime = if (++polls == 1) NOW + 45 else NOW + 46)
                else -> unexpected(request)
            }
        }
        val journal = RecordingJournal()
        val failure = failureOf(invoker.submit(call, FakeSigner(SIGNER), journal))

        val hash = sentEnvelope().hashHex()
        assertTrue("$failure", failure is ChainFailure.Expired && failure.txHash == hash)
        assertEquals(2, polls)
        assertEquals(listOf(signedEntry(hash), "settled $hash"), journal.entries)
    }

    @Test
    fun withoutAVerdictTheTransactionIsPendingWithTheJournalOpen() = runTest {
        val invoker = invoker { request ->
            beforeSending(request) ?: when (request.method) {
                "sendTransaction" -> sent("PENDING")
                "getTransaction" -> notFound(closeTime = NOW + 5)
                else -> unexpected(request)
            }
        }
        val journal = RecordingJournal()
        val result = invoker.submit(call, FakeSigner(SIGNER), journal)

        val hash = sentEnvelope().hashHex()
        assertEquals(ChainResult.Ok(TxOutcome.Pending(hash)), result)
        assertEquals(SorobanContractInvoker.AWAIT_POLLS, polledHashes().size)
        assertEquals("puede entrar todavía: el diario sigue abierto", listOf(signedEntry(hash)), journal.entries)
    }

    @Test
    fun tryAgainLaterSendsTheSameEnvelopeAgain() = runTest {
        var sends = 0
        val invoker = invoker { request ->
            beforeSending(request) ?: when (request.method) {
                "sendTransaction" -> sent(if (++sends == 1) "TRY_AGAIN_LATER" else "PENDING")
                "getTransaction" -> success(eventsInMeta = false)
                else -> unexpected(request)
            }
        }
        confirmedOf(invoker.submit(call, FakeSigner(SIGNER), null))

        val envelopes = requests.filter { it.method == "sendTransaction" }.map { it.params!!.getValue("transaction").jsonPrimitive.content }
        assertEquals(2, envelopes.size)
        assertEquals("el mismo sobre, firmado una vez", 1, envelopes.distinct().size)
    }

    // ── Lo que se enseñó es lo que se firma ─────────────────────────────────────────────────

    /** El pago, con lo que vio quien paga: el precio al comercio y 840 000 stroops de aporte. */
    private val shownCall = call.copy(
        shown = listOf(TokenTransfer(ASSET, SIGNER, MERCHANT, 42_000_000L), TokenTransfer(ASSET, SIGNER, POOL, 840_000L)),
    )

    /** Lo que autoriza ese pago, como lo grabó el contrato. */
    private val agreed = PaymentVectors.authorization(PaymentVectors.case("contribution-on"), payer = SIGNER)

    /** La simulación, cuando pide a la cuenta fuente que autorice [asked]. */
    private fun asking(asked: List<SorobanAuthorizedInvocationXdr>): String {
        val entries = asked.joinToString(",") { "\"${SorobanAuthorizationEntryXdr(SorobanCredentialsXdr.Void, it).toXdrBase64()}\"" }
        return simulation().replace("\"auth\":[]", "\"auth\":[$entries]")
    }

    @Test
    fun aPaymentThatIsWhatWasShownIsSignedAndSent() = runTest {
        val invoker = invoker { request ->
            when (request.method) {
                "simulateTransaction" -> asking(listOf(agreed))
                "sendTransaction" -> sent("PENDING")
                "getTransaction" -> success(eventsInMeta = false)
                else -> beforeSending(request) ?: unexpected(request)
            }
        }
        val signer = FakeSigner(SIGNER)
        confirmedOf(invoker.submit(shownCall, signer, null))
        assertEquals(1, signer.signatures)
    }

    /** Entre que se enseñó la cifra y se confirmó, el contrato cambió lo que cobra. */
    @Test
    fun ifTheNetworkAsksForAnythingElseNothingIsSigned() = runTest {
        val dearer = agreed.replacing(ScWrite.i128(840_000L).toXdrBase64(), ScWrite.i128(2_100_000L))
        val asked = mapOf(
            "otro aporte" to listOf(dearer),
            "otra transferencia" to listOf(agreed.copy(subInvocations = agreed.subInvocations + agreed.subInvocations.last())),
            "lo mismo dos veces" to listOf(agreed, agreed),
            "nada" to emptyList(),
        )
        for ((what, invocations) in asked) {
            requests.clear()
            val invoker = invoker { request ->
                if (request.method == "simulateTransaction") asking(invocations) else beforeSending(request) ?: unexpected(request)
            }
            val journal = RecordingJournal()
            val signer = FakeSigner(SIGNER)
            val failure = failureOf(invoker.submit(shownCall, signer, journal))

            assertTrue("$what: $failure", failure is ChainFailure.NotAsShown)
            assertEquals(what, 0, signer.signatures)
            assertTrue(what, journal.entries.isEmpty())
            assertFalse(what, "sendTransaction" in methods())
        }
    }

    /** [TM-PKT-257] Cobrar un sobre y recuperar lo que sobra no piden permiso a nadie. Si la red lo pide, ese contrato ya es otro. */
    @Test
    fun whatAnyoneCanSendIsNotSignedIfTheNetworkAsksForThePermissionOfTheSender() = runTest {
        suspend fun send(asked: List<SorobanAuthorizedInvocationXdr>, signer: FakeSigner): ChainResult<TxOutcome<SubmittedCall>> {
            requests.clear()
            val invoker = invoker { request ->
                when (request.method) {
                    "simulateTransaction" -> asking(asked)
                    "sendTransaction" -> sent("PENDING")
                    "getTransaction" -> success(eventsInMeta = false)
                    else -> beforeSending(request) ?: unexpected(request)
                }
            }
            return invoker.submit(call.copy(byAnyone = true), signer, null)
        }
        val signer = FakeSigner(SIGNER)
        confirmedOf(send(emptyList(), signer))
        assertEquals(1, signer.signatures)

        val failure = failureOf(send(listOf(agreed), signer))
        assertTrue("$failure", failure is ChainFailure.Host && failure.type == "Auth")
        assertEquals("no firma otra vez", 1, signer.signatures)
        assertFalse("sendTransaction" in methods())
    }

    /** El diario va antes que el envío: si no se pudo anotar qué transacción es, no se manda. */
    @Test
    fun whatTheJournalCannotWriteIsNotSent() = runTest {
        val invoker = invoker { request -> beforeSending(request) ?: unexpected(request) }
        val journal = object : TxJournal {
            override suspend fun signed(txHash: String, validUntilSec: Long, sequence: Long) = throw IOException("el disco está lleno")
            override suspend fun settled(txHash: String) = throw AssertionError("no hubo envío")
        }
        failureOf(invoker.submit(call, FakeSigner(SIGNER), journal))
        assertFalse("sendTransaction" in methods())
    }

    /** El cobro automático de los sobres y lo que haga la persona a la vez salen de la misma cuenta. */
    @Test
    fun twoAtOnceFromTheSameAccountGoOneAfterTheOther() = runTest {
        val invoker = invoker { request ->
            when (request.method) {
                "sendTransaction" -> sent("PENDING")
                "getTransaction" -> success(eventsInMeta = false)
                else -> beforeSending(request) ?: unexpected(request)
            }
        }
        List(2) { async { confirmedOf(invoker.submit(call, FakeSigner(SIGNER), null)) } }.awaitAll()
        val steps = methods().filter { it == "getLedgerEntries" || it == "getTransaction" }
        assertEquals("la segunda lee su secuencia cuando la primera ya entró", steps.distinct() + steps.distinct(), steps)
    }

    @Test
    fun aContractSignerIsRefusedBeforeAnyRequest() = runTest {
        val invoker = invoker { request -> unexpected(request) }
        val journal = RecordingJournal()
        val signer = FakeSigner(PAYER)
        val failure = failureOf(invoker.submit(call, signer, journal))

        assertTrue("$failure", failure is ChainFailure.Host && failure.type == "Auth")
        assertEquals(unsupportedSigner(signer), failure)
        assertTrue(requests.isEmpty())
        assertTrue(journal.entries.isEmpty())
        assertEquals(0, signer.signatures)
    }

    @Test
    fun withoutADeploymentNothingReachesTheNetwork() = runTest {
        val missing = DeploymentsV2Source { RaizResult.Error(RaizErrorCode.NOT_FOUND, DeploymentsV2Loader.NO_DEPLOYMENT) }
        val invoker = invoker(deployments = missing) { request -> unexpected(request) }
        val results = listOf(
            invoker.simulate(call),
            invoker.submit(call, FakeSigner(SIGNER), null),
            invoker.events(EventQuery(POOL, listOf(Scv.toSymbol("payment_v2")))),
            invoker.transaction("cd".repeat(32)),
        )
        for (result in results) {
            val failure = failureOf(result)
            assertTrue("$failure", failure is ChainFailure.Config && failure.code == RaizErrorCode.NOT_FOUND)
        }
        assertEquals("sin despliegue no se crea el servidor", 0, serversCreated)
        assertTrue(requests.isEmpty())
    }

    // ── Simulación ──────────────────────────────────────────────────────────────────────────

    @Test
    fun aReadSimulatesWithoutAskingForTheAccountOrSigning() = runTest {
        val invoker = invoker { request -> if (request.method == "simulateTransaction") simulation() else unexpected(request) }
        val read = valueOf(invoker.simulate(call))

        assertEquals(RETURNED.toXdrBase64(), read.value.toXdrBase64())
        assertEquals(LATEST, read.ledger)
        assertEquals(listOf("simulateTransaction"), methods())
        val tx = Transaction.fromEnvelopeXdr(requests.single().params!!.getValue("transaction").jsonPrimitive.content, network)
        assertEquals(SorobanContractInvoker.SIMULATION_SOURCE, tx.sourceAccount)
        assertTrue(tx.signatures.isEmpty())
    }

    /** Dar por bueno el último ledger de la red haría vencer cosas que el servidor no ha visto. */
    @Test
    fun aServerThatDoesNotSayItsLedgerCountsAsTheOldest() = runTest {
        val silent = simulation().replace(",\"latestLedger\":$LATEST", "")
        assertFalse("latestLedger" in silent)
        assertEquals(0L, valueOf(invoker { silent }.simulate(call)).ledger)
    }

    // ── El RPC no da abasto ─────────────────────────────────────────────────────────────────

    /** Los fallos de `stellar-rpc` que no son de la petición, como los escribe, y lo que contesta el servidor que tiene delante. */
    private val busy = listOf(
        RpcError(-32001, "request exceeded processing limit threshold"),
        RpcError(-32003, "request failed to process due to internal issue"),
        RpcError(-32004, "preflight queue full; retry later"),
        RpcError(-32098, "rpc queue for simulateTransaction surpassed queue limit of 100 requests"),
        RpcError(-32603, "could not get latest ledger sequence"),
        HttpError(HttpStatusCode.TooManyRequests),
        HttpError(HttpStatusCode.ServiceUnavailable),
        HttpError(HttpStatusCode.GatewayTimeout),
    )

    /** [TM-PKT-241] Testnet lo contesta a ratos, y basta con esperar. Tomado por un no, la persona lee que la operación no se completó. */
    @Test
    fun aBusyRpcIsAskedAgain() = runTest {
        for (error in busy) {
            requests.clear()
            val read = valueOf(invoker { if (requests.size < 3) throw error else simulation() }.simulate(call))
            assertEquals(error.message, RETURNED.toXdrBase64(), read.value.toXdrBase64())
            assertEquals(error.message, List(3) { "simulateTransaction" }, methods())
        }
    }

    /** Si sigue así es como si no hubiera red: nada se da por rechazado. */
    @Test
    fun anRpcThatStaysBusyIsANetworkFailure() = runTest {
        for (error in busy) {
            requests.clear()
            val failure = failureOf(invoker { throw error }.simulate(call))
            assertTrue("$error: $failure", failure is ChainFailure.Network)
            assertEquals(error.message, 3, requests.size)
        }
    }

    /** Lo que dice de la propia petición no cambia por repetirla. */
    @Test
    fun aRequestTheRpcRefusesIsNotAskedAgain() = runTest {
        for (code in listOf(-32700, -32600, -32601, -32602)) {
            requests.clear()
            val failure = failureOf(invoker { throw RpcError(code, "invalid params") }.simulate(call))
            assertTrue("$code: $failure", failure is ChainFailure.Rejected)
            assertEquals("$code", 1, requests.size)
        }
    }

    /** Y un pago se firma y se manda una sola vez. */
    @Test
    fun aPaymentThatFoundTheRpcBusyIsSentOnce() = runTest {
        var simulations = 0
        val invoker = invoker { request ->
            when (request.method) {
                "simulateTransaction" -> if (++simulations == 1) throw RpcError(-32004, "preflight queue full; retry later") else simulation()
                "sendTransaction" -> sent("PENDING")
                "getTransaction" -> success(eventsInMeta = false)
                else -> beforeSending(request) ?: unexpected(request)
            }
        }
        val signer = FakeSigner(SIGNER)
        confirmedOf(invoker.submit(call, signer, RecordingJournal()))

        assertEquals(2, simulations)
        assertEquals(1, signer.signatures)
        assertEquals(1, methods().count { it == "sendTransaction" })
    }

    // ── Lectura por hash (C2) ───────────────────────────────────────────────────────────────

    /** El hash que devolvió el kit de una wallet passkey. */
    private val kitHash = "cd".repeat(32)

    /** La transacción entró y falló: `Error(Contract, #104)` del Pool en los diagnósticos de sus metadatos. */
    private fun failed(): String {
        val diagnostic = DiagnosticEventXdr(
            inSuccessfulContractCall = false,
            event = ContractEventXdr(
                ext = ExtensionPointXdr.Void,
                contractId = ContractIDXdr(HashXdr(StrKey.decodeContract(POOL))),
                type = ContractEventTypeXdr.DIAGNOSTIC,
                body = ContractEventBodyXdr.V0(
                    ContractEventV0Xdr(
                        listOf(Scv.toSymbol("error"), SCValXdr.Error(SCErrorXdr.ContractCode(Uint32Xdr(104u)))),
                        Scv.toVoid(),
                    ),
                ),
            ),
        )
        val meta = TransactionMetaXdr.V4(
            TransactionMetaV4Xdr(
                ext = ExtensionPointXdr.Void,
                txChangesBefore = LedgerEntryChangesXdr(emptyList()),
                operations = emptyList(),
                txChangesAfter = LedgerEntryChangesXdr(emptyList()),
                sorobanMeta = null,
                events = emptyList(),
                diagnosticEvents = listOf(diagnostic),
            ),
        ).toXdrBase64()
        return """{"status":"FAILED","latestLedger":${LEDGER + 3},"latestLedgerCloseTime":${NOW + 10},""" +
            """"ledger":$LEDGER,"createdAt":${NOW + 10},"applicationOrder":1,"resultMetaXdr":"$meta"}"""
    }

    @Test
    fun aTransactionSentByTheKitIsReadByItsHashWithItsValueAndEvents() = runTest {
        var reads = 0
        val invoker = invoker { request ->
            when (request.method) {
                // Este RPC aún no la conoce (el kit esperó el veredicto en el suyo); a la segunda, entró.
                "getTransaction" -> if (++reads == 1) notFound(closeTime = NOW + 5) else success(eventsInMeta = true)
                else -> unexpected(request)
            }
        }
        val confirmed = confirmedOf(invoker.transaction(kitHash))

        assertEquals("solo se lee: nada se simula, se firma ni se envía", listOf("getTransaction", "getTransaction"), methods())
        assertEquals(listOf(kitHash, kitHash), polledHashes())
        assertEquals(kitHash, confirmed.txHash)
        assertEquals(LEDGER, confirmed.ledger)
        assertEquals(RETURNED.toXdrBase64(), confirmed.value.returnValue.toXdrBase64())
        assertEquals(listOf(expectedEvent), confirmed.value.events.map(::xdrOf))
    }

    @Test
    fun aTransactionTheRpcDoesNotKnowIsPendingAfterAFewReads() = runTest {
        val invoker = invoker { request -> if (request.method == "getTransaction") notFound(closeTime = NOW + 5) else unexpected(request) }

        assertEquals(ChainResult.Ok(TxOutcome.Pending(kitHash)), invoker.transaction(kitHash))
        assertEquals(SorobanContractInvoker.READ_POLLS, polledHashes().size)
    }

    @Test
    fun aFailedTransactionGivesTheErrorOfItsContract() = runTest {
        val invoker = invoker { request -> if (request.method == "getTransaction") failed() else unexpected(request) }
        val failure = failureOf(invoker.transaction(kitHash))

        assertTrue("$failure", failure is ChainFailure.Contract && failure.contractId == POOL && failure.number == 104L)
        assertEquals(listOf(kitHash), polledHashes())
    }

    @Test
    fun aReadWithoutAnAnswerOrWithAnRpcErrorIsANetworkFailure() = runTest {
        val silent = invoker { request -> if (request.method == "getTransaction") throw IOException("connection reset") else unexpected(request) }
        val noAnswer = failureOf(silent.transaction(kitHash))
        assertTrue("$noAnswer", noAnswer is ChainFailure.Network)

        requests.clear()
        val refusing = invoker { request -> if (request.method == "getTransaction") throw RpcError(-32602, "invalid params") else unexpected(request) }
        val rpcError = failureOf(refusing.transaction(kitHash))
        // No se sabe qué pasó con la transacción: no es un rechazo, que diría que no se pagó.
        assertTrue("$rpcError", rpcError is ChainFailure.Network)
        assertEquals(listOf(kitHash), polledHashes())
    }

    @Test
    fun aHashWithAnotherShapeIsMalformedAndReachesNoOne() = runTest {
        val invoker = invoker { request -> unexpected(request) }
        for (hash in listOf("", "cd".repeat(31), "zz".repeat(32), "${kitHash}0")) {
            val failure = failureOf(invoker.transaction(hash))
            assertTrue("\"$hash\": $failure", failure is ChainFailure.Malformed)
        }
        assertTrue(requests.isEmpty())
        assertEquals(0, serversCreated)
    }

    // ── Último ledger y entradas guardadas (pocket) ─────────────────────────────────────────

    @Test
    fun theLatestLedgerIsTheOneTheRpcGives() = runTest {
        val invoker = invoker { request -> if (request.method == "getLatestLedger") latestLedger() else unexpected(request) }
        assertEquals(ChainResult.Ok(LATEST), invoker.latestLedger())

        val silent = invoker { throw IOException("connection reset") }
        assertTrue(failureOf(silent.latestLedger()) is ChainFailure.Network)
    }

    /** El registro de un bolsillo, de los vectores de `pocket`: la clave que se pide y el valor que se devuelve. */
    @Test
    fun aStoredEntryIsReadByItsKeyWithoutATransaction() = runTest {
        val record = PocketFixtures.contract.obj("record")
        val key = scVal(record.getValue("key").str())
        val value = scVal(record.getValue("value").str())
        val pocket = SCAddressXdr.ContractId(ContractIDXdr(HashXdr(StrKey.decodeContract(PocketFixtures.POCKET))))
        val stored = LedgerEntryDataXdr.ContractData(
            ContractDataEntryXdr(ExtensionPointXdr.Void, pocket, key, ContractDataDurabilityXdr.PERSISTENT, value),
        ).toXdrBase64()
        val asked = LedgerKeyXdr.ContractData(LedgerKeyContractDataXdr(pocket, key, ContractDataDurabilityXdr.PERSISTENT)).toXdrBase64()
        val invoker = invoker { request ->
            if (request.method != "getLedgerEntries") unexpected(request)
            """{"entries":[{"key":"$asked","xdr":"$stored","lastModifiedLedgerSeq":900}],"latestLedger":$LATEST}"""
        }

        val read = (invoker.entry(PocketFixtures.POCKET, key) as ChainResult.Ok).value
        assertEquals(value.toXdrBase64(), read.value?.toXdrBase64())
        assertEquals(LATEST, read.ledger)
        assertEquals(listOf("getLedgerEntries"), methods())
        assertEquals(listOf(asked), requests.single().params!!.getValue("keys").jsonArray.map { it.jsonPrimitive.content })
    }

    @Test
    fun anEntryThatIsNotThereIsNullAndASilentRpcIsAFailure() = runTest {
        val key = Scv.toSymbol("Pocket")
        val empty = invoker { """{"entries":[],"latestLedger":$LATEST}""" }
        assertEquals(ChainResult.Ok(AtLedger(null, LATEST)), empty.entry(PocketFixtures.POCKET, key))

        val silent = invoker { throw IOException("connection reset") }
        assertTrue(failureOf(silent.entry(PocketFixtures.POCKET, key)) is ChainFailure.Network)
        val withoutDeployment = invoker(DeploymentsV2Source { RaizResult.Error(RaizErrorCode.NOT_FOUND, "sin despliegue") }) { unexpected(it) }
        assertTrue(failureOf(withoutDeployment.entry(PocketFixtures.POCKET, key)) is ChainFailure.Config)
        assertTrue(failureOf(withoutDeployment.latestLedger()) is ChainFailure.Config)
    }

    // ── Eventos ─────────────────────────────────────────────────────────────────────────────

    private fun health(): String = """{"status":"healthy","latestLedger":$LATEST,"oldestLedger":100,"ledgerRetentionWindow":900}"""

    /** Un cursor de `getEvents`: el TOID lleva el ledger en sus 32 bits altos. */
    private fun cursorAt(ledger: Long): String = (ledger shl 32).toString().padStart(19, '0') + "-0000000000"

    private fun eventInfo(ledger: Long): String =
        """{"type":"contract","ledger":$ledger,"ledgerClosedAt":"2026-12-09T00:00:00Z","contractId":"$POOL",""" +
            """"id":"${cursorAt(ledger)}","operationIndex":0,"transactionIndex":1,"txHash":"${"cd".repeat(32)}",""" +
            """"topic":[${paymentTopics.joinToString(",") { "\"$it\"" }}],"value":"$paymentData","inSuccessfulContractCall":true}"""

    private fun eventsPage(cursor: String, vararg ledgers: Long): String =
        """{"events":[${ledgers.joinToString(",") { eventInfo(it) }}],"cursor":"$cursor","latestLedger":$LATEST,"oldestLedger":100}"""

    private fun cursorOf(request: Request): String? =
        (request.params?.get("pagination") as? JsonObject)?.get("cursor")?.jsonPrimitive?.contentOrNull

    private val paymentQuery = EventQuery(POOL, listOf(Scv.toSymbol("payment_v2"), null, null))

    @Test
    fun theEventSweepFollowsTheCursorUntilItRepeats() = runTest {
        val invoker = invoker { request ->
            when (request.method) {
                "getHealth" -> health()
                "getEvents" -> when (cursorOf(request)) {
                    null -> eventsPage(cursorAt(500), 350)
                    cursorAt(500) -> eventsPage(cursorAt(900), 600)
                    // Al llegar al final, el RPC repite el cursor en vez de no devolverlo.
                    cursorAt(900) -> eventsPage(cursorAt(900))
                    else -> unexpected(request)
                }
                else -> unexpected(request)
            }
        }
        val result = invoker.events(paymentQuery)
        val sweep = valueOf(result)

        assertEquals(listOf(350L, 600L), sweep.events.map { it.ledger })
        assertEquals(listOf(expectedEvent, expectedEvent), sweep.events.map { xdrOf(it.value) })
        assertEquals(listOf("cd".repeat(32), "cd".repeat(32)), sweep.events.map { it.txHash })
        assertEquals(LATEST, sweep.latestLedger)
        assertTrue("empezó en el inicio de la retención: está completo", sweep.complete)
        val pages = requests.filter { it.method == "getEvents" }
        assertEquals("se para cuando el cursor se repite", 3, pages.size)
        // La primera página, desde el ledger más viejo del RPC más el margen; las demás, por cursor.
        assertEquals(100L + SorobanContractInvoker.EVENTS_RETENTION_MARGIN, pages[0].params!!.getValue("startLedger").jsonPrimitive.long)
        assertTrue(pages.drop(1).all { "startLedger" !in it.params!! })
        val filter = pages[0].params!!.getValue("filters").jsonArray.single().jsonObject
        assertEquals(listOf(POOL), filter.getValue("contractIds").jsonArray.map { it.jsonPrimitive.content })
        assertEquals(
            listOf(listOf(Scv.toSymbol("payment_v2").toXdrBase64(), "*", "*")),
            filter.getValue("topics").jsonArray.map { topics -> topics.jsonArray.map { it.jsonPrimitive.content } },
        )
    }

    @Test
    fun aRetentionErrorRetriesWithTheShortWindowAndTheSweepIsIncomplete() = runTest {
        val invoker = invoker { request ->
            when (request.method) {
                "getHealth" -> health()
                "getEvents" -> when (request.params?.get("startLedger")?.jsonPrimitive?.longOrNull) {
                    // Entre getHealth y getEvents el RPC soltó ledgers viejos: el 300 ya no está.
                    300L -> throw RpcError(-32600, "startLedger must be between the oldest ledger: 350 and the latest ledger: $LATEST for this rpc instance.")
                    LATEST - SorobanContractInvoker.EVENTS_LOOKBACK_FALLBACK -> eventsPage(cursorAt(LATEST), 450)
                    else -> unexpected(request)
                }
                else -> unexpected(request)
            }
        }
        val sweep = valueOf(invoker.events(paymentQuery))

        assertEquals(listOf(450L), sweep.events.map { it.ledger })
        assertFalse("empezó después de lo pedido: puede faltar algo", sweep.complete)
        assertEquals(listOf("getHealth", "getEvents", "getEvents"), methods())
    }

    @Test
    fun anotherRpcErrorIsAFailureAndNotAnEmptySweep() = runTest {
        val invoker = invoker { request ->
            when (request.method) {
                "getHealth" -> health()
                "getEvents" -> throw RpcError(-32602, "invalid filter")
                else -> unexpected(request)
            }
        }
        val failure = failureOf(invoker.events(paymentQuery))

        assertTrue("$failure", failure is ChainFailure.Rejected)
        assertEquals(1, methods().count { it == "getEvents" })
    }

    // ── Con el cliente HTTP de la app ───────────────────────────────────────────────────────

    /** Lo que lanza el SDK, con su cliente de verdad, al preguntar una vez a [url]. */
    private fun failureOfTheRealClient(url: String): Throwable =
        checkNotNull(runBlocking { runCatching { SorobanServer(url).getLatestLedger() } }.exceptionOrNull())

    /**
     * [TM-PKT-207] Sin internet no se resuelve ningún nombre, y Ktor lanza entonces una excepción sin mensaje que no dice nada de la
     * red. Si no se reconoce, la app habla de datos ilegibles y no ofrece pagar sin señal. `.invalid` no existe nunca (RFC 6761).
     */
    @Test
    fun withoutDnsItIsANetworkFailure() {
        val failure = failureOfTheRealClient("https://rpc.invalid")
        assertTrue("$failure", SorobanContractInvoker.isTransient(failure))
    }

    @Test
    fun aConnectionCutHalfwayIsANetworkFailure() {
        ServerSocket(0).use { server ->
            thread(isDaemon = true) { runCatching { while (true) server.accept().close() } }
            val failure = failureOfTheRealClient("http://127.0.0.1:${server.localPort}")
            assertTrue("$failure", SorobanContractInvoker.isTransient(failure))
        }
    }

    /** Lo dice el contrato, aunque llegue envuelto en un fallo de la conexión. */
    @Test
    fun aContractErrorIsNeverANetworkFailure() {
        assertFalse(SorobanContractInvoker.isTransient(IOException("HostError: Error(Contract, #608)")))
    }

    private companion object {
        /** Hora de la red (`closeTime` del último ledger), en segundos. */
        const val NOW = 1_765_000_000L

        /** Secuencia de la cuenta que firma antes de la transacción. */
        const val SEQUENCE = 41L
        const val LATEST = 1_000L

        /** El ledger en el que entra la transacción. */
        const val LEDGER = 1_002L

        /** El valor que devuelve el contrato: un aporte de 840 000 stroops. */
        val RETURNED: SCValXdr = Scv.toInt128(BigInteger.fromLong(840_000L))
    }
}
