package com.raiz.app.privacy

import com.ionspin.kotlin.bignum.integer.BigInteger
import com.raiz.app.data.chain.CallArg
import com.raiz.app.data.chain.ContractCall
import com.raiz.app.data.chain.EventQuery
import com.raiz.app.data.chain.FakeSigner
import com.raiz.app.data.chain.PoolClient
import com.raiz.app.data.chain.SorobanContractInvoker
import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.chain.V2Fixtures.MERCHANT
import com.raiz.app.data.chain.V2Fixtures.POOL
import com.raiz.app.data.chain.V2Fixtures.SIGNER
import com.raiz.app.data.chain.V2Fixtures.TERRITORY
import com.raiz.app.data.chain.hexToBytes
import com.raiz.app.data.consent.ConsentFiles
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.model.v2.GeoPointE3
import com.raiz.app.data.pocket.Envelope
import com.raiz.app.data.pocket.PocketRef
import com.raiz.app.data.relayer.RelayerClient
import com.raiz.app.data.relayer.relayerHttpConfig
import com.raiz.app.ui.become_merchant.RegistrationHarness
import com.soneso.stellar.sdk.Address
import com.soneso.stellar.sdk.InvokeHostFunctionOperation
import com.soneso.stellar.sdk.KeyPair
import com.soneso.stellar.sdk.MemoNone
import com.soneso.stellar.sdk.Network
import com.soneso.stellar.sdk.StrKey
import com.soneso.stellar.sdk.Transaction
import com.soneso.stellar.sdk.rpc.SorobanServer
import com.soneso.stellar.sdk.scval.Scv
import com.soneso.stellar.sdk.xdr.AccountEntryExtXdr
import com.soneso.stellar.sdk.xdr.AccountEntryXdr
import com.soneso.stellar.sdk.xdr.HostFunctionXdr
import com.soneso.stellar.sdk.xdr.Int64Xdr
import com.soneso.stellar.sdk.xdr.LedgerEntryDataXdr
import com.soneso.stellar.sdk.xdr.LedgerFootprintXdr
import com.soneso.stellar.sdk.xdr.SCValXdr
import com.soneso.stellar.sdk.xdr.SequenceNumberXdr
import com.soneso.stellar.sdk.xdr.SorobanResourcesXdr
import com.soneso.stellar.sdk.xdr.SorobanTransactionDataExtXdr
import com.soneso.stellar.sdk.xdr.SorobanTransactionDataXdr
import com.soneso.stellar.sdk.xdr.String32Xdr
import com.soneso.stellar.sdk.xdr.ThresholdsXdr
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
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import java.io.File
import java.util.Base64
import java.util.Collections
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Frontera de privacidad (4), plan 9.4: la app no añade identificadores del dispositivo a ninguna
 * petición propia. Tres partes:
 *  - **relayer**: todas las rutas de `RelayerClient`, con la configuración HTTP de producción
 *    ([relayerHttpConfig]) sobre Ktor `MockEngine`. Cada cabecera tiene que estar en una lista
 *    cerrada y con un valor de la forma esperada (la `idempotency-key` es un UUID nuevo por intento),
 *    y cada cuerpo lleva las claves de su ruta con los valores que se le pasaron, y nada más. Al pedir
 *    los recibos de un bolsillo va lo único que sale del aparato: los certificados con los que Android
 *    responde de las llaves que se crearon para ese bolsillo;
 *  - **RPC**: la puerta real (`SorobanContractInvoker`) sobre `MockEngine`, en sus tres caminos: la
 *    lectura que hace el registro (`list_territories`, `get_territory`), un envío firmado y un barrido
 *    de eventos. Cada petición JSON-RPC lleva solo sus parámetros, el `id` es un UUID nuevo por
 *    petición y cada transacción, decodificada, lleva la llamada y nada más: fuente fija (la de
 *    simulación o la cuenta que firma), sin memo, una operación y ninguna firma del aparato;
 *  - **código**: ningún archivo de `src/main/java` usa una API que lea un identificador del aparato
 *    (Android ID, modelo, fabricante, número de serie, IMEI, MAC, identificador de publicidad…).
 *
 * Lo que no cubre:
 *  - las peticiones de los SDK de terceros: Mapbox (teselas, telemetría y la búsqueda de direcciones,
 *    que manda a Mapbox el texto escrito con el token de la app) y el kit de smart accounts (passkeys);
 *  - las cabeceras por defecto del cliente HTTP del SDK de Stellar (`X-Client-Name: kmp-stellar-sdk`
 *    y `X-Client-Version`), iguales en todos los teléfonos: el test del RPC usa su propio cliente;
 *  - lo que añade el motor HTTP al escribir la petición (`Host`, `Connection`, `Accept-Encoding`…),
 *    que `MockEngine` no ve, y la dirección IP, que ve cualquier servidor;
 *  - las peticiones de v1 que siguen en la app (SorobanClient, Horizon y el anchor), salvo por el
 *    barrido del código;
 *  - el sobre de un pago: su fuente y su autorización son la cuenta del pagador (no el aparato), y el
 *    sobre y los eventos del token lo hacen público (plan, línea 1229).
 */
