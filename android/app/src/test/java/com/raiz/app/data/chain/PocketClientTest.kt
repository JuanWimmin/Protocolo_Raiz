package com.raiz.app.data.chain

import com.raiz.app.data.chain.FakeContractInvoker.Companion.LEDGER
import com.raiz.app.data.chain.FakeContractInvoker.Companion.TX_HASH
import com.raiz.app.data.chain.V2Fixtures.ExportedFunction
import com.raiz.app.data.chain.V2Fixtures.PAYER
import com.raiz.app.data.chain.V2Fixtures.POOL
import com.raiz.app.data.chain.V2Fixtures.SIGNER
import com.raiz.app.data.chain.V2Fixtures.arr
import com.raiz.app.data.chain.V2Fixtures.obj
import com.raiz.app.data.chain.V2Fixtures.scVal
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.pocket.PocketDeploymentSource
import com.raiz.app.data.pocket.PocketFixtures
import com.raiz.app.data.pocket.PocketFixtures.POCKET
import com.raiz.app.data.pocket.PocketFixtures.POCKET_ID
import com.raiz.app.data.pocket.PocketFixtures.eventsOf
import com.raiz.app.data.pocket.PocketFixtures.statusAfter
import com.raiz.app.data.pocket.PocketFixtures.terms
import com.raiz.app.data.pocket.PocketFixtures.text
import com.raiz.app.data.stellar.TxJournal
import com.soneso.stellar.sdk.scval.Scv
import com.soneso.stellar.sdk.xdr.SCValXdr
import com.soneso.stellar.sdk.xdr.toXdrBase64
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** El cliente del contrato `pocket` contra `contract-v1.json`, que escribió el propio contrato, y contra su interfaz. */
class PocketClientTest {
    private val fake = FakeContractInvoker()
    private val client = PocketClient(fake, V2Fixtures.source, PocketFixtures.source)

    /** Quien abre en los vectores es una wallet passkey. */
    private val kit = FakeSmartAccountCaller(PAYER)
    private val signer = FakeSigner(SIGNER)

    /** El sobre que se cobra en los vectores. */
    private val vector = PocketFixtures.valid("account_with_contribution")
    private val envelope = PocketFixtures.envelopeOf(vector)
    private val digest = vector.text("digest")
    /** Lo que separa la apertura de los vectores: cinco pagos de 26 USDC, con su aporte. */
    private val LOCKED = 1_326_000_000L
    private val redemption = Redemption(envelope.merchant, envelope.keyIndex, envelope.amount, contribution = 2_500_000L, digest = digest)

    private suspend fun redeem() = client.redeem(signer, POCKET_ID, envelope, vector.text("signature"))

    /** Una llamada de los vectores, escrita como la escribe [asXdr]. */
    private fun recorded(function: String): String {
        val args = PocketFixtures.call(function).arr("args").map { it.jsonObject }
        return "$POCKET.$function(" + args.joinToString { "${it.text("name")}=${it.text("xdr")}" } + ")"
    }

    private fun returned(function: String): SCValXdr = ScWrite.i128(PocketFixtures.call(function).text("returns").toLong())

    private fun moved(payer: String) = listOf(TokenTransfer(V2Fixtures.ASSET, payer, POCKET, LOCKED))

    private fun <T> confirmed(value: T) = TxOutcome.Confirmed(value, TX_HASH, LEDGER)

    private fun codeOf(result: RaizResult<*>): RaizErrorCode? = (result as? RaizResult.Error)?.code

    // ── Lo que se manda ─────────────────────────────────────────────────────────────────────

