package com.raiz.app.data.stellar

import com.raiz.app.data.chain.ChainFailure
import com.raiz.app.data.chain.ContractCall
import com.raiz.app.data.chain.FakeContractInvoker
import com.raiz.app.data.chain.FakeSmartAccountCaller
import com.raiz.app.data.chain.PaymentVectors
import com.raiz.app.data.chain.PaymentVectors.replacing
import com.raiz.app.data.chain.PocketClient
import com.raiz.app.data.chain.PoolClient
import com.raiz.app.data.chain.ScWrite
import com.raiz.app.data.chain.SmartAccountCaller
import com.raiz.app.data.chain.SmartAccountSubmission
import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.chain.V2Fixtures.arr
import com.raiz.app.data.chain.V2Fixtures.scVal
import com.raiz.app.data.chain.accountEntryXdr
import com.raiz.app.data.chain.sorobanDataXdr
import com.raiz.app.data.pocket.PocketFixtures
import com.raiz.app.data.pocket.PocketFixtures.text
import com.soneso.stellar.sdk.Address
import com.soneso.stellar.sdk.InvokeHostFunctionOperation
import com.soneso.stellar.sdk.Network
import com.soneso.stellar.sdk.Transaction
import com.soneso.stellar.sdk.scval.Scv
import com.soneso.stellar.sdk.smartaccount.oz.AllowCredential
import com.soneso.stellar.sdk.smartaccount.oz.InMemoryStorageAdapter
import com.soneso.stellar.sdk.smartaccount.oz.OZSmartAccountConfig
import com.soneso.stellar.sdk.smartaccount.oz.OZSmartAccountKit
import com.soneso.stellar.sdk.smartaccount.oz.WebAuthnAuthenticationResult
import com.soneso.stellar.sdk.smartaccount.oz.WebAuthnProvider
import com.soneso.stellar.sdk.smartaccount.oz.WebAuthnRegistrationResult
import com.soneso.stellar.sdk.xdr.HostFunctionXdr
import com.soneso.stellar.sdk.xdr.Int64Xdr
import com.soneso.stellar.sdk.xdr.InvokeContractArgsXdr
import com.soneso.stellar.sdk.xdr.SCSymbolXdr
import com.soneso.stellar.sdk.xdr.SCValXdr
import com.soneso.stellar.sdk.xdr.SorobanAddressCredentialsXdr
import com.soneso.stellar.sdk.xdr.SorobanAuthorizationEntryXdr
import com.soneso.stellar.sdk.xdr.SorobanAuthorizedFunctionXdr
import com.soneso.stellar.sdk.xdr.SorobanAuthorizedInvocationXdr
import com.soneso.stellar.sdk.xdr.SorobanCredentialsXdr
import com.soneso.stellar.sdk.xdr.Uint32Xdr
import com.soneso.stellar.sdk.xdr.fromXdrBase64
import com.soneso.stellar.sdk.xdr.toXdrBase64
import java.util.Base64
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Un pago con passkey y la biblioteca de verdad: qué firma, qué se niega a firmar y qué se dice de lo que pasó. La passkey,
 * el RPC, la cuenta y quien envía la transacción son de mentira y están en este ordenador.
 */
class KitSmartAccountCallerTest {
    private val case = PaymentVectors.case("contribution-on")

    /** Lo que autoriza ese pago, como lo grabó el contrato. */
    private val agreed = PaymentVectors.authorization(case)

    /** Lo que la red le pide autorizar a la cuenta, y los números de las reglas que esta tiene. */
    private var asked = listOf(agreed)
    private var rules = listOf(0u)

    /** Las autorizaciones de cada transacción que salió. */
    private val sent = mutableListOf<List<SorobanAuthorizationEntryXdr>>()

    /** Las peticiones que se han contestado, y a partir de cuántas se corta la red. */
    private var answered = 0
    private var cutAfter = Int.MAX_VALUE

