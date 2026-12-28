package com.raiz.app.data.pocket

import com.raiz.app.data.chain.ChainFailure
import com.raiz.app.data.chain.ChainResult
import com.raiz.app.data.chain.FakeContractInvoker.Submitted
import com.raiz.app.data.chain.ScRead
import com.raiz.app.data.chain.SmartAccountSubmission
import com.raiz.app.data.chain.TokenTransfer
import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.pocket.PayerWorld.Companion.CAP
import com.raiz.app.data.pocket.PayerWorld.Companion.codeOf
import com.raiz.app.data.pocket.PayerWorld.Companion.ok
import com.raiz.app.data.pocket.PocketFixtures.POCKET
import com.raiz.app.data.wallet.WalletSigner
import com.raiz.app.ui.pay.PayFixtures
import com.soneso.stellar.sdk.StrKey
import com.soneso.stellar.sdk.scval.Scv
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Separar el dinero. Lo que se prueba es que se separe una vez, lo que se enseñó, y solo si después va a servir para pagar. */
class PocketOpenerTest {
    private val world = PayerWorld()
    private val opener get() = world.app.opener

    private fun openings() = world.chain.calls.filter { it.function == "open" }

    /** Nada quedó a medias: ni dinero separado, ni bolsillo guardado, ni nada enviado. */
    private suspend fun assertNothingHappened(why: String) {
        assertEquals(why, emptyMap<String, Any>(), world.contract.entries)
        assertEquals(why, emptyList<SavedPocket>(), world.saved().pockets)
        assertTrue(why, world.kit.calls.isEmpty() && world.chain.records.none { it is Submitted })
    }

    // ── Antes ───────────────────────────────────────────────────────────────────────────────

    /** [TM-PKT-96] */
    @Test
    fun `cuanto se separa lo dice el contrato, sin crear llaves ni guardar nada`() = runTest {
        assertEquals(OpeningQuote(265_200_000, enough = true), ok(opener.quote(V2Fixtures.PAYER, CAP, 1)))
        assertEquals(OpeningQuote(1_326_000_000, enough = true), ok(opener.quote(V2Fixtures.PAYER, CAP, 5)))
        val keys = openings().last().args.single { it.name == "public_keys" }.value
        assertEquals("una llave por pago", 5, ScRead.vec(keys, "public_keys").size)
        assertEquals(emptySet<String>(), world.keys.pocketIds)
        assertNothingHappened("solo es una pregunta")
    }

    @Test
    fun `sin saldo para todos se dice cuanto haria falta, y sin saldo para uno, que no alcanza`() = runTest {
        world.contract.balance = 600_000_000
        assertEquals(OpeningQuote(1_326_000_000, enough = false), ok(opener.quote(V2Fixtures.PAYER, CAP, 5)))
        assertEquals(OpeningQuote(530_400_000, enough = true), ok(opener.quote(V2Fixtures.PAYER, CAP, 2)))
        world.contract.balance = 100_000_000
        assertEquals(RaizErrorCode.INSUFFICIENT_BALANCE, codeOf(opener.quote(V2Fixtures.PAYER, CAP, 5)))
    }

    /** [TM-PKT-97] Con el dinero ya separado, enterarse sería esperar tres días para recuperarlo. */
    @Test
    fun `si despues no serviria para pagar, no se separa nada`() = runTest {
        val receiptKey = world.deployment.receiptKeys.single()
        val reasons = mapOf<String, Pair<RaizErrorCode, PayerWorld.() -> Unit>>(
            "el relayer no atiende el pago sin señal" to (RaizErrorCode.OFFLINE_PAYMENTS_OFF to { served = null }),
            "el relayer atiende otro contrato" to
                (RaizErrorCode.OFFLINE_PAYMENTS_OFF to { served = """{"contract":"${V2Fixtures.POOL}","receiptKey":"$receiptKey"}""" }),
            "firma los recibos con otra clave" to
                (RaizErrorCode.OFFLINE_PAYMENTS_OFF to { served = """{"contract":"$POCKET","receiptKey":"${V2Fixtures.SIGNER}"}""" }),
            "el relayer no contesta" to (RaizErrorCode.NETWORK_ERROR to { relayerIsUp = false }),
            "los contratos cobran otro aporte" to (RaizErrorCode.CONTRIBUTION_CHANGED to { contract.bps = 300 }),
            "el teléfono no sirve" to (RaizErrorCode.PHONE_NOT_SUPPORTED to { keys.phoneIsGood = false }),
            "no hay a quién pagar" to
                (RaizErrorCode.MERCHANT_NOT_FOUND to { chain.simulateReturns("list_merchants", Scv.toVec(emptyList())) }),
        )
        for ((why, reason) in reasons) {
            val (code, change) = reason
            val world = PayerWorld().apply(change)
            assertEquals(why, code, codeOf(world.app.opener.check(world.passkey.address, CAP)))
            assertEquals(why, code, codeOf(world.app.opener.open(world.passkey, null, CAP, 1, 265_200_000)))
            assertEquals(why, emptyList<SavedPocket>(), world.saved().pockets)
            assertTrue(why, world.kit.calls.isEmpty())
        }
    }