    /** [TM-PKT-31] */
    @Test
    fun `open, redeem y refund salen byte a byte como contract-v1`() = runTest {
        fake.transactionConfirms(returned("open"), eventsOf("open"))
        assertEquals(RaizResult.Success(PocketOpening.Sent(confirmed(1_326_000_000L))), client.open(kit, terms, LOCKED))
        assertEquals(recorded("open"), kit.calls.single().asXdr())
        assertEquals(moved(PAYER), kit.calls.single().shown)

        fake.submitConfirms("redeem", returned("redeem"), eventsOf("redeem"))
        assertEquals(RaizResult.Success(confirmed(redemption)), redeem())
        assertEquals(recorded("redeem"), fake.calls.last().asXdr())

        fake.submitConfirms("refund", returned("refund"), eventsOf("refund"))
        assertEquals(RaizResult.Success(confirmed(1_198_500_000L)), client.refund(signer, POCKET_ID))
        assertEquals(recorded("refund"), fake.calls.last().asXdr())
    }

    @Test
    fun `con semilla y con passkey se manda lo mismo, y paga quien firma`() = runTest {
        fake.submitConfirms("open", returned("open"))
        client.open(signer, terms, LOCKED)
        assertEquals("y lo único que sale de su cuenta es lo que se enseñó", moved(SIGNER), fake.calls.single().shown)
        val payer = "payer=" + ScWrite.address(SIGNER).toXdrBase64()
        assertEquals(recorded("open").replace("payer=" + ScWrite.address(PAYER).toXdrBase64(), payer), fake.calls.single().asXdr())

        fake.transactionConfirms(returned("refund"))
        assertEquals(RaizResult.Success(confirmed(1_198_500_000L)), client.refund(kit, POCKET_ID))
        assertEquals(recorded("refund"), kit.calls.single().asXdr())
    }

    /** [TM-PKT-259] Al separar dinero se comprueba la cifra. A cobrar y a recuperarlo el contrato no le pide permiso a nadie. */
    @Test
    fun `para cobrar y para recuperar el dinero no se autoriza nada, ni con semilla ni con passkey`() = runTest {
        fake.submitConfirms("open", returned("open"), eventsOf("open"))
        client.open(signer, terms, LOCKED)
        assertEquals(false to moved(SIGNER), fake.calls.last().run { byAnyone to shown })

        fake.submitConfirms("redeem", returned("redeem"), eventsOf("redeem"))
        redeem()
        fake.submitConfirms("refund", returned("refund"), eventsOf("refund"))
        client.refund(signer, POCKET_ID)
        fake.transactionConfirms(returned("refund"))
        client.refund(kit, POCKET_ID)
        val sent = fake.calls.takeLast(2) + kit.calls
        assertEquals(listOf("redeem", "refund", "refund"), sent.map { it.function })
        assertTrue(sent.all { it.byAnyone })
    }

    @Test
    fun `lo que se bloquearia se pregunta con la misma llamada, sin enviarla`() = runTest {
        fake.simulateReturns("open", returned("open"))
        assertEquals(RaizResult.Success(1_326_000_000L), client.quoteOpen(PAYER, terms))
        assertEquals(recorded("open"), (fake.records.single() as FakeContractInvoker.Simulated).call.asXdr())
    }

    @Test
    fun `si un sobre se cobraria se pregunta con la misma llamada, sin enviarla`() = runTest {
        suspend fun quote() = client.quoteRedeem(POCKET_ID, envelope, vector.text("signature"))
        fake.simulateReturns("redeem", returned("redeem"))
        assertEquals("el aporte", RaizResult.Success(redemption.contribution), quote())
        assertEquals(recorded("redeem"), (fake.records.single() as FakeContractInvoker.Simulated).call.asXdr())
        fake.simulateFails("redeem", 608, POCKET)
        assertEquals(RaizErrorCode.ENVELOPE_USED, codeOf(quote()))
    }