    private val network = LocalServer { path, body ->
        if (answered == cutAfter) null else (if (path == "/rpc") LocalServer.rpc(body, ::answer) else relayed(body)).also { answered++ }
    }
    private val passkey = CountingPasskey()

    private val kit = OZSmartAccountKit.create(
        OZSmartAccountConfig.Builder(
            rpcUrl = "${network.url}/rpc",
            networkPassphrase = V2Fixtures.deployments.networkPassphrase,
            accountWasmHash = "00".repeat(32),
            webauthnVerifierAddress = VERIFIER,
        ).relayerUrl(network.url).indexerUrl(network.url).webauthnProvider(passkey).storage(InMemoryStorageAdapter()).build(),
    )

    private val caller = KitSmartAccountCaller(V2Fixtures.PAYER, CREDENTIAL) { kit }

    @After
    fun close() = network.close()

    /** La llamada que la app le pasa a la biblioteca al hacer eso. */
    private suspend fun callOf(action: suspend (SmartAccountCaller) -> Unit): ContractCall {
        val caller = FakeSmartAccountCaller(V2Fixtures.PAYER) { SmartAccountSubmission.Unknown("solo hace falta la llamada") }
        action(caller)
        return caller.calls.single()
    }

    private suspend fun payment(): ContractCall =
        callOf { PoolClient(FakeContractInvoker(), V2Fixtures.source).payMerchant(it, PaymentVectors.quote(case)) }

    private fun send(call: ContractCall? = null): SmartAccountSubmission = runBlocking { caller.call(call ?: payment()) }

    private fun failureOf(outcome: SmartAccountSubmission): ChainFailure =
        (outcome as? SmartAccountSubmission.Failed)?.failure ?: throw AssertionError("se esperaba que no saliera: $outcome")

    @Test
    fun `lo que se enseño se firma una vez, con la regla de la cuenta`() {
        rules = listOf(2u)
        assertEquals(SmartAccountSubmission.Applied(TX_HASH, LEDGER), send())
        assertEquals(1, passkey.uses)
        // pay_merchant, y dentro las dos transferencias.
        assertEquals(listOf(2u, 2u, 2u), rulesOf(sent.single().single()))
    }

    @Test
    fun `si la red pide otra cosa no se pide la passkey, y no sale nada`() {
        val (price, contribution) = agreed.subInvocations
        val others = mapOf(
            "otro aporte" to agreed.replacing(ScWrite.i128(840_000L).toXdrBase64(), ScWrite.i128(2_100_000L)),
            "sin aporte" to PaymentVectors.authorization(PaymentVectors.case("contribution-off")),
            "otra transferencia" to agreed.copy(subInvocations = listOf(price, contribution, contribution)),
        )
        for ((what, other) in others) {
            asked = listOf(other)
            val failure = failureOf(send())
            assertTrue("$what: $failure", failure is ChainFailure.NotAsShown)
        }
        assertEquals(0, passkey.uses)
        assertEquals(emptyList<Any>(), sent)
    }

    /** [TM-PKT-277] Lo que autoriza es una transferencia a `pocket`: la que hizo el contrato al escribir sus vectores. */
    @Test
    fun `al separar dinero tampoco se firma otra cantidad ni otro destino`() {
        val open = PocketFixtures.call("open")
        val locked = open.text("returns").toLong()
        val call = runBlocking {
            callOf { PocketClient(FakeContractInvoker(), V2Fixtures.source, PocketFixtures.source).open(it, PocketFixtures.terms, locked) }
        }
        val moved = PocketFixtures.eventsOf("open").first()
        val (_, from, to) = moved.topics
        val transfer = invocation(moved.contractId, "transfer", listOf(from, to, moved.data))
        val separated = invocation(PocketFixtures.POCKET, "open", open.arr("args").map { scVal(it.jsonObject.text("xdr")) }, listOf(transfer))
        asked = listOf(separated)
        assertEquals(SmartAccountSubmission.Applied(TX_HASH, LEDGER), send(call))

        val others = mapOf(
            "un stroop más" to separated.replacing(moved.data.toXdrBase64(), ScWrite.i128(locked + 1)),
            "a otra cuenta" to separated.replacing(to.toXdrBase64(), ScWrite.address(V2Fixtures.SIGNER)),
            "otra transferencia" to separated.copy(subInvocations = listOf(transfer, transfer)),
        )
        for ((what, other) in others) {
            asked = listOf(other)
            val failure = failureOf(send(call))
            assertTrue("$what: $failure", failure is ChainFailure.NotAsShown)
        }
        assertEquals("solo el primero", 1, passkey.uses)
        assertEquals(1, sent.size)
    }

