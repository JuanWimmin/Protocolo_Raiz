package com.raiz.app.data.pocket

import android.content.ContextWrapper
import com.raiz.app.data.chain.ChainResult
import com.raiz.app.data.chain.FakeContractInvoker.Companion.contractError
import com.raiz.app.data.chain.V2Fixtures.ASSET
import com.raiz.app.data.chain.V2Fixtures.GOVERNANCE
import com.raiz.app.data.chain.V2Fixtures.MERCHANT
import com.raiz.app.data.chain.V2Fixtures.OTHER_MERCHANT
import com.raiz.app.data.chain.V2Fixtures.PAYER
import com.raiz.app.data.chain.V2Fixtures.POOL
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.model.UserRole
import com.raiz.app.data.pocket.MerchantStanding.CANNOT_RECEIVE
import com.raiz.app.data.pocket.MerchantStanding.CONFIRMED
import com.raiz.app.data.pocket.MerchantStanding.NOT_A_MERCHANT
import com.raiz.app.data.pocket.MerchantStanding.UNKNOWN
import com.raiz.app.data.stellar.DeploymentsLoader
import com.raiz.app.data.stellar.HorizonStream
import com.raiz.app.ui.pay.PayFixtures
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** Si la cuenta de este teléfono puede cobrar pagos sin señal: lo dice la red, y sin ella vale lo último que dijo. */
class MerchantCheckTest {
    private val world = PayerWorld()
    private val shop = MerchantPhone(world)

    private suspend fun saved(address: String = MERCHANT) = shop.app.merchants.saved(address)

    private suspend fun ask(address: String = MERCHANT) = shop.app.merchants.ask(address)

    /** [TM-PKT-141] */
    @Test
    fun `lo que dijo la red vale despues sin señal, tambien con la app recien abierta`() = runTest {
        assertEquals("nunca se preguntó", UNKNOWN, saved())
        assertEquals(CONFIRMED, ask())
        shop.hasSignal = false
        shop.reopen()
        assertEquals(CONFIRMED, saved())
        assertEquals("y si no contesta, también", CONFIRMED, ask())
        assertEquals("de otra cuenta no dice nada", UNKNOWN, ask(OTHER_MERCHANT))
        assertEquals(ConfirmedMerchant(POOL, MERCHANT, shop.phone.now), PayerWorld.ok(shop.app.store.read()).confirmedMerchant(POOL, MERCHANT))
    }

    @Test
    fun `se guarda la hora de la ultima vez que lo dijo la red`() = runTest {
        ask()
        shop.phone.now += 60_000
        ask()
        assertEquals(shop.phone.now, PayerWorld.ok(shop.app.store.read()).confirmedMerchant(POOL, MERCHANT)?.atMillis)
    }

    /** [TM-PKT-142] Si no, sin señal seguiría aceptando ventas que nadie le va a pagar. */
    @Test
    fun `si la red dice que ya no puede cobrar, lo guardado no vale`() = runTest {
        ask()
        world.contract.merchants.clear()
        assertEquals(NOT_A_MERCHANT, ask())
        assertEquals(UNKNOWN, saved())

        world.contract.merchants += MERCHANT
        ask()
        shop.receives = false
        assertEquals("es un comercio, pero no puede recibir el USDC", CANNOT_RECEIVE, ask())
        assertEquals(UNKNOWN, saved())
    }

    /** [TM-PKT-237] La red ya dijo que no se le puede pagar. Sin señal, el teléfono aceptaría otra venta como si nada. */
    @Test
    fun `si un cobro falla por la cuenta, despues no se acepta otro sin señal`() = runTest {
        // Lo dice el relayer. Si no contesta, se lo dice el contrato a este teléfono.
        for (relayer in listOf(true, false)) for (problem in listOf(RaizErrorCode.MERCHANT_NOT_FOUND, RaizErrorCode.NO_TRUSTLINE)) {
            val phone = MerchantPhone(world)
            world.contract.merchants += MERCHANT
            world.contract.withoutUsdc.clear()
            world.relayerIsUp = true
            phone.connect()
            val pocket = world.ready(count = 2)
            val (accepted, next) = List(2) { world.pay(pocket).second }
            PayerWorld.ok(phone.app.settler.accept(accepted))

            if (problem == RaizErrorCode.MERCHANT_NOT_FOUND) {
                world.contract.merchants.clear()
            } else {
                phone.receives = false
                world.contract.withoutUsdc += MERCHANT
            }
            world.relayerIsUp = relayer
            phone.app.settler.settleAll()
            assertEquals(problem, phone.received().single().problem)

            phone.hasSignal = false
            assertEquals("$problem, relayer: $relayer", Reading.Refused(Refusal.UNCONFIRMED), phone.scan(next))
        }
    }

