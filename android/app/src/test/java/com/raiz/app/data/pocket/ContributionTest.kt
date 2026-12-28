package com.raiz.app.data.pocket

import com.raiz.app.data.chain.ChainFailure
import com.raiz.app.data.chain.ChainResult
import com.raiz.app.data.chain.FakeContractInvoker
import com.raiz.app.data.chain.FakeContractInvoker.Companion.contractError
import com.raiz.app.data.chain.PocketClient
import com.raiz.app.data.chain.PoolClient
import com.raiz.app.data.chain.ScRead
import com.raiz.app.data.chain.ScWrite
import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.chain.V2Fixtures.MERCHANT
import com.raiz.app.data.chain.V2Fixtures.OTHER_MERCHANT
import com.raiz.app.data.chain.V2Fixtures.PAYER
import com.raiz.app.data.chain.V2Fixtures.POOL
import com.raiz.app.data.chain.V2Fixtures.arr
import com.raiz.app.data.chain.V2Fixtures.obj
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.pocket.PocketFixtures.text
import java.io.File
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** El aporte que calcula el teléfono al pagar sin señal: que sea el del contrato, y que nada más use esa cuenta. */
class ContributionTest {
    private val fake = FakeContractInvoker()
    private val check = ContributionCheck(
        PocketClient(fake, V2Fixtures.source, PocketFixtures.source),
        PoolClient(fake, V2Fixtures.source),
        PocketFixtures.source,
    )

    /** [TM-PKT-37] Los de `contributions` los cobró el contrato de verdad, y están elegidos para que falle otra cuenta. */
    @Test
    fun `el aporte es el de los vectores del contrato`() {
        val charged = PocketFixtures.contract.arr("contributions").map { it.jsonObject }
        assertTrue(charged.size > 5)
        for (vector in charged) {
            assertEquals(vector.text("amount"), vector.text("contribution").toLong(), Contribution.of(vector.text("amount").toLong()))
        }
        val redeemed = PocketFixtures.valid("account_with_contribution")
        assertEquals(PocketFixtures.call("redeem").text("returns").toLong(), Contribution.of(redeemed.text("amount").toLong()))
    }

    @Test
    fun `un monto enorme falla en vez de dar otra cifra`() {
        assertThrows(ArithmeticException::class.java) { Contribution.of(Long.MAX_VALUE) }
    }

    /**
     * [TM-PKT-38] En el pago con señal el aporte se pregunta al contrato (CLAUDE.md). Para usarlo en otro sitio hay que
     * tocar esta lista. Busca el nombre: una cuenta escrita a mano en otra pantalla no la ve.
     */
    @Test
    fun `solo calcula el aporte el pago sin señal`() {
        val root = File("src/main/java/com/raiz/app")
        val sources = root.walkTopDown().filter { it.extension == "kt" }.toList()
        assertTrue(sources.size > 100)
        fun using(name: String) = sources
            .filter { Regex("\\b$name\\b").containsMatchIn(it.readText().withoutComments()) }
            .map { it.relativeTo(root).invariantSeparatorsPath }
            .toSet()
        assertEquals(setOf("data/pocket/Contribution.kt", "ui/pocket/OfflinePayViewModel.kt"), using("Contribution"))
        val others = using("estimatedContribution").filterNot { it.startsWith("data/pocket/") || it.startsWith("ui/pocket/") }
        assertEquals(emptyList<String>(), others)
    }

    private fun String.withoutComments(): String = replace(Regex("""/\*.*?\*/|//[^\n]*""", RegexOption.DOT_MATCHES_ALL), "")

    // ── Con señal ───────────────────────────────────────────────────────────────────────────

    /** Lo que contesta el `config` de cada contrato. El de [silent] no contesta. */
    private fun answerConfig(
        pocketBps: Long = 200,
        poolBps: Long = 200,
        pocketPool: String = POOL,
        pocketAsset: String = V2Fixtures.ASSET,
        silent: String? = null,
    ) = fake.onSimulate("config") { call ->
        val pocket = mapOf(
            "admin" to ScWrite.address(V2Fixtures.ADMIN),
            "asset" to ScWrite.address(pocketAsset),
            "contribution_bps" to ScWrite.u32(pocketBps),
            "pool" to ScWrite.address(pocketPool),
        )
        val pool = V2Fixtures.exported("pool").structs.getValue("PoolConfig")
            .associate { it.name to V2Fixtures.sample(it.type, "pool") } + ("contribution_bps" to ScWrite.u32(poolBps))
        when (call.contractId) {
            silent -> ChainResult.Failed(ChainFailure.Network("sin red"))
            PocketFixtures.POCKET -> ChainResult.Ok(V2Fixtures.structValue(pocket))
            else -> ChainResult.Ok(V2Fixtures.structValue(pool))
        }
    }

    private fun codeOf(result: RaizResult<*>): RaizErrorCode? = (result as? RaizResult.Error)?.code