    private fun invocation(contract: String, function: String, args: List<SCValXdr>, inside: List<SorobanAuthorizedInvocationXdr> = emptyList()) =
        SorobanAuthorizedInvocationXdr(
            SorobanAuthorizedFunctionXdr.ContractFn(InvokeContractArgsXdr(Address(contract).toSCAddress(), SCSymbolXdr(function), args)),
            inside,
        )

    /** Con dos firmas, el mismo pago se podría hacer dos veces. */
    @Test
    fun `lo mismo dos veces no sale`() {
        asked = listOf(agreed, agreed)
        assertTrue(failureOf(send()) is ChainFailure.NotAsShown)
        assertEquals(emptyList<Any>(), sent)
    }

    /** La biblioteca la envía igual, y entra. Pero sin la firma de esta wallet no ha pagado ella. */
    @Test
    fun `si la red no pide la firma de la wallet, el pago no se da por hecho`() {
        asked = emptyList()
        val failure = failureOf(send())
        assertTrue("$failure", failure is ChainFailure.NotAsShown)
        assertEquals(listOf(emptyList<Any>()), sent)
        assertEquals(0, passkey.uses)
    }

    /** Decir que no se sabe si salió asusta, y aquí se sabe: la passkey no había firmado nada. */
    @Test
    fun `si la red se corta antes de firmar no se ha pagado, y se dice que fue la red`() {
        send()
        val before = passkey.answeredBefore
        assertTrue("$before", before > 5)
        for (n in 0 until before) {
            answered = 0
            cutAfter = n
            val failure = failureOf(send())
            assertTrue("tras $n respuestas: $failure", failure is ChainFailure.Network)
        }
        assertEquals("solo el primero", 1, passkey.uses)
        assertEquals(1, sent.size)
    }

    @Test
    fun `si la red se corta despues de firmar no se sabe si salio`() {
        send()
        answered = 0
        cutAfter = passkey.answeredBefore + 1
        assertTrue(send() is SmartAccountSubmission.Unknown)
        assertEquals(2, passkey.uses)
    }

    @Test
    fun `con varias reglas no se sabe cual vale, y no se firma`() {
        rules = listOf(0u, 1u)
        val failure = failureOf(send())
        assertTrue("$failure", failure is ChainFailure.Host && failure.type == "Auth")
        assertEquals(0, passkey.uses)
    }

    /** Un voto, por ejemplo. La regla la elige la biblioteca, y es la misma. */
    @Test
    fun `lo que no enseña ninguna cifra se firma como siempre`() {
        rules = listOf(2u)
        asked = listOf(PaymentVectors.authorization(PaymentVectors.case("contribution-off")))
        assertEquals(SmartAccountSubmission.Applied(TX_HASH, LEDGER), send(runBlocking { payment() }.copy(shown = null)))
        assertEquals(1, passkey.uses)
        assertEquals(listOf(2u, 2u), rulesOf(sent.single().single()))
    }

