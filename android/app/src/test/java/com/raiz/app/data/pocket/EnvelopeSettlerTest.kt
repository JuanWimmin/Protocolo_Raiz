package com.raiz.app.data.pocket

import com.raiz.app.data.chain.ChainFailure
import com.raiz.app.data.chain.ChainResult
import com.raiz.app.data.chain.FakeContractInvoker
import com.raiz.app.data.chain.FakeContractInvoker.Companion.LEDGER
import com.raiz.app.data.chain.FakeSigner
import com.raiz.app.data.chain.GovernanceClient
import com.raiz.app.data.chain.PocketClient
import com.raiz.app.data.chain.PoolClient
import com.raiz.app.data.chain.ScWrite
import com.raiz.app.data.chain.SubmittedCall
import com.raiz.app.data.chain.TxOutcome
import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.pocket.Envelopes.event
import com.raiz.app.data.pocket.Envelopes.first
import com.raiz.app.data.pocket.Envelopes.onLedger
import com.raiz.app.data.pocket.Envelopes.passkeyMerchant
import com.raiz.app.data.pocket.Envelopes.second
import com.raiz.app.data.pocket.Envelopes.status
import com.raiz.app.data.pocket.PocketFixtures.statusAfter
import com.raiz.app.data.relayer.RelayerClient
import com.raiz.app.data.relayer.relayerHttpConfig
import com.raiz.app.data.stellar.RoleResolver
import com.raiz.app.data.wallet.SignerWallet
import com.raiz.app.data.wallet.WalletSigner
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.io.IOException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** El cobro automático, contra un relayer y una red de mentira que no siempre dicen lo mismo. */
class EnvelopeSettlerTest {
    private val disk = FakePocketStorage()
    private val phone = FakePhoneClock()
    private val scheduler = FakeSettleScheduler()
    private val chain = FakeContractInvoker()
    private val log = MemoryLog()

    /** Los índices de las llaves que se mandaron cobrar al relayer, y lo que contesta. */
    private val posted = mutableListOf<Int>()
    private var relayer: (Int) -> Pair<Int, String> = { throw IOException("sin relayer") }

    private var signer: suspend () -> WalletSigner? = { null }
    private var store = PocketStore(disk)

    /** La app recién abierta: del disco para arriba, todo es nuevo. */
    private fun settler(): EnvelopeSettler {
        store = PocketStore(disk)
        val deployment = PocketFixtures.source
        val pocket = PocketClient(chain, V2Fixtures.source, deployment)
        val http = HttpClient(
            MockEngine { request ->
                val body = Json.parseToJsonElement(request.body.toByteArray().decodeToString()).jsonObject
                val keyIndex = body.getValue("keyIndex").jsonPrimitive.content.toInt()
                posted += keyIndex
                val (status, answer) = relayer(keyIndex)
                respond(answer, HttpStatusCode.fromValue(status), headersOf(HttpHeaders.ContentType, "application/json"))
            },
        ) { relayerHttpConfig() }
        val wallet = object : SignerWallet {
            override suspend fun signer(): WalletSigner? = this@EnvelopeSettlerTest.signer()
            override fun redeemedTerritory(address: String): String? = null
        }
        return EnvelopeSettler(
            store = store,
            tracker = EnvelopeTracker(OnlineReader(pocket, deployment), pocket, deployment),
            pocket = pocket,
            relayer = RelayerClient(http, baseUrl = "https://relayer.test", log = log),
            deployment = deployment,
            wallet = wallet,
            // Aquí nadie ha confirmado la cuenta, y entonces no se pregunta por ella.
            merchants = MerchantCheck(
                pool = PoolClient(chain, V2Fixtures.source),
                funds = { throw AssertionError("no se pregunta") },
                deployments = V2Fixtures.source,
                store = store,
                wallet = wallet,
                roles = RoleResolver(GovernanceClient(chain, V2Fixtures.source), PoolClient(chain, V2Fixtures.source), wallet),
                phone = phone,
            ),
            scheduler = scheduler,
            phone = phone,
            log = log,
        )
    }

    private fun paid(txHash: String?) =
        200 to """{"ok":true,"status":"paid","txHash":${txHash?.let { "\"$it\"" }},"ledger":${txHash?.let { LEDGER }}}"""

    private fun error(status: Int, code: String, details: String = "{}") =
        status to """{"ok":false,"error":{"code":"$code","message":"m","retryable":false,"details":$details}}"""

