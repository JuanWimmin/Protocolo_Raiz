package com.raiz.app.privacy

import com.raiz.app.data.chain.EventQuery
import com.raiz.app.data.chain.FakeContractInvoker
import com.raiz.app.data.chain.PoolClient
import com.raiz.app.data.chain.RewardsClient
import com.raiz.app.data.chain.ScWrite
import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.chain.V2Fixtures.MERCHANT
import com.raiz.app.data.chain.V2Fixtures.PAYER
import com.raiz.app.data.chain.V2Fixtures.POOL
import com.raiz.app.data.chain.V2Fixtures.SIGNER
import com.raiz.app.data.chain.V2Fixtures.TERRITORY
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.receipts.ClassicPayments
import com.raiz.app.data.receipts.DeviceReceiptJournal
import com.raiz.app.data.receipts.JournalPayerHistory
import com.raiz.app.data.receipts.MemoryReceiptStorage
import com.raiz.app.data.receipts.MerchantSalesLoader
import com.raiz.app.data.receipts.PayerOverview
import com.raiz.app.data.receipts.PoolNames
import com.raiz.app.data.receipts.ReceiptJournalTest
import com.raiz.app.ui.pay.PayFixtures
import com.soneso.stellar.sdk.scval.Scv
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * C7: la wallet, el perfil y Cobros nunca piden a la red eventos filtrados por la dirección del
 * pagador (regla de privacidad 3). Se comprueba con lo que recibe la puerta falsa.
 */
class PayerHistoryQueriesTest {

    private val fake = FakeContractInvoker()
    private val pool = PoolClient(fake, V2Fixtures.source)
    private val journal = DeviceReceiptJournal(MemoryReceiptStorage()) { 0L }
    private val overview = PayerOverview(
        RewardsClient(fake, V2Fixtures.source),
        pool,
        JournalPayerHistory(journal),
        ClassicPayments { _, _ -> RaizResult.Success(emptyList()) },
        PoolNames(pool),
        MerchantSalesLoader(pool, PoolNames(pool)),
    )

    /** La consulta lleva [address] en alguno de sus temas. */
    private fun filtersBy(query: EventQuery, address: String): Boolean =
        query.topics.filterNotNull().any { address in PrivacyProbe.addresses(it) }

    @Test
    fun noPathOfTheWalletProfileOrCobrosAsksForEventsFilteredByThePayer() = runTest {
        PayFixtures.seed(fake)
        fake.simulateReturns("get_points", Scv.toUint64(1uL))
        fake.simulateReturns("get_pool_balance", PayFixtures.amount(1L))
        fake.simulateReturns("list_territories", Scv.toVec(listOf(ScWrite.bytes32(TERRITORY))))
        fake.eventsReturn(emptyList())

        // Una wallet semilla (G…) y una passkey (C…), con y sin pagos en el diario.
        for (payer in listOf(PAYER, SIGNER)) {
            overview.poolLine(payer)
            journal.record(payer, ReceiptJournalTest.receipt(1))
            overview.points(payer)
            overview.passport(payer)
            overview.poolLine(payer)
            overview.history(payer)
        }
        assertTrue("la wallet y el perfil no piden eventos", fake.records.none { it is FakeContractInvoker.EventsRead })

        MerchantSalesLoader(pool, PoolNames(pool)).load(MERCHANT)
        val queries = fake.records.filterIsInstance<FakeContractInvoker.EventsRead>().map { it.query }
        assertEquals(1, queries.size)
        assertTrue("Cobros filtra por el comercio", filtersBy(queries.single(), MERCHANT))
        assertTrue("ninguna consulta filtra por el pagador", queries.none { filtersBy(it, PAYER) || filtersBy(it, SIGNER) })
    }

    @Test
    fun theProbeCatchesAQueryFilteredByThePayer() {
        val query = EventQuery(POOL, listOf(ScWrite.symbol("payment_v2"), null, ScWrite.address(PAYER)))
        assertTrue(filtersBy(query, PAYER))
    }
}
