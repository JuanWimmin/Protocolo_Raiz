package com.raiz.app.data.pocket

import com.raiz.app.data.chain.ChainFailure
import com.raiz.app.data.chain.ChainResult
import com.raiz.app.data.chain.FakeContractInvoker
import com.raiz.app.data.chain.FakeContractInvoker.Companion.LEDGER
import com.raiz.app.data.chain.FakeContractInvoker.Companion.contractError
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
import com.raiz.app.data.pocket.Envelopes.second
import com.raiz.app.data.pocket.Envelopes.status
import com.raiz.app.data.pocket.PocketFixtures.POCKET
import com.raiz.app.data.pocket.PocketFixtures.statusAfter
import com.raiz.app.data.relayer.RelayerClient
import com.raiz.app.data.relayer.relayerHttpConfig
import com.raiz.app.data.stellar.RoleResolver
import com.raiz.app.data.wallet.FakeSignerWallet
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.currentTime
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

    /** Las cuentas de un solo uso. Si el test no dice otra cosa, tampoco las hay. */
    private val accounts = FakeOneUseAccounts(isUp = false)
    private var store = PocketStore(disk)

    init {
        chain.simulateReturns("redeem", ScWrite.i128(CONTRIBUTION))
    }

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
        val wallet = FakeSignerWallet(null)
        return EnvelopeSettler(
            store = store,
            tracker = EnvelopeTracker(OnlineReader(pocket, deployment), pocket, deployment),
            pocket = pocket,
            relayer = RelayerClient(http, baseUrl = "https://relayer.test", log = log),
            deployment = deployment,
            accounts = accounts,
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

    private fun sentByPhone() = chain.records.filterIsInstance<FakeContractInvoker.Submitted>()

    /** Lo que envía este teléfono entra. */
    private fun collectsAlone() {
        accounts.isUp = true
        chain.onSubmit("redeem") { _, _ ->
            collectedOnChain(first, OTHER_TX)
            ChainResult.Ok(TxOutcome.Confirmed(SubmittedCall(ScWrite.i128(CONTRIBUTION), listOf(event(first, CONTRIBUTION))), OTHER_TX, LEDGER))
        }
    }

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

    /** [TM-PKT-55] Sin sesión: el sobre ya dice a quién se paga. [TM-PKT-242] Y sin que este teléfono firme ni pague nada. */
    @Test
    fun `con la sesion cerrada, el sobre se cobra por el relayer`() = runTest {
        accounts.isUp = true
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
        assertEquals("ni una cuenta ni una transacción de este teléfono", 0 to 0, accounts.asked to sentByPhone().size)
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
        accounts.isUp = true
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
        assertEquals("y no se manda más", listOf(0) to 0, posted to sentByPhone().size)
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
        val told = RaizErrorCode.RATE_LIMITED to Pause(start, 3_600_000)
        assertEquals(told, received().run { problem to pause })

        repeat(2) { settler.settleAll() }
        assertEquals("mientras, lo intenta el teléfono", 3, accounts.asked)
        assertEquals("y si no puede, se sigue viendo hasta cuándo", told, received().run { problem to pause })
        chain.simulateFails("redeem", 13, V2Fixtures.ASSET)
        settler.settleAll()
        assertEquals("salvo que haya algo que arreglar", RaizErrorCode.NO_TRUSTLINE, received().problem)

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

    /** [TM-PKT-251] Si se olvidara, se le preguntaría cada minuto, y la pantalla diría que no contesta. */
    @Test
    fun `la espera que pide el relayer se respeta, acabe como acabe el envio de este telefono`() = runTest {
        accounts.isUp = true
        val outcomes = mapOf(
            "sin respuesta" to ChainResult.Ok(TxOutcome.Pending(OTHER_TX)),
            "vencido sin entrar" to ChainResult.Failed(ChainFailure.Expired(OTHER_TX, "venció")),
        )
        for ((case, outcome) in outcomes) {
            disk.entries.clear()
            posted.clear()
            chain.records.clear()
            chain.simulateReturns("status", status())
            chain.onSubmit("redeem") { _, _ -> outcome }
            relayer = { error(429, "RATE_LIMITED", """{"retryAfterSeconds":3600}""") }
            val pause = Pause(phone.now, 3_600_000)
            val settler = settler().accepting()
            repeat(3) {
                settler.settleAll()
                assertEquals(case, pause, received().pause)
                phone.now += 60_000
            }
            assertEquals("$case: se le preguntó una vez", listOf(0), posted)
            assertEquals("$case: y mientras lo intenta el teléfono", 3, sentByPhone().size)
        }
        assertEquals("se sabe que no entró, y se dice hasta cuándo pidió esperar", RaizErrorCode.RATE_LIMITED to null, received().run { problem to sending })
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

        collectsAlone()
        assertEquals("y con una nueva se cobra", false, settler.settleAll())
        assertTrue(received().settlement is Settlement.Collected)
    }

    // ── Con una cuenta de un solo uso ───────────────────────────────────────────────────────

    /** [TM-PKT-58] Ni el relayer caído, ni saturado, ni mintiendo dejan sin cobrar. */
    @Test
    fun `si la red dice que falta por cobrar, lo cobra el telefono, diga lo que diga el relayer`() = runTest {
        val answers = mapOf<String, (Int) -> Pair<Int, String>>(
            "no contesta" to { throw IOException("sin relayer") },
            "se le acabó el tiempo" to { error(503, "TX_TIMEOUT") },
            "pide esperar" to { error(429, "RATE_LIMITED", """{"retryAfterSeconds":3600}""") },
            "no sabe qué pasó con el suyo" to { error(503, "TX_OUTCOME_UNKNOWN") },
            "atiende otro contrato" to { error(404, "POCKET_NOT_FOUND") },
            "lo rechaza" to { error(422, "ENVELOPE_REJECTED") },
            "dice que ya lo pagó" to { paid(TX) },
        )
        for ((case, answer) in answers) {
            disk.entries.clear()
            chain.records.clear()
            chain.simulateReturns("status", status())
            relayer = answer
            collectsAlone()
            assertEquals(case, false, settler().accepting().settleAll())
            assertEquals(case, Settlement.Collected(OTHER_TX, LEDGER, CONTRIBUTION), received().settlement)
            assertEquals("$case: paga la cuenta nueva", accounts.created.last(), sentByPhone().single().signer)
            assertTrue(case, sentByPhone().single().journaled)
        }
        assertEquals("se le pidió siempre primero", answers.size, posted.size)
        assertEquals("una cuenta por envío", answers.size, accounts.created.toSet().size)
    }

    /** [TM-PKT-243] Si no, un pago que no se puede cobrar pediría una cuenta cada minuto. */
    @Test
    fun `si el contrato no lo cobraria no se crea ninguna cuenta, y se dice por que`() = runTest {
        accounts.isUp = true
        chain.simulateReturns("status", status())
        val problems = mapOf(
            contractError(104, V2Fixtures.POOL) to RaizErrorCode.MERCHANT_NOT_FOUND,
            contractError(13, V2Fixtures.ASSET) to RaizErrorCode.NO_TRUSTLINE,
        )
        for ((why, problem) in problems) {
            disk.entries.clear()
            chain.onSimulate("redeem") { ChainResult.Failed(why) }
            relayer = { throw IOException("sin relayer") }
            assertEquals(true, settler().accepting().settleAll())
            assertEquals("aunque el relayer no conteste", problem, received().problem)
            assertNull(received().sending)

            relayer = { error(429, "RATE_LIMITED", """{"retryAfterSeconds":3600}""") }
            settler().settleAll()
            assertEquals("ni diga otra cosa", problem, received().problem)
        }
        assertEquals(0 to 0, accounts.asked to sentByPhone().size)
    }

    /** [TM-PKT-250] La red son varios servidores, y el que contesta puede ir por detrás del que la creó. */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `si la red no ve todavia la cuenta nueva, se espera y se cobra con esa misma`() = runTest {
        chain.simulateReturns("status", status())
        accounts.isUp = true
        val blind = ChainResult.Failed(ChainFailure.Rejected("la cuenta que firma no existe en la red"))
        var tries = 0
        chain.onSubmit("redeem") { _, _ ->
            if (++tries < 3) {
                blind
            } else {
                collectedOnChain(first, OTHER_TX)
                ChainResult.Ok(TxOutcome.Confirmed(SubmittedCall(ScWrite.i128(CONTRIBUTION), listOf(event(first, CONTRIBUTION))), OTHER_TX, LEDGER))
            }
        }
        assertEquals(false, settler().accepting().settleAll())
        assertEquals(Settlement.Collected(OTHER_TX, LEDGER, CONTRIBUTION), received().settlement)
        assertEquals("con la misma cuenta", List(3) { accounts.created.single() }, sentByPhone().map { it.signer })
        assertEquals("dejándole tiempo", 4_000L, currentTime)

        disk.entries.clear()
        chain.records.clear()
        chain.simulateReturns("status", status())
        chain.onSubmit("redeem") { _, _ -> blind }
        assertEquals("y si no la ve nunca, se deja para luego", true, settler().accepting().settleAll())
        assertEquals(6 to 2, sentByPhone().size to accounts.asked)
        assertEquals(Sending(phone.now, txHash = null, unanswered = true), received().sending)
    }

    /** Lo que no es de la cuenta del comercio lo explica mejor el relayer, que también ha mirado la firma. */
    @Test
    fun `si no lo cobra ninguno de los dos, se queda lo que dijo el relayer`() = runTest {
        chain.simulateReturns("status", status())
        val broken = listOf(
            ChainFailure.Host("Crypto", "la firma no vale"), ChainFailure.Rejected("no se aceptó"), ChainFailure.Malformed("no se entiende"),
            contractError(608, PocketFixtures.POCKET),
        )
        for (why in broken) {
            disk.entries.clear()
            chain.onSimulate("redeem") { ChainResult.Failed(why) }
            relayer = { error(422, "ENVELOPE_REJECTED") }
            settler().accepting().settleAll()
            assertEquals("$why", RaizErrorCode.ENVELOPE_INVALID to null, received().run { problem to sending })

            relayer = { throw IOException("sin relayer") }
            settler().settleAll()
            assertEquals("$why", null to Sending(phone.now, txHash = null, unanswered = true), received().run { problem to sending })
        }
    }

    /** [TM-PKT-59] El relayer dio error, pero el sobre ya estaba cobrado: por él o por otro. */
    @Test
    fun `antes de cambiar de camino se lee el bolsillo`() = runTest {
        accounts.isUp = true
        chain.simulateReturns("status", status())
        relayer = {
            collectedOnChain(first, OTHER_TX)
            error(503, "TX_TIMEOUT")
        }
        assertEquals(false, settler().accepting().settleAll())
        assertEquals(Settlement.Collected(OTHER_TX, LEDGER, CONTRIBUTION), received().settlement)
        assertEquals("no hacía falta otro envío", 0 to 0, accounts.asked to sentByPhone().size)
    }

    /** El cobro del relayer entra mientras se crea la cuenta, o se adelanta otro teléfono. */
    @Test
    fun `si otro lo cobra antes, el envio de este telefono falla y el pago sale cobrado`() = runTest {
        accounts.isUp = true
        chain.simulateReturns("status", status())
        chain.onSubmit("redeem") { _, _ ->
            collectedOnChain(first, TX)
            ChainResult.Failed(contractError(608, PocketFixtures.POCKET))
        }
        assertEquals(false, settler().accepting().settleAll())
        assertEquals(Settlement.Collected(TX, LEDGER, CONTRIBUTION), received().settlement)
        assertNull(received().problem)
    }

    /** [TM-PKT-244] El hash se anota antes de enviar: con él se sabe después qué pasó, aunque la app se cierre. */
    @Test
    fun `mientras no se sepa si su envio entro, no se manda otro por ningun camino`() = runTest {
        accounts.isUp = true
        // El minuto se cuenta desde que se firma, y no desde que se le pidió al relayer.
        accounts.before = { phone.now += 30_000 }
        relayer = {
            phone.now += 30_000
            throw IOException("sin relayer")
        }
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
        assertEquals(listOf(0) to 1, posted to sentByPhone().size)
        phone.now += 1
        settler().settleAll()
        assertEquals("pasado un minuto ya no puede entrar", listOf(0, 0) to 2, posted to sentByPhone().size)
        assertEquals("y el segundo sale de otra cuenta", 2, accounts.created.toSet().size)

        collectedOnChain(first, TX)
        assertEquals("había entrado el primero", false, settler().settleAll())
        assertEquals(Settlement.Collected(TX, LEDGER, CONTRIBUTION), received().settlement)
    }

    /** [TM-PKT-215] */
    @Test
    fun `quedarse sin red a mitad no es un problema del pago`() = runTest {
        val noSignal = ChainFailure.Network("se fue la señal")
        fun signalGoes() = chain.onSimulate("status") { ChainResult.Failed(noSignal) }
        val moments = mapOf<String, () -> Unit>(
            "al mandárselo al relayer" to {
                relayer = {
                    signalGoes()
                    throw IOException("se fue la señal")
                }
            },
            "al enviarlo desde aquí" to {
                relayer = { throw IOException("sin relayer") }
                chain.onSubmit("redeem") { _, _ ->
                    signalGoes()
                    ChainResult.Failed(noSignal)
                }
            },
        )
        accounts.isUp = true
        for ((moment, cut) in moments) {
            disk.entries.clear()
            chain.simulateReturns("status", status())
            cut()
            assertEquals(moment, true, settler().accepting().settleAll())
            assertEquals(moment, ReceivedEnvelope(first, phone.now, sending = Sending(phone.now, txHash = null, unanswered = true)), received())
        }
        assertEquals("sin señal no se pide ninguna cuenta", 1, accounts.asked)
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
        accounts.isUp = true
        chain.submitPending("redeem", TX)
        repeat(2) { assertEquals(true, settler.settleAll()) }
        assertEquals("y por aquí", listOf(0, 0, 0) to 1, posted to sentByPhone().size)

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

    /**
     * [TM-PKT-262] Con la clave de los recibos robada se firma el recibo de un bolsillo que no existe, y sin señal se acepta. Hasta el
     * final de su plazo puede que solo falte que se vea. Después no lo va a cobrar nadie, y hay que decirlo.
     */
    @Test
    fun `un pago de un bolsillo que la red no conoce se cierra al acabar su plazo, y no antes`() = runTest {
        val end = first.receipt.redeemUntil
        chain.simulateFails("status", 601, POCKET)
        val settler = settler()
        settler.accept(first, first.receipt.level)
        var ledger: ChainResult<Long> = ChainResult.Ok(end - 1)
        chain.onLatestLedger = { ledger }
        assertEquals("puede que falte que se vea", true, settler.settleAll())
        assertEquals(RaizErrorCode.POCKET_NOT_FOUND to null, received().run { problem to settlement })

        ledger = ChainResult.Failed(ChainFailure.Network("sin red"))
        assertEquals("no se sabe qué ledger es", true, settler.settleAll())
        assertNull(received().settlement)

        ledger = ChainResult.Ok(end)
        assertEquals("no queda nada que intentar", false, settler.settleAll())
        assertEquals(Settlement.Void(OnlineCheck.Reason.EXPIRED), received().settlement)
        assertEquals("ni se manda", emptyList<Int>() to 0, posted to sentByPhone().size)
    }

    /** Con señal se acepta un pago aunque traiga un recibo inventado, y entonces su plazo no quiere decir nada. */
    @Test
    fun `si el recibo no se comprobo, su plazo no cierra el pago`() = runTest {
        chain.simulateFails("status", 601, POCKET)
        chain.onLatestLedger = { ChainResult.Ok(first.receipt.redeemUntil + 1) }
        val settler = settler()
        settler.accept(first, level = null)
        assertEquals(true, settler.settleAll())
        assertNull(received().settlement)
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
        accounts.isUp = true
        chain.submitPending("redeem", TX)
        val settler = settler().accepting()
        settler.settleAll()
        val ids = listOf(first.envelope.merchant, first.pocketId, first.contract, Envelopes.digest(first), first.signature, accounts.created.single())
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