    /** En la red, [envelope] ya está cobrado con la transacción [txHash]. */
    private fun collectedOnChain(envelope: EnvelopeContainer, txHash: String, contribution: Long = CONTRIBUTION) {
        chain.simulateReturns("status", status(envelope))
        chain.onTransaction = { hash ->
            val events = if (hash == txHash) listOf(event(envelope, contribution)) else emptyList()
            ChainResult.Ok(TxOutcome.Confirmed(SubmittedCall(ScWrite.i128(contribution), events), hash, LEDGER))
        }
        chain.eventsReturn(listOf(onLedger(event(envelope, contribution), txHash, LEDGER)))
    }

    private suspend fun received(envelope: EnvelopeContainer = first): ReceivedEnvelope =
        (store.read() as RaizResult.Success).data.received.single { it.container == envelope }

    private suspend fun EnvelopeSettler.accepting(envelope: EnvelopeContainer = first): EnvelopeSettler {
        assertTrue(accept(envelope) is RaizResult.Success)
        return this
    }

    private fun sentByWallet() = chain.records.filterIsInstance<FakeContractInvoker.Submitted>()

    // ── Aceptar ─────────────────────────────────────────────────────────────────────────────

    @Test
    fun `aceptado es guardado, y con el cobro pedido`() = runTest {
        val settler = settler()
        assertEquals(RaizResult.Success(ReceivedEnvelope(first, phone.now)), settler.accept(first))
        assertEquals(listOf("schedule"), scheduler.asked)
        assertEquals(true, settler.hasWork())
        assertEquals("otra vez la misma llave", RaizErrorCode.ENVELOPE_SEEN, (settler.accept(first) as RaizResult.Error).code)

        disk.full = true
        assertEquals(RaizErrorCode.OFFLINE_NOT_SAVED, (settler.accept(second) as RaizResult.Error).code)
        assertEquals("solo se pide para lo que quedó guardado", listOf("schedule"), scheduler.asked)
    }

    // ── Por el relayer ──────────────────────────────────────────────────────────────────────

    /** [TM-PKT-55] Sin sesión: el sobre ya dice a quién se paga. */
    @Test
    fun `con la sesion cerrada, el sobre se cobra por el relayer`() = runTest {
        chain.simulateReturns("status", status())
        relayer = {
            collectedOnChain(first, TX)
            paid(TX)
        }
        val settler = settler().accepting()
        assertEquals("no queda nada", false, settler.settleAll())
        assertEquals(Settlement.Collected(TX, LEDGER, CONTRIBUTION), received().settlement)
        assertEquals(listOf(0), posted)
        assertEquals(false, settler.settleAll())
        assertEquals("cobrado, no se vuelve a mandar", listOf(0), posted)
    }

    @Test
    fun `una wallet passkey, o la de otra cuenta, cobra por el relayer`() = runTest {
        val wallets = mapOf(
            first to WalletSigner.Account(FakeSigner(V2Fixtures.SIGNER)),
            passkeyMerchant to WalletSigner.SmartAccount(passkeyMerchant.envelope.merchant) { throw AssertionError("no se pide la passkey") },
        )
        for ((envelope, wallet) in wallets) {
            signer = { wallet }
            chain.simulateReturns("status", status())
            relayer = {
                collectedOnChain(envelope, TX)
                paid(TX)
            }
            settler().accepting(envelope).settleAll()
            assertTrue("${received(envelope)}", received(envelope).settlement is Settlement.Collected)
        }
        assertEquals(listOf(0, 2), posted)
        assertEquals(emptyList<Any>(), sentByWallet())
    }

    /** [TM-PKT-56] */
    @Test
    fun `el relayer dice pagado y la red no, y no es cobrado`() = runTest {
        chain.simulateReturns("status", status())
        relayer = { paid(TX) }
        val settler = settler().accepting()
        assertEquals("sigue pendiente", true, settler.settleAll())
        assertNull(received().settlement)
        assertEquals("puede que solo falte que se vea", Sending(phone.now, TX), received().sending)

        phone.now += 60_000 - 1
        settler.settleAll()
        assertEquals("un minuto de espera", listOf(0), posted)
        phone.now += 1
        settler.settleAll()
        assertEquals(listOf(0, 0), posted)
    }

    /** [TM-PKT-57] La red dice que está pagado, pero no con esa transacción. */
    @Test
    fun `el hash de otra transaccion no es el del cobro`() = runTest {
        chain.simulateReturns("status", status())
        relayer = {
            collectedOnChain(first, OTHER_TX)
            paid(TX)
        }
        settler().accepting().settleAll()
        assertEquals("se busca la buena", Settlement.Collected(OTHER_TX, LEDGER, CONTRIBUTION), received().settlement)
    }