class DeviceIdentifiersTest {

    // ── Relayer ─────────────────────────────────────────────────────────────────────────────

    private class Sent(val method: String, val path: String, val headers: Map<String, List<String>>, val body: String)

    /** Cabeceras, en minúsculas, con sus valores completos: las de la petición y las del contenido. */
    private fun capturedHeaders(request: HttpRequestData): Map<String, List<String>> {
        val headers = linkedMapOf<String, List<String>>()
        request.headers.entries().forEach { (name, values) -> headers[name.lowercase()] = values }
        request.body.headers.entries().forEach { (name, values) -> headers[name.lowercase()] = values }
        request.body.contentType?.let { headers[HttpHeaders.ContentType.lowercase()] = listOf(it.toString()) }
        request.body.contentLength?.let { headers[HttpHeaders.ContentLength.lowercase()] = listOf(it.toString()) }
        return headers
    }

    private fun checkHeaders(where: String, headers: Map<String, List<String>>, allowed: Map<String, Regex>) {
        for ((name, values) in headers) {
            val rule = allowed[name] ?: throw AssertionError("$where lleva la cabecera $name: $values")
            values.forEach { assertTrue("$where: $name = $it", rule.matches(it)) }
        }
    }

    @Test
    fun alRelayerSoloVanLasCabecerasYLosCamposDeCadaRuta() = runTest {
        val sent = Collections.synchronizedList(mutableListOf<Sent>())
        val engine = MockEngine { request ->
            sent += Sent(request.method.value, request.url.encodedPath, capturedHeaders(request), request.body.toByteArray().decodeToString())
            val body = if (request.url.encodedPath == "/v1/health") HEALTH else OK
            respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        }
        val client = RelayerClient(HttpClient(engine) { relayerHttpConfig() }, RegistrationHarness.RELAYER_URL)
        val cell = GeoPointE3(10_422, -75_548)

        client.registerMerchant(MERCHANT, TERRITORY, "Café Luna", "cafe", cell, CONSENT)
        client.registerMerchant(MERCHANT, TERRITORY, null, "cafe", cell, CONSENT)
        client.redeemInvite(INVITE_CODE, MERCHANT)
        client.faucet(MERCHANT)
        client.vaultDeposit(TERRITORY, 20_000_000L)
        client.vaultRedeem(TERRITORY, 1_234L)
        client.pocketReceipts(POCKET_ID, byteArrayOf(1, 2, 3))
        client.settleEnvelope(PocketRef("red", POOL, POCKET_ID), Envelope(3, MERCHANT, 87_000L, contribute = true), SIGNATURE)
        client.health()

        assertEquals(
            listOf(
                "/v1/register-merchant", "/v1/register-merchant", "/v1/invites/redeem", "/v1/faucet", "/v1/vault/deposit", "/v1/vault/redeem",
                "/v1/pockets/$POCKET_ID/receipts", "/v1/envelopes", "/v1/health",
            ),
            sent.map { it.path },
        )
        for (request in sent) checkHeaders("${request.method} ${request.path}", request.headers, RELAYER_HEADERS)
        // Control: las cabeceras que la app sí pone llegan aquí, así que la captura no es ciega.
        val posts = sent.filter { it.method == "POST" }
        assertTrue(posts.all { "content-type" in it.headers })
        // El canje y las dos rutas del pago sin señal no llevan idempotency-key: el relayer no la lee, y
        // repetir es mandar el mismo cuerpo.
        val repeatable = posts.filter { it.path == "/v1/invites/redeem" || it.path.startsWith("/v1/pockets/") || it.path == "/v1/envelopes" }
        assertEquals(3, repeatable.size)
        assertTrue(repeatable.none { "idempotency-key" in it.headers })
        val keyed = posts - repeatable.toSet()
        assertTrue(keyed.all { "idempotency-key" in it.headers })
        val keys = keyed.map { it.headers.getValue("idempotency-key").single() }
        assertEquals("una llave nueva por intento, no una fija del aparato", keys.size, keys.toSet().size)

        // Los cuerpos: las claves de cada ruta con lo que se le pasó, y nada más.
        val expected = listOf(
            mapOf("address" to MERCHANT, "territoryId" to TERRITORY, "name" to "Café Luna", "category" to "cafe", "latE3" to "10422", "lngE3" to "-75548", "consent" to CONSENT),
            mapOf("address" to MERCHANT, "territoryId" to TERRITORY, "category" to "cafe", "latE3" to "10422", "lngE3" to "-75548", "consent" to CONSENT),
            mapOf("code" to INVITE_CODE, "address" to MERCHANT),
            mapOf("address" to MERCHANT),
            mapOf("barrioId" to TERRITORY, "amountStroops" to "20000000"),
            mapOf("barrioId" to TERRITORY, "shares" to "1234"),
            mapOf("bundle" to "AQID"),
            mapOf(
                "contract" to POOL, "pocketId" to POCKET_ID, "keyIndex" to "3", "merchant" to MERCHANT, "amount" to "87000",
                "contribute" to "true", "signature" to SIGNATURE,
            ),
        )
        for ((request, fields) in posts.zip(expected)) {
            val body = Json.parseToJsonElement(request.body).jsonObject
            assertEquals(request.path, fields, body.mapValues { it.value.jsonPrimitive.content })
        }
        assertEquals("GET /v1/health no lleva cuerpo", "", sent.last().body)
    }