    /** [TM-PKT-160] Una pregunta por comercio: con una lista larga no se pregunta por todos. */
    @Test
    fun `si ningun comercio puede cobrar no se separa nada, y no se pregunta por todos`() = runTest {
        val many = (1..7).map { PayFixtures.merchant(StrKey.encodeContract(ByteArray(32) { _ -> it.toByte() })) }
        world.chain.simulateReturns("list_merchants", Scv.toVec(many))
        world.chain.simulateFails("pay_merchant", 13, V2Fixtures.ASSET)
        assertEquals(RaizErrorCode.NO_TRUSTLINE, codeOf(opener.open(world.passkey, null, CAP, 1, 265_200_000)))
        assertEquals(5, world.chain.calls.filter { it.function == "pay_merchant" }.map { it.text() }.toSet().size)
        assertEquals("la lista queda guardada igual", 7, world.merchants.saved.getValue(V2Fixtures.TERRITORY).size)
        assertNothingHappened("no serviría para pagar")
    }

    @Test
    fun `al comprobar queda guardada la lista de comercios, para elegir uno sin señal`() = runTest {
        assertEquals(Unit, ok(opener.check(V2Fixtures.PAYER, CAP)))
        assertEquals(listOf(V2Fixtures.MERCHANT), world.merchants.saved.getValue(V2Fixtures.TERRITORY).map { it.address })
    }

    // ── Abrir ───────────────────────────────────────────────────────────────────────────────

    /** [TM-PKT-98] Para los dos tipos de wallet. */
    @Test
    fun `antes de mandarlo ya esta guardado, y solo se firma lo que se enseño`() = runTest {
        for (wallet in listOf<WalletSigner>(world.passkey, world.seed)) {
            val opened = ok(opener.open(wallet, null, CAP, 2, locked = 530_400_000))
            assertEquals(PocketStage.OPEN, opened.stage)
            assertEquals(wallet.address to 530_400_000L, opened.owner to opened.locked)
            assertEquals(opened, world.saved().pockets.single { it.owner == wallet.address })
            assertEquals(opened.terms, world.contract.entries.getValue(opened.terms.pocketId).terms)

            val sent = if (wallet == world.passkey) world.kit.calls.single() else openings().last()
            assertEquals(listOf(TokenTransfer(V2Fixtures.ASSET, wallet.address, POCKET, 530_400_000)), sent.shown)
        }
        // Lo guardado antes de mandar es lo que queda si la app se cierra en ese momento.
        var onDisk = emptyList<PocketStage>()
        world.kit.answer = {
            onDisk = runBlocking { ok(PocketStore(world.disk).read()).pockets.map { it.stage } }
            SmartAccountSubmission.Unknown("se cerró")
        }
        opener.open(world.passkey, null, CAP, 1, 265_200_000)
        assertEquals(1, onDisk.count { it == PocketStage.OPENING })
    }