    @Test
    fun `pagado sin que se encuentre su transaccion no es cobrado todavia`() = runTest {
        chain.simulateReturns("status", status())
        relayer = {
            collectedOnChain(first, OTHER_TX)
            chain.eventsReturn(emptyList())
            paid(txHash = null)
        }
        val settler = settler().accepting()
        assertEquals("se sigue buscando", true, settler.settleAll())
        assertEquals(Settlement.Paid(lost = false), received().settlement)

        phone.now += 60_000
        chain.simulateReturns("status", status())
        assertEquals("contesta un servidor atrasado, que lo ve sin cobrar", true, settler.settleAll())
        assertEquals(Settlement.Paid(lost = false), received().settlement)

        collectedOnChain(first, OTHER_TX)
        assertEquals(false, settler.settleAll())
        assertEquals(Settlement.Collected(OTHER_TX, LEDGER, CONTRIBUTION), received().settlement)
        assertEquals("y no se manda más", listOf(0), posted)
    }

    @Test
    fun `lo que rechaza el relayer se apunta, y no se da por perdido`() = runTest {
        chain.simulateReturns("status", status())
        relayer = { error(422, "ENVELOPE_REJECTED") }
        val settler = settler().accepting()
        assertEquals(true, settler.settleAll())
        assertEquals(RaizErrorCode.ENVELOPE_INVALID, received().problem)
        assertNull("ya se sabe que ese envío no cobró", received().sending)
        assertNull(received().settlement)

        relayer = {
            collectedOnChain(first, TX)
            paid(TX)
        }
        assertEquals(false, settler.settleAll())
        assertTrue(received().settlement is Settlement.Collected)
    }

    @Test
    fun `con demasiados intentos se espera lo que dice el relayer, aunque se pruebe por otro lado`() = runTest {
        chain.simulateReturns("status", status())
        relayer = { error(429, "RATE_LIMITED", """{"retryAfterSeconds":3600}""") }
        val settler = settler().accepting()
        val start = phone.now
        settler.settleAll()
        assertEquals(RaizErrorCode.RATE_LIMITED, received().problem)
        assertEquals(Pause(start, 3_600_000), received().pause)

        // La wallet del comercio lo intenta, y no puede: no tiene XLM.
        signer = { WalletSigner.Account(FakeSigner(first.envelope.merchant)) }
        chain.onSubmit("redeem") { _, _ -> ChainResult.Failed(ChainFailure.Rejected("la cuenta no existe en la red")) }
        repeat(2) { settler.settleAll() }
        assertEquals(2, sentByWallet().size)
        signer = { null }

        phone.now = start + 3_600_000 - 1
        assertEquals(true, settler.settleAll())
        assertEquals(listOf(0), posted)
        phone.now = start + 3_600_000
        settler.settleAll()
        assertEquals(listOf(0, 0), posted)

        phone.now -= 2 * 24 * 3_600_000
        settler.settleAll()
        assertEquals("el teléfono iba adelantado y se puso en hora", listOf(0, 0, 0), posted)
    }

    @Test
    fun `sin respuesta del relayer puede haber entrado`() = runTest {
        chain.simulateReturns("status", status())
        for (answer in listOf<(Int) -> Pair<Int, String>>({ throw IOException("se cortó") }, { error(503, "TX_TIMEOUT") })) {
            relayer = answer
            disk.entries.clear()
            assertEquals(true, settler().accepting().settleAll())
            assertEquals(Sending(phone.now, txHash = null, unanswered = true), received().sending)
            assertNull(received().problem)
        }
    }

    /** [TM-PKT-214] Si no, cada reenvío volvería a decir «cobrando», y nadie probaría con otro teléfono. */
    @Test
    fun `reenviarlo no borra que el anterior se quedo sin respuesta`() = runTest {
        chain.simulateReturns("status", status())
        val settler = settler().accepting()
        settler.settleAll()
        phone.now += 60_000
        relayer = { paid(TX) }
        settler.settleAll()
        assertEquals("dice que sí, y la red no lo enseña", Sending(phone.now, TX, unanswered = true), received().sending)

        phone.now += 60_000
        relayer = { error(422, "ENVELOPE_REJECTED") }
        settler.settleAll()
        assertNull("ya se sabe que ninguno entró", received().sending)
        relayer = { paid(TX) }
        settler.settleAll()
        assertEquals("y el siguiente empieza de cero", Sending(phone.now, TX), received().sending)
    }