    // ── RPC ─────────────────────────────────────────────────────────────────────────────────

    private class RpcRequest(val body: JsonObject, val headers: Map<String, List<String>>) {
        val method: String get() = body.getValue("method").jsonPrimitive.content
        val params: JsonObject? get() = body["params"] as? JsonObject
    }

    private val network = Network(V2Fixtures.deployments.networkPassphrase)

    private val payment = ContractCall(
        contractId = POOL,
        function = "pay_merchant",
        args = listOf(
            CallArg("payer", Address(SIGNER).toSCVal()),
            CallArg("merchant", Address(MERCHANT).toSCVal()),
            CallArg("price", Scv.toInt128(BigInteger.fromLong(42_000_000L))),
            CallArg("contribute", Scv.toBoolean(true)),
        ),
    )

    /** Los argumentos de cada función que la prueba llama, en XDR. */
    private val expectedArgs: Map<String, List<String>> = mapOf(
        "list_territories" to emptyList(),
        "get_territory" to listOf(Scv.toBytes(TERRITORY.hexToBytes()).toXdrBase64()),
        "pay_merchant" to payment.args.map { it.value.toXdrBase64() },
    )

    private fun invokedFunction(transactionXdr: String): String {
        val tx = Transaction.fromEnvelopeXdr(transactionXdr, network)
        val op = tx.operations.single() as InvokeHostFunctionOperation
        return (op.hostFunction as HostFunctionXdr.InvokeContract).value.functionName.value
    }