    @Test
    fun `cada funcion, struct, enum y evento es el que exporta el contrato`() {
        val exported = V2Fixtures.exported("pocket")
        for (spec in PocketClient.FUNCTIONS) {
            assertEquals(ExportedFunction(spec.name, spec.inputs, spec.output, spec.fallible), exported.functions[spec.name])
        }
        // `upgrade` es del admin, que firma fuera de la app, y `version` no lo usa nada.
        assertEquals(setOf("__constructor", "upgrade", "version"), exported.functions.keys - PocketClient.FUNCTIONS.map { it.name }.toSet())
        for (spec in PocketClient.STRUCTS) assertEquals(spec.name, exported.structs[spec.name]?.toSet(), spec.fields.toSet())
        for (spec in PocketClient.UNIONS) {
            assertEquals(spec.name, exported.unions[spec.name], spec.cases)
            assertEquals(spec.name, exported.unionData[spec.name], spec.data)
        }
        val redeemed = PocketClient.POCKET_REDEEMED
        val event = exported.events.getValue(redeemed.name)
        assertEquals(listOf(redeemed.prefix), event.prefix)
        assertEquals(event.topics, redeemed.topics)
        assertEquals(event.data.toSet(), redeemed.data.toSet())
        assertEquals("map", event.dataFormat)
    }

    // ── Lo que se lee ───────────────────────────────────────────────────────────────────────

    @Test
    fun `el estado se lee como lo dio el contrato en cada momento`() = runTest {
        for (function in listOf("open", "redeem", "refund")) {
            val expected = PocketFixtures.call(function).obj("status")
            val keys = expected.arr("keys").map { it.jsonObject }.map { key ->
                val state = when (key.text("state")) {
                    "Unused" -> KeyState.Unused
                    "Redeemed" -> KeyState.Redeemed(key.text("digest"))
                    "Refunded" -> KeyState.Refunded
                    else -> error("estado nuevo: $key")
                }
                KeyStatus(key.text("publicKey"), state)
            }
            val status = PocketStatus(
                ledger = 5_000_100L,
                state = PocketState.valueOf(expected.text("state").uppercase()),
                asset = expected.text("asset"),
                cap = expected.text("cap").toLong(),
                remaining = expected.text("remaining").toLong(),
                validUntil = expected.text("validUntil").toLong(),
                redeemUntil = expected.text("redeemUntil").toLong(),
                attestationHash = expected.text("attestationHash"),
                keys = keys,
            )
            fake.simulateReturns("status", statusAfter(function))
            fake.ledger = 5_000_100L
            assertEquals(function, RaizResult.Success(status), client.status(POCKET_ID))
        }
        assertEquals("$POCKET.status(pocket_id=${ScWrite.bytes32(POCKET_ID).toXdrBase64()})", fake.calls.last().asXdr())
    }

    @Test
    fun `la configuracion y el ultimo ledger`() = runTest {
        val config = mapOf(
            "admin" to ScWrite.address(SIGNER),
            "asset" to ScWrite.address(V2Fixtures.ASSET),
            "contribution_bps" to ScWrite.u32(200),
            "pool" to ScWrite.address(POOL),
        )
        fake.simulateReturns("config", V2Fixtures.structValue(config))
        assertEquals(RaizResult.Success(PocketConfig(SIGNER, POOL, V2Fixtures.ASSET, 200L)), client.config())

        assertEquals(RaizResult.Success(LEDGER), client.latestLedger())
        fake.onLatestLedger = { ChainResult.Failed(ChainFailure.Network("sin red")) }
        assertEquals(RaizErrorCode.NETWORK_ERROR, codeOf(client.latestLedger()))
    }

    /** Un caso con un dato de más, de menos o de otro tipo no es el del contrato: no se adivina. */
    @Test
    fun `una llave con un estado de otra forma no se lee`() = runTest {
        fun status(state: SCValXdr): SCValXdr {
            val key = V2Fixtures.structValue(mapOf("public_key" to ScWrite.bytes(terms.publicKeys[0], 65), "state" to state))
            val fields = ScRead.map(statusAfter("open"), "status").toMutableMap().also { it["keys"] = Scv.toVec(listOf(key)) }
            return V2Fixtures.structValue(fields)
        }
        val paid = ScWrite.bytes32(digest)
        fake.simulateReturns("status", status(Scv.toVec(listOf(ScWrite.symbol("Redeemed"), paid))))
        assertTrue(client.status(POCKET_ID) is RaizResult.Success)
        val bad = listOf(
            Scv.toVec(listOf(ScWrite.symbol("Redeemed"))),
            Scv.toVec(listOf(ScWrite.symbol("Redeemed"), ScWrite.symbol("x"))),
            Scv.toVec(listOf(ScWrite.symbol("Redeemed"), paid, paid)),
            Scv.toVec(listOf(ScWrite.symbol("Unused"), paid)),
            Scv.toVec(listOf(ScWrite.symbol("Paid"))),
            Scv.toVec(emptyList()),
        )
        for (state in bad) {
            fake.simulateReturns("status", status(state))
            assertEquals("${state.toXdrBase64()}", RaizErrorCode.PARSE_ERROR, codeOf(client.status(POCKET_ID)))
        }
    }