    @Test
    fun `si no salio, no queda nada`() = runTest {
        val refusals = mapOf(
            RaizErrorCode.PASSKEY_CANCELLED to ChainFailure.Cancelled("la persona cerró el diálogo"),
            RaizErrorCode.PAYMENT_CHANGED to ChainFailure.NotAsShown("el contrato pide otra cosa"),
            RaizErrorCode.NETWORK_ERROR to ChainFailure.Network("sin red"),
        )
        for ((code, failure) in refusals) {
            world.kit.answer = { SmartAccountSubmission.Failed(failure) }
            assertEquals(code, codeOf(opener.open(world.passkey, null, CAP, 1, 265_200_000)))
            assertEquals("$code", emptyList<SavedPocket>(), world.saved().pockets)
        }
        world.disk.full = true
        world.contract.answer(world.kit)
        assertEquals(RaizErrorCode.OFFLINE_NOT_SAVED, codeOf(opener.open(world.passkey, null, CAP, 1, 265_200_000)))
        assertEquals("sin guardarlo no se separa", emptyMap<String, Any>(), world.contract.entries)
    }

    /** [TM-PKT-161] Un error diría que no se separó nada, y el bolsillo que tiene el dinero se olvidaría. */
    @Test
    fun `si entro y no se pudo anotar, el bolsillo no se olvida`() = runTest {
        for (wallet in listOf<WalletSigner>(world.passkey, world.seed)) {
            world.contract.onOpen = { world.disk.full = true }
            val saved = ok(opener.open(wallet, null, CAP, 1, 265_200_000))
            assertEquals("el dinero está separado", wallet.address, world.contract.entries.getValue(saved.terms.pocketId).payer)
            assertEquals("lo último que se pudo guardar", PocketStage.OPENING, saved.stage)

            world.disk.full = false
            world.contract.onOpen = {}
            world.reopen()
            world.app.keeper.refresh()
            assertEquals("la red lo aclara", PocketStage.READY, world.saved().pockets.single { it.key == saved.key }.stage)
        }
    }

    // ── No se sabe si salió ─────────────────────────────────────────────────────────────────

    /** [TM-PKT-99] Con otro identificador el dinero se separaría dos veces. */
    @Test
    fun `una apertura sin respuesta se repite con los mismos datos, y se separa una vez`() = runTest {
        for (entered in listOf(true, false)) for (wallet in listOf<WalletSigner>(world.passkey, world.seed)) {
            world.contract.entries.clear()
            world.contract.silent = entered
            world.contract.lost = !entered
            val doubtful = ok(opener.open(wallet, null, CAP, 1, 265_200_000))
            assertEquals("no se da por abierto", PocketStage.OPENING, doubtful.stage)

            world.contract.silent = false
            world.contract.lost = false
            world.reopen()
            val opened = ok(opener.resume(wallet, null, world.saved().pockets.single { it.key == doubtful.key }))
            assertEquals("$entered", PocketStage.OPEN, opened.stage)
            assertEquals("$entered", listOf(doubtful.terms), world.contract.entries.values.map { it.terms })
        }
    }

    @Test
    fun `un fallo al repetir no borra lo que quiza entro`() = runTest {
        world.contract.lost = true
        val doubtful = ok(opener.open(world.passkey, null, CAP, 1, 265_200_000))
        world.contract.lost = false
        world.kit.answer = { SmartAccountSubmission.Failed(ChainFailure.Cancelled("cerró el diálogo")) }
        assertEquals(RaizErrorCode.PASSKEY_CANCELLED, codeOf(opener.resume(world.passkey, null, doubtful)))
        assertEquals(listOf(doubtful), world.saved().pockets)

        world.chain.onSimulate("open") { ChainResult.Failed(ChainFailure.Network("sin red")) }
        assertEquals(RaizErrorCode.NETWORK_ERROR, codeOf(opener.resume(world.passkey, null, doubtful)))
        assertEquals(listOf(doubtful), world.saved().pockets)
    }

    /** Los datos de una apertura en camino los ve cualquiera. Si otra cuenta los usa antes, la nuestra ya no entra. */
    @Test
    fun `si otra cuenta abrio con ese identificador, no se separo nada y se empieza de nuevo`() = runTest {
        world.contract.lost = true
        val doubtful = ok(opener.open(world.passkey, null, CAP, 1, 265_200_000))
        world.contract.lost = false
        world.contract.entries[doubtful.terms.pocketId] = FakePocketContract.Entry(V2Fixtures.SIGNER, doubtful.terms, 265_200_000)
        assertEquals(RaizErrorCode.POCKET_ID_TAKEN, codeOf(opener.resume(world.passkey, null, doubtful)))
        assertEquals(emptyList<SavedPocket>(), world.saved().pockets)
    }
}