    /** No manda otra hasta que lo aclare quien lo opera. Si no se dijera, el sobre vencería con el comercio esperando. */
    @Test
    fun `si el relayer no sabe que paso con el suyo, se apunta que hay que cobrarlo con otra cuenta`() = runTest {
        chain.simulateReturns("status", status())
        relayer = { error(503, "TX_OUTCOME_UNKNOWN") }
        val settler = settler().accepting()
        assertEquals(true, settler.settleAll())
        assertEquals(RaizErrorCode.OUTCOME_UNKNOWN, received().problem)
        assertNull(received().sending)

        signer = { WalletSigner.Account(FakeSigner(first.envelope.merchant)) }
        chain.onSubmit("redeem") { _, _ ->
            collectedOnChain(first, TX)
            ChainResult.Ok(TxOutcome.Confirmed(SubmittedCall(ScWrite.i128(CONTRIBUTION), emptyList()), TX, LEDGER))
        }
        assertEquals("y con la suya se cobra", false, settler.settleAll())
        assertEquals(listOf(0), posted)
    }

    // ── Con la frase del comercio ───────────────────────────────────────────────────────────

    /** [TM-PKT-58] */
    @Test
    fun `con su frase cobra el propio comercio, sin el relayer`() = runTest {
        signer = { WalletSigner.Account(FakeSigner(first.envelope.merchant)) }
        chain.simulateReturns("status", status())
        chain.onSubmit("redeem") { _, _ ->
            collectedOnChain(first, TX)
            ChainResult.Ok(TxOutcome.Confirmed(SubmittedCall(ScWrite.i128(CONTRIBUTION), listOf(event(first, CONTRIBUTION))), TX, LEDGER))
        }
        assertEquals(false, settler().accepting().settleAll())
        assertEquals(Settlement.Collected(TX, LEDGER, CONTRIBUTION), received().settlement)
        assertEquals("el hash se anota antes de enviar", Sending(phone.now, TX), received().sending)
        assertTrue(sentByWallet().single().journaled)
        assertEquals(emptyList<Int>(), posted)
    }

    @Test
    fun `si su cuenta no tiene XLM, cobra el relayer`() = runTest {
        signer = { WalletSigner.Account(FakeSigner(first.envelope.merchant)) }
        chain.simulateReturns("status", status())
        chain.onSubmit("redeem") { _, _ -> ChainResult.Failed(ChainFailure.Rejected("la cuenta no existe en la red")) }
        relayer = {
            collectedOnChain(first, TX)
            paid(TX)
        }
        assertEquals(false, settler().accepting().settleAll())
        assertEquals(1, sentByWallet().size)
        assertEquals(listOf(0), posted)
        assertTrue(received().settlement is Settlement.Collected)
    }

    /** [TM-PKT-215] No salió nada: sin señal no es que el pago tenga un problema. */
    @Test
    fun `quedarse sin red al enviarlo no es un problema del pago`() = runTest {
        signer = { WalletSigner.Account(FakeSigner(first.envelope.merchant)) }
        chain.simulateReturns("status", status())
        chain.onSubmit("redeem") { _, _ ->
            chain.onSimulate("status") { ChainResult.Failed(ChainFailure.Network("sin red")) }
            ChainResult.Failed(ChainFailure.Network("se fue la señal"))
        }
        assertEquals(true, settler().accepting().settleAll())
        assertEquals("como si no se hubiera intentado", ReceivedEnvelope(first, phone.now), received())
        assertEquals("y por el relayer tampoco", emptyList<Int>(), posted)
    }

    @Test
    fun `que la wallet no se pueda leer no impide cobrar`() = runTest {
        signer = { throw SecurityException("cifrado roto") }
        chain.simulateReturns("status", status())
        relayer = {
            collectedOnChain(first, TX)
            paid(TX)
        }
        assertEquals(false, settler().accepting().settleAll())
    }

    /** [TM-PKT-59] El envío del comercio dio error, pero el sobre ya estaba cobrado: por él o por otro. */
    @Test
    fun `antes de cambiar de camino se lee el bolsillo`() = runTest {
        signer = { WalletSigner.Account(FakeSigner(first.envelope.merchant)) }
        chain.simulateReturns("status", status())
        chain.onSubmit("redeem") { _, _ ->
            collectedOnChain(first, OTHER_TX)
            ChainResult.Failed(FakeContractInvoker.contractError(608, PocketFixtures.POCKET))
        }
        assertEquals(false, settler().accepting().settleAll())
        assertEquals(Settlement.Collected(OTHER_TX, LEDGER, CONTRIBUTION), received().settlement)
        assertEquals(emptyList<Int>(), posted)
    }

