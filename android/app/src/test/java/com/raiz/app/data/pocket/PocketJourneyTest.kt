package com.raiz.app.data.pocket

import com.raiz.app.data.chain.FakeContractInvoker
import com.raiz.app.data.chain.FakeSigner
import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.pocket.PayerWorld.Companion.CAP
import com.raiz.app.data.pocket.PayerWorld.Companion.codeOf
import com.raiz.app.data.pocket.PayerWorld.Companion.ok
import com.raiz.app.data.wallet.WalletSigner
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import org.junit.runners.Parameterized.Parameters

/**
 * El recorrido entero con dos teléfonos sobre la misma red de mentira: uno separa dinero y paga sin señal, el otro cobra, y lo que
 * sobra vuelve. Las dos apps se cierran después de cada paso, así que lo que no esté guardado se pierde. Con teléfonos de verdad y
 * testnet se hace aparte, con el guion de `docs/checklist-offline.md`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(Parameterized::class)
class PocketJourneyTest(payWith: Wallet, collectWith: Wallet, private val answers: Boolean) {
    enum class Wallet { SEED, PASSKEY }

    private val world = PayerWorld()
    private val payer = if (payWith == Wallet.SEED) world.seed else world.passkey
    private val shop = MerchantPhone(
        world,
        if (collectWith == Wallet.SEED) WalletSigner.Account(FakeSigner(V2Fixtures.MERCHANT))
        else WalletSigner.SmartAccount(Envelopes.passkeyMerchant.envelope.merchant) { throw AssertionError("cobrar no pide la huella") },
    )

    /** El de alguien que pasaba por ahí, con señal. */
    private val helper = MerchantPhone(world, WalletSigner.Account(FakeSigner(V2Fixtures.OTHER_MERCHANT)))

    /** [TM-PKT-228] También cuando la red hace cada cosa y la respuesta se pierde. */
    @Test
    fun `abrir, pagar, cobrar y reembolsar con dobles`() = runTest {
        world.signedIn = payer
        world.contract.balance = HAD
        world.contract.merchants += shop.address
        world.contract.silent = !answers

        // Con señal se separa el dinero de cuatro pagos, y llegan sus recibos.
        val quote = ok(world.app.opener.quote(payer.address, CAP, count = 4))
        assertEquals(1_060_800_000L, quote.locked)
        val opened = ok(world.app.opener.open(payer, null, CAP, count = 4, quote.locked))
        assertEquals("sin respuesta no se da por abierto", if (answers) PocketStage.OPEN else PocketStage.OPENING, opened.stage)
        world.reopen()
        assertEquals(opened, pocket())
        withSignal(world.app.sync)
        world.reopen()
        assertEquals(PocketStage.READY to AttestationLevel.B, pocket().run { stage to level })
        withSignal(shop.app.sync)
        shop.reopen()

        // Tres horas después, sin señal en ninguno de los dos, se hacen tres pagos. El comercio no llega a escanear el último.
        shop.hasSignal = false
        passes(ledgers = 3 * 720L)
        val talked = talked()
        val qrs = listOf(pay(125_000_000, contribute = true), pay(32_000_000, contribute = false), pay(50_000_000, contribute = true))
        qrs.take(2).forEach { accept(it) }
        assertEquals("los dos se bastan solos", talked, talked())

        // El segundo lo cobra otra persona para el comercio, y no se queda con nada.
        val another = helper.scan(qrs[1]) as Reading.Another
        val helped = ok(helper.app.settler.settleForAnother(another.envelope.container))
        assertEquals("sin aporte", 0L, (helped as Settlement.Collected).contribution)
        assertEquals(emptyMap<String, String>(), helper.disk.entries)

        // Vuelve la señal del comercio, y la app cobra sola lo que falta.
        shop.hasSignal = true
        withSignal(shop.app.sync)
        shop.reopen()
        val sales = shop.received().associate { it.container.envelope.amount to (it.settlement as Settlement.Collected) }
        assertEquals(mapOf(125_000_000L to 2_500_000L, 32_000_000L to 0L), sales.mapValues { it.value.contribution })
        assertEquals("los dos por el relayer", 2, world.asked.count { it == "/v1/envelopes" })
        assertEquals("cada uno se cobró una vez", setOf(0, 1), entry().paid.keys)
        val sent = world.chain.records.filterIsInstance<FakeContractInvoker.Submitted>().filter { it.call.function == "redeem" }
        assertEquals("ni el comercio ni quien ayuda pagaron nada", 0 to emptyList<Any>(), shop.accounts.asked + helper.accounts.asked to sent)

        // Vuelve la de quien paga. Hasta que pase el plazo, el tercero sigue siendo del comercio.
        withSignal(world.app.sync)
        world.reopen()
        assertEquals(listOf(sales[125_000_000L], sales[32_000_000L], null), sent().map { it.settlement })
        assertEquals(LEFT - 51_000_000, world.saved().of(payer.address).leftover(pocket()))
        assertEquals("todavía no", RaizErrorCode.REFUND_TOO_EARLY, codeOf(world.app.keeper.refund(payer, null, pocket())))

        // Pasa el plazo. Lo que nadie cobró vuelve, y el dinero cuadra.
        passes(ledgers = EnvelopeSigner.REDEEM_WINDOW)
        withSignal(world.app.sync)
        world.reopen()
        assertEquals(Settlement.Void(OnlineCheck.Reason.EXPIRED), sent().last().settlement)
        assertEquals("esas llaves ya no pagan nada", emptySet<String>(), world.keys.pocketIds)
        val back = world.app.keeper.refund(payer, null, pocket())
        if (answers) assertEquals(LEFT, ok(back)) else assertEquals(RaizErrorCode.OUTCOME_UNKNOWN, codeOf(back))
        withSignal(world.app.sync)
        world.reopen()
        assertEquals(PocketStage.REFUNDED to 0L, pocket().run { stage to locked })
        assertEquals(HAD - 125_000_000 - 2_500_000 - 32_000_000, world.contract.balance)

        // Esos QR ya no le sirven a nadie.
        assertTrue("es el que ya tiene", shop.scan(qrs[0]) is Reading.Known)
        assertTrue("ya se cobró", helper.scan(qrs[0]) is Reading.Paid)
        assertEquals(Reading.Refused(Refusal.REFUNDED), shop.scan(qrs[2]))

        val lines = world.log.lines + shop.log.lines + helper.log.lines
        val private = listOf(pocket().terms.pocketId, payer.address, shop.address, helper.address)
        assertEquals("ni el cobro, ni el relayer ni los recibos anotan de quién es nada", emptyList<String>(), lines.filter { line -> private.any { it in line } })
    }

    private suspend fun pocket(): SavedPocket = world.saved().pockets.single()

    private suspend fun entry() = world.contract.entries.getValue(pocket().terms.pocketId)

    private suspend fun sent(): List<SentEnvelope> = world.saved().sent.sortedBy { it.envelope.keyIndex }

    /** Aparta la llave, firma y enseña el QR. Entre un paso y otro, la app se cierra. */
    private suspend fun pay(amount: Long, contribute: Boolean): String {
        val prepared = ok(world.app.signer.prepare(pocket(), shop.address, "Café", amount, contribute))
        world.reopen()
        world.app.sync.follow(flowOf(false))
        ok(world.app.signer.sign(world.saved()[prepared.key] as SentEnvelope))
        world.reopen()
        return checkNotNull(pocket().container(world.saved()[prepared.key] as SentEnvelope)).encode()
    }

    /** El comercio lo escanea, lo comprueba solo y lo acepta. Después lo vuelve a escanear. */
    private suspend fun accept(qr: String) {
        val envelope = (shop.scan(qr) as Reading.Mine).envelope
        assertFalse(envelope.online)
        ok(shop.app.settler.accept(envelope.container, envelope.level, envelope.collectByMillis))
        shop.reopen()
        assertTrue("el mismo no paga otra venta", shop.scan(qr) is Reading.Known)
    }

    /** La app abierta un momento con señal: hace sola lo que tenga pendiente. */
    private fun TestScope.withSignal(sync: PocketSync) {
        val open = launch { sync.follow(flowOf(true)) }
        runCurrent()
        open.cancel()
    }

    /** Pasa el tiempo en la red y en los tres teléfonos, a cinco segundos por ledger. */
    private fun passes(ledgers: Long) {
        world.chain.ledger += ledgers
        for (phone in listOf(world.phone, shop.phone, helper.phone)) {
            phone.now += ledgers * 5_000
            phone.elapsed += ledgers * 5_000
        }
    }

    /** Cuánto se ha hablado con la red, desde los dos teléfonos, y con el relayer. */
    private fun talked() = Triple(world.chain.records.size, shop.antenna.tries, world.asked.size)

    companion object {
        const val HAD = 2_000_000_000L

        /** Lo separado, sin los dos pagos cobrados y su aporte. */
        const val LEFT = 1_060_800_000L - 127_500_000 - 32_000_000

        @JvmStatic
        @Parameters(name = "paga {0}, cobra {1}, contestan: {2}")
        fun parameters(): List<Array<Any>> = Wallet.entries.flatMap { payer ->
            Wallet.entries.flatMap { merchant -> listOf(true, false).map { answers -> arrayOf<Any>(payer, merchant, answers) } }
        }
    }
}