    /** [TM-PKT-258] Recuperar lo que sobra de un bolsillo no pide permiso a nadie. Si la red pide el de la wallet, ese contrato ya es otro. */
    @Test
    fun `lo que puede mandar cualquiera sale sin la passkey, y si la piden no sale`() {
        val call = runBlocking { payment() }.copy(shown = null, byAnyone = true)
        asked = emptyList()
        assertEquals(SmartAccountSubmission.Applied(TX_HASH, LEDGER), send(call))
        assertEquals(listOf(emptyList<Any>()), sent)

        asked = listOf(agreed)
        val failure = failureOf(send(call))
        assertTrue("$failure", failure is ChainFailure.Host && failure.type == "Auth")
        assertEquals("solo salió el primero", 1, sent.size)
        assertEquals(0, passkey.uses)
    }

    /** Sin firma que pedir, la biblioteca no avisa de cuándo la envía: puede haber salido. */
    @Test
    fun `si la red se corta con algo que puede mandar cualquiera, no se dice que no salio`() {
        val call = runBlocking { payment() }.copy(shown = null, byAnyone = true)
        asked = emptyList()
        send(call)
        // La última respuesta es la que dice que ya entró. Se corta justo antes.
        cutAfter = answered - 1
        answered = 0
        assertTrue(send(call) is SmartAccountSubmission.Unknown)
        assertEquals("y había salido", 2, sent.size)
    }

    @Test
    fun `si la biblioteca no llega a arrancar no se ha pagado`() {
        val broken = KitSmartAccountCaller(V2Fixtures.PAYER, CREDENTIAL) { throw IllegalStateException("no arranca") }
        failureOf(runBlocking { broken.call(payment()) })
        assertEquals(0, answered)
    }

    // ── La red de mentira ───────────────────────────────────────────────────────────────────

    private fun answer(method: String, params: JsonObject?): String = when (method) {
        "getLedgerEntries" -> entry(params!!.getValue("keys").jsonArray.single().jsonPrimitive.content)
        "getLatestLedger" -> """{"id":"${"ab".repeat(32)}","protocolVersion":23,"sequence":1000}"""
        "getTransaction" -> """{"status":"SUCCESS","latestLedger":$LEDGER,"ledger":$LEDGER}"""
        "simulateTransaction" -> simulation(params!!.getValue("transaction").jsonPrimitive.content)
        else -> throw AssertionError("petición inesperada: $method")
    }

    /** Una cuenta (la clave empieza por cero) o el contrato de la wallet, del que solo importa que está. */
    private fun entry(key: String): String {
        val isAccount = Base64.getDecoder().decode(key).take(4).all { it == 0.toByte() }
        val value = if (isAccount) accountEntryXdr(V2Fixtures.SIGNER, sequence = 41L) else "AAAA"
        return """{"entries":[{"key":"$key","xdr":"$value","lastModifiedLedgerSeq":1,"liveUntilLedgerSeq":5000}],"latestLedger":1000}"""
    }

    private fun simulation(envelope: String): String {
        val transaction = Transaction.fromEnvelopeXdr(envelope, Network(V2Fixtures.deployments.networkPassphrase)) as Transaction
        val operation = transaction.operations.single() as InvokeHostFunctionOperation
        val call = (operation.hostFunction as HostFunctionXdr.InvokeContract).value
        return when (call.functionName.value) {
            "get_context_rules_count" -> returning(Scv.toUint32(rules.size.toUInt()))
            "get_context_rule" -> Scv.fromUint32(call.args.single()).let { if (it in rules) returning(rule(it)) else failing("no hay esa regla") }
            else -> returning(PaymentVectors.returnedXdr(case), asked)
        }
    }

    /** Quien envía las transacciones: la da por enviada. */
    private fun relayed(body: String): String {
        val auth = Json.parseToJsonElement(body).jsonObject.getValue("auth").jsonArray
        sent += auth.map { SorobanAuthorizationEntryXdr.fromXdrBase64(it.jsonPrimitive.content) }
        return """{"success":true,"hash":"$TX_HASH"}"""
    }