    @Test
    fun `mientras no se sepa si su envio entro, no se manda otro por ningun camino`() = runTest {
        signer = { WalletSigner.Account(FakeSigner(first.envelope.merchant)) }
        chain.simulateReturns("status", status())
        chain.submitPending("redeem", TX)
        assertEquals(true, settler().accepting().settleAll())
        val sending = Sending(phone.now, TX)
        assertEquals(sending, received().sending)
        chain.simulateFails("status", 601, PocketFixtures.POCKET)
        settler().settleAll()
        assertEquals("un servidor que aún no ve el bolsillo no lo hace olvidar", sending, received().sending)

        chain.simulateReturns("status", status())
        phone.now += 60_000 - 1
        assertEquals(true, settler().settleAll())
        assertEquals(1, sentByWallet().size)
        assertEquals(emptyList<Int>(), posted)
        phone.now += 1
        settler().settleAll()
        assertEquals("pasado un minuto ya no puede entrar", 2, sentByWallet().size)
    }

    // ── Cuando algo se corta ────────────────────────────────────────────────────────────────

    /** [TM-PKT-60] */
    @Test
    fun `si la app muere entre enviar y anotar, no cobra dos veces`() = runTest {
        chain.simulateReturns("status", status())
        relayer = {
            collectedOnChain(first, TX)
            // Desde aquí la app ya no puede apuntar nada más.
            disk.full = true
            paid(TX)
        }
        settler().accepting().settleAll()
        disk.full = false
        val reopened = settler()
        assertEquals("lo último que se guardó", Sending(phone.now, txHash = null), received().sending)
        assertEquals(false, reopened.settleAll())
        assertEquals(Settlement.Collected(TX, LEDGER, CONTRIBUTION), received().settlement)
        assertEquals(listOf(0), posted)
    }

    /** Lo peor de enviar sin poder apuntarlo es otra comisión. Lo peor de no enviar es no cobrar. */
    @Test
    fun `con el disco lleno se cobra igual, y sin repetirlo en el mismo minuto`() = runTest {
        chain.simulateReturns("status", status())
        val settler = settler().accepting()
        settler.settleAll()
        assertEquals("este envío quedó apuntado", listOf(0), posted)
        disk.full = true
        phone.now += 60_000
        repeat(2) { assertEquals(true, settler.settleAll()) }
        assertEquals("por el relayer", listOf(0, 0), posted)

        phone.now += 60_000
        signer = { WalletSigner.Account(FakeSigner(first.envelope.merchant)) }
        chain.submitPending("redeem", TX)
        repeat(2) { assertEquals(true, settler.settleAll()) }
        assertEquals("con su frase", 1, sentByWallet().size)
        assertEquals("y sin el relayer", listOf(0, 0), posted)

        collectedOnChain(first, TX)
        disk.full = false
        assertEquals(false, settler.settleAll())
        assertEquals(Settlement.Collected(TX, LEDGER, CONTRIBUTION), received().settlement)
    }

    @Test
    fun `sin red no cambia nada`() = runTest {
        chain.onSimulate("status") { ChainResult.Failed(ChainFailure.Network("sin red")) }
        val settler = settler().accepting()
        assertEquals(true, settler.settleAll())
        assertEquals(ReceivedEnvelope(first, phone.now), received())
        assertEquals(emptyList<Int>(), posted)
    }

    /** [TM-PKT-216] A quien lo pide a mano hay que decirle si contestó alguien. */
    @Test
    fun `cobrar uno solo cobra ese, y dice si la red contesto`() = runTest {
        val settler = settler().accepting(first).accepting(second)
        chain.onSimulate("status") { ChainResult.Failed(ChainFailure.Network("sin red")) }
        assertFalse(settler.settle(received()))
        chain.onSimulate("status") { ChainResult.Failed(ChainFailure.Malformed("no se entiende")) }
        assertTrue("alguien contestó", settler.settle(received()))
        val onScreen = received()
        assertEquals("y queda apuntado que mal", RaizErrorCode.PARSE_ERROR, onScreen.problem)

        chain.simulateReturns("status", status())
        relayer = {
            collectedOnChain(first, TX)
            paid(TX)
        }
        assertTrue(settler.settle(onScreen))
        assertEquals(Settlement.Collected(TX, LEDGER, CONTRIBUTION), received().settlement)
        assertEquals("el otro sigue igual", ReceivedEnvelope(second, phone.now), received(second))

        // La pantalla puede tener la copia de antes de cobrarlo, y contestar un servidor atrasado, que lo ve sin cobrar.
        chain.simulateReturns("status", status())
        assertTrue(settler.settle(onScreen))
        assertEquals("no se manda otra vez", listOf(0), posted)
    }