    /** [TM-PKT-39] */
    @Test
    fun `si un contrato cobra otro porcentaje, no se firma con aporte`() = runTest {
        answerConfig()
        assertEquals(RaizResult.Success(Unit), check.rate())
        for ((pocketBps, poolBps) in listOf(100L to 200L, 200L to 100L, 100L to 100L, 201L to 201L)) {
            answerConfig(pocketBps = pocketBps, poolBps = poolBps)
            assertEquals("$pocketBps y $poolBps", RaizErrorCode.CONTRIBUTION_CHANGED, codeOf(check.rate()))
        }
    }

    @Test
    fun `un contrato que paga por otro Pool o con otro activo apaga el pago sin señal`() = runTest {
        answerConfig(pocketPool = V2Fixtures.BLEND_POOL)
        assertEquals(RaizErrorCode.OFFLINE_PAYMENTS_OFF, codeOf(check.rate()))
        answerConfig(pocketAsset = V2Fixtures.BLEND_POOL)
        assertEquals(RaizErrorCode.OFFLINE_PAYMENTS_OFF, codeOf(check.rate()))
    }

    /** Que la red no conteste no quiere decir que el porcentaje cambiara. */
    @Test
    fun `sin respuesta de la red no se dice que cambio`() = runTest {
        for (contract in listOf(PocketFixtures.POCKET, POOL)) {
            answerConfig(silent = contract)
            assertEquals(contract, RaizErrorCode.NETWORK_ERROR, codeOf(check.rate()))
        }
    }

    /** [TM-PKT-40] Se pregunta por un monto que hay que redondear: 259 999 999 × 2 % no es un número entero. */
    @Test
    fun `antes de abrir, el Pool cobraria lo mismo que calcula la app`() = runTest {
        val cap = PocketFixtures.terms.cap
        answerConfig()
        fake.simulateReturns("pay_merchant", ScWrite.i128(5_199_999L))
        assertEquals(RaizResult.Success(Unit), check.beforeOpening(PAYER, listOf(MERCHANT), cap))
        val asked = fake.calls.last()
        assertEquals("pay_merchant", asked.function)
        val sent = asked.args.map { it.value }
        val expected = listOf(ScWrite.address(PAYER), ScWrite.address(MERCHANT), ScWrite.i128(cap - 1), ScWrite.bool(true))
        assertTrue(sent.size == expected.size && sent.zip(expected).all { (a, b) -> V2Fixtures.same(a, b) })

        for (other in listOf(5_199_998L, 5_200_000L, 0L)) {
            fake.simulateReturns("pay_merchant", ScWrite.i128(other))
            assertEquals("$other", RaizErrorCode.CONTRIBUTION_CHANGED, codeOf(check.beforeOpening(PAYER, listOf(MERCHANT), cap)))
        }
    }

    @Test
    fun `antes de abrir, un fallo que no es del aporte se cuenta como es`() = runTest {
        answerConfig()
        fake.simulateFails("pay_merchant", 10, V2Fixtures.ASSET)
        assertEquals(RaizErrorCode.INSUFFICIENT_BALANCE, codeOf(check.beforeOpening(PAYER, listOf(MERCHANT), 260_000_000L)))
        fake.simulateFails("pay_merchant", 106, POOL)
        val once = fake.calls.count { it.function == "pay_merchant" }
        assertEquals(RaizErrorCode.INVALID_AMOUNT, codeOf(check.beforeOpening(PAYER, listOf(MERCHANT, OTHER_MERCHANT), 260_000_000L)))
        assertEquals("con otro comercio saldría lo mismo", once + 1, fake.calls.count { it.function == "pay_merchant" })
        // Y si el porcentaje ya no es el 2 %, ni se pregunta.
        answerConfig(poolBps = 100)
        val before = fake.calls.size
        assertEquals(RaizErrorCode.CONTRIBUTION_CHANGED, codeOf(check.beforeOpening(PAYER, listOf(MERCHANT), 260_000_000L)))
        assertTrue(fake.calls.drop(before).all { it.function == "config" })
    }

    /** [TM-PKT-162] Uno solo dejaría a todo el mundo sin poder separar dinero. */
    @Test
    fun `si un comercio ya no puede cobrar, se pregunta por otro`() = runTest {
        answerConfig()
        val reasons = listOf(104L to POOL, 13L to V2Fixtures.ASSET, 11L to V2Fixtures.ASSET, 6L to V2Fixtures.ASSET, 10L to V2Fixtures.ASSET)
        for ((number, contract) in reasons) {
            fake.onSimulate("pay_merchant") { call ->
                val merchant = ScRead.address(call.args.single { it.name == "merchant" }.value, "merchant")
                if (merchant == OTHER_MERCHANT) ChainResult.Ok(ScWrite.i128(5_199_999)) else ChainResult.Failed(contractError(number, contract))
            }
            assertEquals("$number", RaizResult.Success(Unit), check.beforeOpening(PAYER, listOf(MERCHANT, OTHER_MERCHANT), 260_000_000))
            assertTrue("$number", check.beforeOpening(PAYER, listOf(MERCHANT), 260_000_000) is RaizResult.Error)
        }
        assertEquals("sin comercios", RaizErrorCode.MERCHANT_NOT_FOUND, codeOf(check.beforeOpening(PAYER, emptyList(), 260_000_000)))
    }
}