    private fun failing(why: String) = """{"error":"$why","latestLedger":1000}"""

    private fun returning(value: SCValXdr, asked: List<SorobanAuthorizedInvocationXdr> = emptyList()): String {
        val auth = asked.mapIndexed { i, invocation ->
            val credentials = SorobanAddressCredentialsXdr(Address(V2Fixtures.PAYER).toSCAddress(), Int64Xdr(i + 1L), Uint32Xdr(0u), Scv.toVoid())
            "\"${SorobanAuthorizationEntryXdr(SorobanCredentialsXdr.Address(credentials), invocation).toXdrBase64()}\""
        }
        val results = """[{"auth":[${auth.joinToString(",")}],"xdr":"${value.toXdrBase64()}"}]"""
        return """{"transactionData":"${sorobanDataXdr()}","minResourceFee":10000,"results":$results,"latestLedger":1000}"""
    }

    /** Una regla de la cuenta como la que pone la biblioteca al crearla: vale para todo, y firma la passkey. */
    private fun rule(id: UInt): SCValXdr {
        val signer = Scv.toVec(listOf(Scv.toSymbol("External"), ScWrite.address(VERIFIER), Scv.toBytes(PUBLIC_KEY + CREDENTIAL_BYTES)))
        return Scv.toMap(
            linkedMapOf(
                Scv.toSymbol("context_type") to Scv.toVec(listOf(Scv.toSymbol("Default"))),
                Scv.toSymbol("id") to Scv.toUint32(id),
                Scv.toSymbol("name") to Scv.toString("default"),
                Scv.toSymbol("policies") to Scv.toVec(emptyList()),
                Scv.toSymbol("policy_ids") to Scv.toVec(emptyList()),
                Scv.toSymbol("signer_ids") to Scv.toVec(listOf(Scv.toUint32(0u))),
                Scv.toSymbol("signers") to Scv.toVec(listOf(signer)),
                Scv.toSymbol("valid_until") to Scv.toVoid(),
            ),
        )
    }

    /** Las reglas que quedaron en la firma. */
    private fun rulesOf(entry: SorobanAuthorizationEntryXdr): List<UInt> {
        val signature = (entry.credentials as SorobanCredentialsXdr.Address).value.signature
        val ids = Scv.fromMap(signature).entries.single { Scv.fromSymbol(it.key) == "context_rule_ids" }.value
        return Scv.fromVec(ids).map { Scv.fromUint32(it) }
    }

    /** La passkey: firma lo que le pidan, y cuenta cuántas veces y tras cuántas respuestas de la red. */
    private inner class CountingPasskey : WebAuthnProvider {
        var uses = 0
        var answeredBefore = 0

        override suspend fun register(challenge: ByteArray, userId: ByteArray, userName: String): WebAuthnRegistrationResult =
            throw AssertionError("aquí no se crea ninguna passkey")

        override suspend fun authenticate(challenge: ByteArray, allowCredentials: List<AllowCredential>?): WebAuthnAuthenticationResult {
            uses++
            answeredBefore = answered
            return WebAuthnAuthenticationResult(CREDENTIAL_BYTES, ByteArray(37), "{}".toByteArray(), SIGNATURE)
        }
    }

    private companion object {
        const val LEDGER = 1_001L
        val TX_HASH = "cd".repeat(32)
        val VERIFIER = V2Fixtures.POOL
        val CREDENTIAL_BYTES = ByteArray(32) { 5 }
        val CREDENTIAL: String = Base64.getUrlEncoder().withoutPadding().encodeToString(CREDENTIAL_BYTES)
        val PUBLIC_KEY = byteArrayOf(4) + ByteArray(64) { 6 }

        /** Una firma ECDSA en DER: r = 1, s = 1. La biblioteca lee su forma, no comprueba la firma. */
        val SIGNATURE = byteArrayOf(0x30, 6, 2, 1, 1, 2, 1, 1)
    }
}