    // ── Una apertura cuya respuesta no llegó ────────────────────────────────────────────────

    /** [TM-PKT-32] El registro de los vectores es de [PAYER]: la wallet passkey, y no la cuenta que firma con semilla. */
    @Test
    fun `un 602 con mi cuenta en el registro es mi bolsillo, y con otra no`() = runTest {
        val record = PocketFixtures.contract.obj("record")
        fake.onEntry = { _, _ -> ChainResult.Ok(scVal(record.text("value"))) }
        kit.answer = { SmartAccountSubmission.Failed(FakeContractInvoker.contractError(602, POCKET)) }
        assertEquals(RaizResult.Success(PocketOpening.AlreadyMine), client.open(kit, terms, LOCKED))
        val read = fake.records.single() as FakeContractInvoker.EntryRead
        assertEquals(POCKET to record.text("key"), read.contractId to read.key.toXdrBase64())

        fake.submitFails("open", 602, POCKET)
        assertEquals(RaizErrorCode.POCKET_ID_TAKEN, codeOf(client.open(signer, terms, LOCKED)))
        assertEquals(RaizResult.Success(AtLedger(PAYER, LEDGER)), client.openedBy(POCKET_ID))
    }

    /** [TM-PKT-51] Si se pregunta antes de reintentar, decir que lo usó otra cuenta haría abrir un segundo bolsillo. */
    @Test
    fun `preguntar cuanto se bloquearia tampoco da por ajeno un bolsillo mio`() = runTest {
        fake.simulateFails("open", 602, POCKET)
        fake.onEntry = { _, _ -> ChainResult.Ok(scVal(PocketFixtures.contract.obj("record").text("value"))) }
        assertEquals("ya está abierto", RaizResult.Success(null), client.quoteOpen(PAYER, terms))
        assertEquals(RaizErrorCode.POCKET_ID_TAKEN, codeOf(client.quoteOpen(SIGNER, terms)))

        fake.onEntry = { _, _ -> ChainResult.Failed(ChainFailure.Network("sin red")) }
        assertEquals(RaizErrorCode.OUTCOME_UNKNOWN, codeOf(client.quoteOpen(PAYER, terms)))
        fake.simulateFails("open", 10, V2Fixtures.ASSET)
        assertEquals(RaizErrorCode.INSUFFICIENT_BALANCE, codeOf(client.quoteOpen(PAYER, terms)))
    }

    /** Darlo por ajeno haría abrir otro y bloquear el dinero dos veces. */
    @Test
    fun `con un 602 y sin saber quien lo abrio, no se da por ajeno`() = runTest {
        fake.submitFails("open", 602, POCKET)
        val answers = listOf(
            ChainResult.Ok(null),
            ChainResult.Ok(ScWrite.symbol("otra_forma")),
            ChainResult.Ok(V2Fixtures.structValue(mapOf("cap" to ScWrite.i128(1)))),
            ChainResult.Failed(ChainFailure.Network("sin red")),
        )
        for (answer in answers) {
            fake.onEntry = { _, _ -> answer }
            assertEquals("$answer", RaizErrorCode.OUTCOME_UNKNOWN, codeOf(client.open(signer, terms, LOCKED)))
        }
        // Que no esté solo vale para ese ledger: la apertura puede seguir en camino.
        fake.onEntry = { _, _ -> ChainResult.Ok(null) }
        fake.ledger = terms.validUntil - 1
        assertEquals(RaizResult.Success(AtLedger(null, terms.validUntil - 1)), client.openedBy(POCKET_ID))
    }

