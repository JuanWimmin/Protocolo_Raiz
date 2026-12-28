package com.raiz.app.data.pocket

import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.pocket.PayerWorld.Companion.codeOf
import com.raiz.app.data.pocket.PayerWorld.Companion.ok
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Un teléfono con señal cobra el pago que aceptó otro comercio, que no la tiene. */
class HelpCollectTest {
    private val world = PayerWorld()
    private val helper = MerchantPhone(world, world.seed)

    private suspend fun signed() = world.pay(world.ready()).second

    /** [TM-PKT-153] */
    @Test
    fun `se cobra para el otro comercio, sin guardar nada ni gastar nada de quien ayuda`() = runTest {
        val container = signed()
        val collected = ok(helper.app.settler.settleForAnother(container)) as Settlement.Collected
        assertEquals("el aporte que puso el contrato", 2_500_000L, collected.contribution)
        val (txHash, _) = world.contract.entries.getValue(container.pocketId).paid.getValue(0)
        assertEquals(txHash, collected.txHash)
        assertEquals("lo cobró el relayer", listOf("/v1/envelopes"), world.asked.filter { it == "/v1/envelopes" })
        assertEquals("aquí no queda nada", emptyMap<String, String>(), helper.disk.entries)

        assertEquals("pedirlo otra vez no lo cobra dos veces", RaizResult.Success(collected), helper.app.settler.settleForAnother(container))
        assertEquals(1, world.contract.entries.getValue(container.pocketId).paid.size)
    }

    /** [TM-PKT-156] Lo que cuenta es la red: el relayer pudo contestar tarde, o no contestar. */
    @Test
    fun `si el relayer no contesta se mira si se cobro`() = runTest {
        val container = signed()
        world.relayerIsUp = false
        assertEquals(RaizErrorCode.NETWORK_ERROR, codeOf(helper.app.settler.settleForAnother(container)))
        world.contract.collect(container)
        assertTrue(ok(helper.app.settler.settleForAnother(container)) is Settlement.Collected)
    }

    @Test
    fun `si no lo cobra se dice por que`() = runTest {
        val container = signed()
        world.insteadOfSettling = { world.refusal(429, "RATE_LIMITED") }
        assertEquals(RaizErrorCode.RATE_LIMITED, codeOf(helper.app.settler.settleForAnother(container)))
        world.insteadOfSettling = null
        world.chain.ledger = container.receipt.redeemUntil + 1
        assertEquals("se acabó el plazo", Settlement.Void(OnlineCheck.Reason.EXPIRED), ok(helper.app.settler.settleForAnother(container)))
    }

    /** El relayer dice que sí y la red aún no lo enseña: no es cobrado todavía. */
    @Test
    fun `enviado no es cobrado`() = runTest {
        val container = signed()
        world.insteadOfSettling = { world.paid("ab".repeat(32)) }
        assertEquals(RaizResult.Success(null), helper.app.settler.settleForAnother(container))
    }
}