    @Test
    fun `uno que falla no impide cobrar los demas`() = runTest {
        var reads = 0
        chain.onSimulate("status") {
            if (reads++ == 0) throw IllegalStateException("algo inesperado")
            ChainResult.Ok(status())
        }
        relayer = { keyIndex ->
            assertEquals(1, keyIndex)
            collectedOnChain(second, TX, contribution = 0)
            paid(TX)
        }
        val settler = settler().accepting(first).accepting(second)
        assertEquals("queda el primero", true, settler.settleAll())
        assertEquals(ReceivedEnvelope(first, phone.now), received(first))
        assertEquals(Settlement.Collected(TX, LEDGER, contribution = 0), received(second).settlement)
    }

    @Test
    fun `dos cobros a la vez no mandan dos veces lo mismo`() = runTest {
        chain.simulateReturns("status", status())
        relayer = {
            collectedOnChain(first, TX)
            paid(TX)
        }
        val settler = settler().accepting()
        assertEquals(listOf(false, false), List(2) { async { settler.settleAll() } }.awaitAll())
        assertEquals(listOf(0), posted)
    }

    // ── Cuándo se acaba ─────────────────────────────────────────────────────────────────────

    @Test
    fun `lo que ya no vale se cierra con su motivo, y no se envia`() = runTest {
        chain.simulateReturns("status", statusAfter("refund"))
        assertEquals(false, settler().accepting(second).settleAll())
        assertEquals(Settlement.Void(OnlineCheck.Reason.REFUNDED), received(second).settlement)
        assertEquals(emptyList<Int>(), posted)
    }

    /** Si el despliegue cambia, una versión vieja de la app no puede tirar un sobre que otra sí sabría cobrar. */
    @Test
    fun `un sobre de un contrato que la app no conoce no se da por perdido`() = runTest {
        val foreign = first.copy(contract = V2Fixtures.POOL)
        assertEquals(true, settler().accepting(foreign).settleAll())
        assertNull(received(foreign).settlement)
        assertEquals(RaizErrorCode.OFFLINE_PAYMENTS_OFF, received(foreign).problem)
    }

    /** Siete días para pagar, siete para cobrar y siete de rastro en la red. */
    @Test
    fun `a los veintiun dias el trabajo de fondo no insiste mas`() = runTest {
        chain.simulateReturns("status", status())
        relayer = { error(422, "ENVELOPE_REJECTED") }
        val settler = settler().accepting()
        phone.now += 21 * 24 * 3_600_000 - 1
        assertEquals(true, settler.hasWork())
        phone.now += 1
        assertEquals(false, settler.hasWork())
        assertEquals(false, settler.settleAll())
        assertEquals("con la app abierta se intenta igual", listOf(0), posted)
    }

    @Test
    fun `si lo guardado no se puede leer, no se sabe si queda algo`() = runTest {
        disk.unreadable = true
        val settler = settler()
        assertNull(settler.hasWork())
        assertNull(settler.settleAll())
    }

    /** El registro del teléfono no dice de quién es un sobre, ni a quién paga. */
    @Test
    fun `el registro no lleva identificadores`() = runTest {
        chain.simulateReturns("status", status())
        relayer = { error(422, "ENVELOPE_REJECTED") }
        signer = { throw SecurityException(first.envelope.merchant) }
        val settler = settler().accepting()
        settler.settleAll()
        val ids = listOf(first.envelope.merchant, first.pocketId, first.contract, Envelopes.digest(first), first.signature)
        chain.onSimulate("status") { throw IllegalStateException(ids.joinToString()) }
        settler.settleAll()
        assertTrue("quedan avisos de los dos fallos", log.lines.size >= 2)
        assertEquals(emptyList<String>(), log.lines.filter { line -> ids.any { it in line } })
    }

    private companion object {
        const val CONTRIBUTION = 2_500_000L
        val TX = "ab".repeat(32)
        val OTHER_TX = "cd".repeat(32)
    }
}
