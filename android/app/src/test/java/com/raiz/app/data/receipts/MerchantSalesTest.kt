package com.raiz.app.data.receipts

import com.raiz.app.data.chain.ContractEvent
import com.raiz.app.data.chain.FakeContractInvoker
import com.raiz.app.data.chain.LedgerEvent
import com.raiz.app.data.chain.PaymentVectors
import com.raiz.app.data.chain.PoolClient
import com.raiz.app.data.chain.ScWrite
import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.chain.V2Fixtures.MERCHANT
import com.raiz.app.data.chain.V2Fixtures.POOL
import com.raiz.app.data.model.RaizResult
import com.raiz.app.ui.pay.PayFixtures
import com.soneso.stellar.sdk.xdr.toXdrBase64
import java.time.Instant
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Cobros v2 (C7): los `payment_v2` del comercio; lo cobrado es la suma de los precios, sin el aporte. */
class MerchantSalesTest {

    private val fake = FakeContractInvoker()
    private val pool = PoolClient(fake, V2Fixtures.source)
    private val loader = MerchantSalesLoader(pool, PoolNames(pool))

    /** Los cinco casos de los vectores como eventos del barrido, del más antiguo al más reciente. */
    private val events: List<LedgerEvent<ContractEvent>> = PaymentVectors.cases.mapIndexed { i, case ->
        LedgerEvent(PaymentVectors.eventOf(case), id = "evento-$i", txHash = "%064x".format(i + 1), ledger = 1_000L + i, ledgerClosedAt = "2026-12-1${i}T10:00:00Z")
    }

    private suspend fun sales(): MerchantSales {
        val result = loader.load(MERCHANT)
        return (result as? RaizResult.Success)?.data ?: throw AssertionError("se esperaban los cobros: $result")
    }

    @Test
    fun theTotalIsTheSumOfPricesAndTheContributionIsShownApart() = runTest {
        PayFixtures.seed(fake)
        fake.eventsReturn(events, complete = true)
        val sales = sales()

        val prices = PaymentVectors.cases.sumOf { PaymentVectors.price(it) }
        assertEquals(184_000_099L, prices)
        assertEquals(prices, sales.totalStroops)
        assertEquals(2_840_001L, sales.cobros.sumOf { it.contribution })
        assertEquals(5, sales.cobros.size)
        // Del más reciente al más antiguo, con el hash de su transacción y el nombre del territorio.
        assertEquals(events.map { it.txHash }.reversed(), sales.cobros.map { it.txHash })
        assertTrue(sales.cobros.all { it.territoryName == PaymentVectors.territoryName })
        assertEquals(events.map { Instant.parse(it.ledgerClosedAt).toEpochMilli() }.reversed(), sales.cobros.map { it.atMillis })
        assertFalse(sales.incomplete)
    }

    @Test
    fun aSweepThatDidNotReachTheStartSaysTheListMayBeIncomplete() = runTest {
        PayFixtures.seed(fake)
        fake.eventsReturn(events.takeLast(2), complete = false)
        val sales = sales()

        assertTrue(sales.incomplete)
        assertEquals(PaymentVectors.cases.takeLast(2).sumOf { PaymentVectors.price(it) }, sales.totalStroops)
    }

    @Test
    fun theQueryFiltersByTheMerchantAndNotByThePayer() = runTest {
        fake.eventsReturn(emptyList())
        val sales = sales()
        assertEquals(0L, sales.totalStroops)

        val query = fake.records.filterIsInstance<FakeContractInvoker.EventsRead>().single().query
        assertEquals(POOL, query.contractId)
        assertEquals(
            listOf(ScWrite.symbol("payment_v2").toXdrBase64(), null, ScWrite.address(MERCHANT).toXdrBase64()),
            query.topics.map { it?.toXdrBase64() },
        )
        assertNull(query.startLedger)
    }
}