    /** [TM-PKT-240] Es lo más probable: Android corta el trabajo de fondo en cuanto se va la señal. */
    @Test
    fun `si la señal se va justo despues de ese fallo, tampoco se acepta otro`() = runTest {
        val cuts = mapOf<String, MerchantPhone.() -> Unit>(
            "al contestar el relayer" to {
                world.insteadOfSettling = {
                    hasSignal = false
                    world.refusal(422, "NO_TRUSTLINE")
                }
            },
            "al preguntar otra vez por la cuenta" to {
                world.insteadOfSettling = { world.refusal(422, "NO_TRUSTLINE") }
                horizon = { awaitCancellation() }
            },
            "al contestarle el contrato a este teléfono" to {
                world.insteadOfSettling = { world.refusal(503, "RPC_UNREACHABLE") }
                world.chain.onSimulate("redeem") {
                    hasSignal = false
                    ChainResult.Failed(contractError(13, ASSET))
                }
            },
        )
        for ((moment, cut) in cuts) {
            val phone = MerchantPhone(world)
            phone.connect()
            val pocket = world.ready(count = 2)
            val (accepted, next) = List(2) { world.pay(pocket).second }
            PayerWorld.ok(phone.app.settler.accept(accepted))

            phone.cut()
            val work = launch { phone.app.settler.settleAll() }
            runCurrent()
            work.cancelAndJoin()

            phone.hasSignal = false
            assertEquals(moment, Reading.Refused(Refusal.UNCONFIRMED), phone.scan(next))
        }
    }

    /** Un cobro que falla se repite cada poco: si ya no estaba confirmada, no hay nada que corregir. */
    @Test
    fun `solo se vuelve a preguntar por una cuenta que estaba confirmada`() = runTest {
        shop.app.merchants.recheck(MERCHANT)
        assertEquals(0, shop.antenna.tries)
        ask()
        shop.receives = false
        shop.app.merchants.recheck(MERCHANT)
        assertEquals(UNKNOWN, saved())
    }

    /** Lo pudo decir un servidor atrasado. */
    @Test
    fun `si al preguntar otra vez dice que si puede, sigue confirmada`() = runTest {
        ask()
        shop.app.merchants.recheck(MERCHANT)
        assertEquals(CONFIRMED, saved())
    }

    /** [TM-PKT-213] El registro solo se ofrece en Perfil a quien no es comercio, y la app recuerda qué es cada cuenta. */
    @Test
    fun `si la dieron de baja, la app deja de tenerla por comercio`() = runTest {
        world.chain.simulateFails("get_credential", 203L, GOVERNANCE)
        world.chain.simulateReturns("get_territory", PayFixtures.territoryValue)
        assertEquals(UserRole.MERCHANT, shop.app.roles.resolve(MERCHANT).role)
        world.contract.merchants.clear()
        assertEquals("lo recuerda", UserRole.MERCHANT, shop.app.roles.resolve(MERCHANT).role)
        ask()
        assertEquals(UserRole.TOURIST, shop.app.roles.resolve(MERCHANT).role)
    }

    @Test
    fun `con media respuesta no se decide nada`() = runTest {
        shop.receives = null
        assertEquals(UNKNOWN, ask())
        shop.receives = true
        ask()
        shop.receives = null
        assertEquals("sigue valiendo lo de antes", CONFIRMED, ask())
    }

    @Test
    fun `al volver la señal se pregunta por la wallet abierta, y sin wallet por ninguna`() = runTest {
        shop.app.merchants.refresh()
        assertEquals(CONFIRMED, saved())
        val closed = MerchantPhone(world, signer = null)
        closed.app.merchants.refresh()
        assertEquals(0, closed.antenna.tries)
    }

    /** Lo que se guardó con otro despliegue no dice nada de este. */
    @Test
    fun `lo que se sabe es de un Pool`() = runTest {
        shop.app.store.add(ConfirmedMerchant(PAYER, MERCHANT, atMillis = 1))
        assertEquals(UNKNOWN, saved())
    }

    /** Una wallet passkey no tiene cuenta en Horizon, y preguntarle por ella daría que no puede. */
    @Test
    fun `una wallet passkey recibe sin activar nada`() = runTest {
        // Sin contexto no puede preguntar nada.
        val horizon = HorizonStream(DeploymentsLoader(ContextWrapper(null)))
        assertEquals(RaizResult.Success(true), HorizonFundReceiver(horizon).canReceive(PAYER))
    }
}