    /** [TM-PKT-33] */
    @Test
    fun `una respuesta perdida no se repite a ciegas`() = runTest {
        for (function in listOf("open", "redeem", "refund")) fake.submitPending(function)
        assertEquals(RaizResult.Success(PocketOpening.Sent(TxOutcome.Pending(TX_HASH))), client.open(signer, terms, LOCKED))
        assertEquals(RaizResult.Success(TxOutcome.Pending(TX_HASH)), redeem())
        assertEquals(RaizResult.Success(TxOutcome.Pending(TX_HASH)), client.refund(signer, POCKET_ID))
        assertEquals("cada una se envió una vez, y no se leyó nada más", 3, fake.records.size)

        kit.answer = { SmartAccountSubmission.Unknown("sin respuesta") }
        assertEquals(RaizErrorCode.OUTCOME_UNKNOWN, codeOf(client.open(kit, terms, LOCKED)))
        assertEquals(RaizErrorCode.OUTCOME_UNKNOWN, codeOf(client.refund(kit, POCKET_ID)))
        assertEquals(2, kit.calls.size)
        assertEquals(3, fake.records.size)
    }

    @Test
    fun `los tres envios con semilla pasan por el diario`() = runTest {
        val journal = object : TxJournal {
            override suspend fun signed(txHash: String, validUntilSec: Long, sequence: Long) = Unit
            override suspend fun settled(txHash: String) = Unit
        }
        for (function in listOf("open", "redeem", "refund")) fake.submitPending(function)
        client.open(signer, terms, LOCKED, journal)
        client.redeem(signer, POCKET_ID, envelope, vector.text("signature"), journal)
        client.refund(signer, POCKET_ID, journal)
        assertEquals(listOf(true, true, true), fake.records.map { (it as FakeContractInvoker.Submitted).journaled })
    }

    // ── El cobro ────────────────────────────────────────────────────────────────────────────

    /** [TM-PKT-34] Que la transacción entrara no basta: tiene que traer el evento de este sobre y de este contrato. */
    @Test
    fun `un cobro solo se cuenta con el evento de ese sobre`() = runTest {
        val events = eventsOf("redeem")
        val other = events.map { if (it.contractId == POCKET) it.copy(contractId = POOL) else it }
        for (without in listOf(emptyList(), events.filter { it.contractId != POCKET }, other)) {
            fake.submitConfirms("redeem", returned("redeem"), without)
            assertEquals(RaizResult.Success(TxOutcome.ConfirmedUnreadable(TX_HASH, LEDGER)), redeem())
        }
        // El de otro contrato, delante, no estorba al bueno.
        fake.submitConfirms("redeem", returned("redeem"), other + events)
        assertEquals(RaizResult.Success(confirmed(redemption)), redeem())
        // El evento es del contrato, pero de otro sobre.
        fake.submitConfirms("redeem", returned("redeem"), events)
        val otherAmount = client.redeem(signer, POCKET_ID, envelope.copy(amount = 1), vector.text("signature"))
        assertEquals(RaizResult.Success(TxOutcome.ConfirmedUnreadable(TX_HASH, LEDGER)), otherAmount)
    }

    /** Si solo fallara al leer la respuesta, el sobre ya estaría cobrado y la app diría que no. */
    @Test
    fun `un dato mal formado falla antes de enviar nada`() = runTest {
        val signature = vector.text("signature")
        for (pocketId in listOf(POCKET_ID.uppercase(), POCKET_ID.dropLast(2), "")) {
            assertEquals(pocketId, RaizErrorCode.PARSE_ERROR, codeOf(client.redeem(signer, pocketId, envelope, signature)))
        }
        assertEquals(RaizErrorCode.PARSE_ERROR, codeOf(client.redeem(signer, POCKET_ID, envelope.copy(merchant = "GABC"), signature)))
        assertEquals(emptyList<Any>(), fake.records)
    }