    @Test
    fun alRpcSoloVaLaLlamadaDeLaApp() = runTest {
        val requests = Collections.synchronizedList(mutableListOf<RpcRequest>())
        val engine = MockEngine { request ->
            val rpc = RpcRequest(Json.parseToJsonElement(request.body.toByteArray().decodeToString()).jsonObject, capturedHeaders(request))
            requests += rpc
            val result = when (rpc.method) {
                "simulateTransaction" -> simulation(
                    when (invokedFunction(rpc.params!!.getValue("transaction").jsonPrimitive.content)) {
                        "list_territories" -> Scv.toVec(listOf(Scv.toBytes(TERRITORY.hexToBytes())))
                        "get_territory" -> RegistrationHarness.territoryData(TERRITORY, "La Candelaria")
                        else -> Scv.toInt128(BigInteger.fromLong(840_000L))
                    },
                )
                "getLedgerEntries" -> ledgerEntries()
                "getLatestLedger" -> """{"id":"${"ab".repeat(32)}","protocolVersion":23,"sequence":$LATEST,"closeTime":$NOW}"""
                "sendTransaction" -> rejected()
                "getHealth" -> """{"status":"healthy","latestLedger":$LATEST,"oldestLedger":100,"ledgerRetentionWindow":900}"""
                "getEvents" -> """{"events":[],"cursor":"${cursorAt(LATEST)}","latestLedger":$LATEST,"oldestLedger":100}"""
                else -> throw AssertionError("petición inesperada: ${rpc.method}")
            }
            respond("""{"jsonrpc":"2.0","id":"1","result":$result}""", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        }
        val http = HttpClient(engine) {
            install(ContentNegotiation) {
                json(Json { ignoreUnknownKeys = true; isLenient = true; encodeDefaults = false })
            }
        }
        val invoker = SorobanContractInvoker(V2Fixtures.source) { url -> SorobanServer(url, http) }
        val pool = PoolClient(invoker, V2Fixtures.source)

        // La lectura del registro de comercio, un envío firmado y un barrido de eventos.
        assertTrue(pool.listTerritories() is RaizResult.Success)
        assertTrue(pool.getTerritory(TERRITORY) is RaizResult.Success)
        invoker.submit(payment, FakeSigner(SIGNER), null)
        invoker.events(EventQuery(POOL, listOf(Scv.toSymbol("merchant_registered"), null, null)))

        assertEquals(
            setOf("simulateTransaction", "getLedgerEntries", "getLatestLedger", "sendTransaction", "getHealth", "getEvents"),
            requests.map { it.method }.toSet(),
        )
        val ids = requests.map { it.body.getValue("id").jsonPrimitive.content }
        assertTrue("el id es un UUID: $ids", ids.all { UUID.matches(it) })
        assertEquals("un id nuevo por petición, no uno fijo del aparato", ids.size, ids.toSet().size)
        val transactions = mutableListOf<String>()
        for (rpc in requests) {
            val where = "RPC ${rpc.method}"
            checkHeaders(where, rpc.headers, RPC_HEADERS)
            assertTrue("$where: ${rpc.body.keys}", rpc.body.keys.all { it in setOf("jsonrpc", "id", "method", "params") })
            assertEquals(where, "2.0", rpc.body.getValue("jsonrpc").jsonPrimitive.content)
            val params = rpc.params?.takeIf { it.isNotEmpty() } ?: continue
            val allowed = RPC_PARAMS[rpc.method] ?: throw AssertionError("$where no debería llevar parámetros: $params")
            assertTrue("$where: ${params.keys}", params.keys.all { it in allowed })
            params["transaction"]?.let { transactions += it.jsonPrimitive.content }
            params["keys"]?.let { keys ->
                // La única entrada que se lee es la cuenta que firma: 4 + 4 + 32 bytes con su clave.
                val key = Base64.getDecoder().decode(keys.jsonArray.single().jsonPrimitive.content)
                assertEquals(40, key.size)
                assertTrue(PrivacyProbe.contains(key, StrKey.decodeEd25519PublicKey(SIGNER)))
            }
            (params["filters"] as? JsonArray)?.forEach { filter ->
                assertEquals(listOf(POOL), filter.jsonObject.getValue("contractIds").jsonArray.map { it.jsonPrimitive.content })
            }
        }
        // Tres simulaciones (dos lecturas y la del envío) y el envío.
        assertEquals(4, transactions.size)
        for (xdr in transactions) {
            val tx = Transaction.fromEnvelopeXdr(xdr, network)
            assertTrue(tx.sourceAccount, tx.sourceAccount in setOf(SorobanContractInvoker.SIMULATION_SOURCE, SIGNER))
            assertEquals(MemoNone, tx.memo)
            assertTrue("FakeSigner no firma: el sobre no lleva firmas de nadie más", tx.signatures.isEmpty())
            val op = tx.operations.single() as InvokeHostFunctionOperation
            val invoke = (op.hostFunction as HostFunctionXdr.InvokeContract).value
            assertEquals(POOL, Address.fromSCAddress(invoke.contractAddress).getEncodedAddress())
            val function = invoke.functionName.value
            assertEquals(function, expectedArgs.getValue(function), invoke.args.map { it.toXdrBase64() })
        }
    }

    // ── Código ──────────────────────────────────────────────────────────────────────────────

    /** Las API que leen algo que identifica el aparato. `Build.VERSION` (la versión de Android) no. */
    private val deviceApis = listOf(
        Regex("""\bANDROID_ID\b"""),
        Regex("""android_id"""),
        Regex("""\bSettings\.Secure\b"""),
        Regex("""\bBuild\.(MODEL|MANUFACTURER|DEVICE|SERIAL|FINGERPRINT|BRAND|PRODUCT|HARDWARE|BOARD|ID|HOST|USER|DISPLAY|BOOTLOADER|RADIO|getSerial|getRadioVersion)\b"""),
        Regex("""\bTelephonyManager\b"""),
        Regex("""\b(getDeviceId|getImei|getMeid|getSubscriberId|getSimSerialNumber|getLine1Number)\b"""),
        Regex("""\b(AdvertisingIdClient|getAdvertisingIdInfo)\b"""),
        Regex("""\b(getMacAddress|WifiInfo|BluetoothAdapter)\b"""),
        Regex("""\bMediaDrm\b"""),
        Regex("""\b(FirebaseInstallations|FirebaseInstanceId|InstanceID)\b"""),
    )

    private fun findings(source: String): List<String> {
        val code = source.replace(Regex("""(?s)/\*.*?\*/"""), " ").replace(Regex("""//[^\n]*"""), " ")
        return deviceApis.flatMap { api -> api.findAll(code).map { it.value }.toList() }
    }

    @Test
    fun elCodigoNoLeeIdentificadoresDelAparato() {
        val root = File(ConsentFiles.repoRoot, "android/app/src/main/java")
        val files = root.walkTopDown().filter { it.isFile && it.extension in setOf("kt", "java") }.toList()
        assertTrue("se leyó el código de la app (${files.size} archivos)", files.size > 50)
        val found = files.flatMap { file -> findings(file.readText()).map { "${file.relativeTo(root)}: $it" } }
        assertEquals(emptyList<String>(), found)
    }

    @Test
    fun elBarridoVeLasApiDelAparato() {
        val snippet = """
            val id = Settings.Secure.getString(resolver, Settings.Secure.ANDROID_ID)
            client.header("x-device", Build.MODEL)
            // Build.SERIAL en un comentario no cuenta
            val sdk = Build.VERSION.SDK_INT
        """.trimIndent()
        assertEquals(listOf("ANDROID_ID", "Settings.Secure", "Settings.Secure", "Build.MODEL"), findings(snippet))
    }

    // ── Respuestas del RPC de mentira ───────────────────────────────────────────────────────

    private fun simulation(returned: SCValXdr): String {
        val data = SorobanTransactionDataXdr(
            ext = SorobanTransactionDataExtXdr.Void,
            resources = SorobanResourcesXdr(
                footprint = LedgerFootprintXdr(readOnly = emptyList(), readWrite = emptyList()),
                instructions = Uint32Xdr(1_000_000u),
                diskReadBytes = Uint32Xdr(0u),
                writeBytes = Uint32Xdr(0u),
            ),
            resourceFee = Int64Xdr(10_000L),
        ).toXdrBase64()
        return """{"transactionData":"$data","minResourceFee":10000,"results":[{"auth":[],"xdr":"${returned.toXdrBase64()}"}],"latestLedger":$LATEST}"""
    }

    private fun ledgerEntries(): String {
        val account = LedgerEntryDataXdr.Account(
            AccountEntryXdr(
                accountId = KeyPair.fromAccountId(SIGNER).getXdrAccountId(),
                balance = Int64Xdr(1_000_000_000L),
                seqNum = SequenceNumberXdr(Int64Xdr(41L)),
                numSubEntries = Uint32Xdr(0u),
                inflationDest = null,
                flags = Uint32Xdr(0u),
                homeDomain = String32Xdr(""),
                thresholds = ThresholdsXdr(byteArrayOf(1, 0, 0, 0)),
                signers = emptyList(),
                ext = AccountEntryExtXdr.Void,
            ),
        ).toXdrBase64()
        return """{"entries":[{"key":"AAAAAA==","xdr":"$account","lastModifiedLedgerSeq":900}],"latestLedger":$LATEST}"""
    }

    /** El envío rechazado (`txBAD_SEQ`): la puerta no sondea, y la prueba no necesita más. */
    private fun rejected(): String {
        val badSeq = TransactionResultXdr(
            feeCharged = Int64Xdr(100L),
            result = TransactionResultResultXdr.Void(TransactionResultCodeXdr.txBAD_SEQ),
            ext = TransactionResultExtXdr.Void,
        ).toXdrBase64()
        return """{"status":"ERROR","hash":"${"0".repeat(64)}","latestLedger":$LATEST,"latestLedgerCloseTime":$NOW,"errorResultXdr":"$badSeq"}"""
    }

    private fun cursorAt(ledger: Long): String = (ledger shl 32).toString().padStart(19, '0') + "-0000000000"

    private companion object {
        const val NOW = 1_765_000_000L
        const val LATEST = 1_000L
        val CONSENT = "5e".repeat(32)
        /** Un código de los vectores del Anexo A (`raiz-invite-v1.json`), normalizado. */
        const val INVITE_CODE = "04HMASW9NF6YY0938NKM"
        val POCKET_ID = "9c".repeat(32)
        val SIGNATURE = "1f".repeat(64)
        val OK = """{"ok":true,"txHash":"${"cd".repeat(32)}","ledger":1,"amountStroops":"200000000","method":"payment"}"""
        val HEALTH = """
            {"ok":true,"network":"testnet","protocolVersion":23,"admin":"${V2Fixtures.ADMIN}","contracts":{},
             "faucet":{"enabled":true,"amountStroops":"200000000","signerAssetStroops":"0","remainingToday":1},
             "limits":{},"vaultEndpoints":true,"version":"0.5.0","uptimeSeconds":1}
        """.trimIndent()

        val UUID = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

        /** Lo que la app puede mandar al relayer: idempotencia y negociación de contenido. */
        val RELAYER_HEADERS = mapOf(
            "idempotency-key" to Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}"),
            "content-type" to Regex("application/json(; ?charset=utf-8)?", RegexOption.IGNORE_CASE),
            "content-length" to Regex("\\d+"),
            "accept" to Regex("application/json|\\*/\\*"),
            "accept-charset" to Regex("utf-8", RegexOption.IGNORE_CASE),
            "user-agent" to Regex("Ktor client"),
        )

        /** Lo que llega al RPC desde las llamadas del SDK (el cliente es el del test). */
        val RPC_HEADERS = RELAYER_HEADERS - "idempotency-key"

        /** Los parámetros JSON-RPC de cada método. */
        val RPC_PARAMS = mapOf(
            "simulateTransaction" to setOf("transaction", "resourceConfig", "authMode"),
            "sendTransaction" to setOf("transaction"),
            "getLedgerEntries" to setOf("keys"),
            "getTransaction" to setOf("hash"),
            "getEvents" to setOf("startLedger", "endLedger", "filters", "pagination"),
        )
    }
}