    /** [TM-PKT-35] */
    @Test
    fun `la transaccion que dice el relayer se comprueba con el evento de ese sobre`() = runTest {
        fake.transactionConfirms(returned("redeem"), eventsOf("redeem"))
        assertEquals(RaizResult.Success(confirmed(redemption)), client.redemption(TX_HASH, digest))
        assertEquals("cobró otro sobre", RaizResult.Success(confirmed(null)), client.redemption(TX_HASH, "00".repeat(32)))
        assertEquals(List(2) { FakeContractInvoker.TransactionRead(TX_HASH) }, fake.records)

        fake.onTransaction = { ChainResult.Ok(TxOutcome.Pending(it)) }
        assertEquals(RaizResult.Success(TxOutcome.Pending(TX_HASH)), client.redemption(TX_HASH, digest))
        fake.onTransaction = { ChainResult.Failed(ChainFailure.Contract(POCKET, 608, "d")) }
        assertEquals(RaizErrorCode.ENVELOPE_USED, codeOf(client.redemption(TX_HASH, digest)))
    }

    /** [TM-PKT-53] Pedir los de todos los comercios diría a este en qué otros compró esa persona. */
    @Test
    fun `solo se buscan los cobros de un comercio, con su transaccion`() = runTest {
        val event = eventsOf("redeem").single { it.contractId == POCKET }
        fake.eventsReturn(listOf(LedgerEvent(event, "id", TX_HASH, 5_000_100L, "2026-12-27T00:00:00Z")))
        val found = (client.redemptions(POCKET_ID, redemption.merchant, fromLedger = 5_000_000L) as RaizResult.Success).data
        assertEquals(listOf(redemption to TX_HASH), found.events.map { it.value to it.txHash })

        val query = (fake.records.single() as FakeContractInvoker.EventsRead).query
        assertEquals(POCKET to 5_000_000L, query.contractId to query.startLedger)
        assertEquals(event.topics.map { it.toXdrBase64() }, query.topics.map { it?.toXdrBase64() })
        assertEquals("el evento, el bolsillo y el comercio", 3, query.topics.size)
    }

    // ── Errores ─────────────────────────────────────────────────────────────────────────────

    @Test
    fun `el error es de quien lo lanzo, sea el contrato, el Pool o el activo`() = runTest {
        val expected = mapOf(
            (608L to POCKET) to RaizErrorCode.ENVELOPE_USED,
            (610L to POCKET) to RaizErrorCode.ENVELOPE_EXPIRED,
            (104L to POOL) to RaizErrorCode.MERCHANT_NOT_FOUND,
            (13L to V2Fixtures.ASSET) to RaizErrorCode.NO_TRUSTLINE,
            (608L to V2Fixtures.BLEND_POOL) to RaizErrorCode.UNKNOWN,
        )
        for ((thrown, code) in expected) {
            val (number, contract) = thrown
            fake.submitFails("redeem", number, contract)
            assertEquals("#$number de $contract", code, codeOf(redeem()))
        }
    }

    @Test
    fun `sin despliegue no se llama a nada`() = runTest {
        val off = RaizResult.Error(RaizErrorCode.OFFLINE_PAYMENTS_OFF, "sin despliegue")
        val without = PocketClient(fake, V2Fixtures.source, PocketDeploymentSource { off })
        val operations = listOf<suspend () -> RaizResult<*>>(
            { without.config() },
            { without.status(POCKET_ID) },
            { without.quoteOpen(PAYER, terms) },
            { without.open(signer, terms, LOCKED) },
            { without.open(kit, terms, LOCKED) },
            { without.openedBy(POCKET_ID) },
            { without.redeem(signer, POCKET_ID, envelope, vector.text("signature")) },
            { without.redemption(TX_HASH, digest) },
            { without.redemptions(POCKET_ID, redemption.merchant, 1L) },
            { without.refund(signer, POCKET_ID) },
            { without.refund(kit, POCKET_ID) },
        )
        for (operation in operations) assertEquals(off, operation())
        assertEquals(emptyList<Any>(), fake.records + kit.calls)
    }
}
