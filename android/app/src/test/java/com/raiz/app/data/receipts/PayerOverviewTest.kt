package com.raiz.app.data.receipts

import com.raiz.app.data.chain.ChainFailure
import com.raiz.app.data.chain.ChainResult
import com.raiz.app.data.chain.FakeContractInvoker
import com.raiz.app.data.chain.LedgerEvent
import com.raiz.app.data.chain.PaymentVectors
import com.raiz.app.data.chain.PoolClient
import com.raiz.app.data.chain.RewardsClient
import com.raiz.app.data.chain.ScWrite
import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.chain.V2Fixtures.MERCHANT
import com.raiz.app.data.chain.V2Fixtures.OTHER_MERCHANT
import com.raiz.app.data.chain.V2Fixtures.PAYER
import com.raiz.app.data.chain.V2Fixtures.REWARDS
import com.raiz.app.data.chain.V2Fixtures.SIGNER
import com.raiz.app.data.chain.V2Fixtures.TERRITORY
import com.raiz.app.data.model.PaymentRecord
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.receipts.ReceiptJournalTest.Companion.receipt
import com.raiz.app.ui.pay.PayFixtures
import com.soneso.stellar.sdk.scval.Scv
import com.soneso.stellar.sdk.xdr.toXdrBase64
import java.time.Instant
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** La wallet y el perfil (C7): puntos de Rewards v2, pasaporte del diario e historial diario + Horizon. */
class PayerOverviewTest {

    private var now = 0L
    private val fake = FakeContractInvoker()
    private val pool = PoolClient(fake, V2Fixtures.source)
    private val journal = DeviceReceiptJournal(MemoryReceiptStorage()) { now }
    private var classicResult: RaizResult<List<PaymentRecord>> = RaizResult.Success(emptyList())
    private val classicRequests = mutableListOf<Pair<String, Int>>()
    private val overview = PayerOverview(
        RewardsClient(fake, V2Fixtures.source),
        pool,
        JournalPayerHistory(journal),
        ClassicPayments { account, limit ->
            classicRequests += account to limit
            classicResult
        },
        PoolNames(pool),
        MerchantSalesLoader(pool, PoolNames(pool)),
    )

    @Test
    fun thePointsComeFromRewardsV2ForThePayer() = runTest {
        fake.simulateReturns("get_points", Scv.toUint64(240uL))

        assertEquals(RaizResult.Success(240L), overview.points(PAYER))
        val call = fake.calls.single()
        assertEquals(REWARDS, call.contractId)
        assertEquals("get_points", call.function)
        assertEquals(listOf(ScWrite.address(PAYER).toXdrBase64()), call.args.map { it.value.toXdrBase64() })
    }

    @Test
    fun thePassportComesFromTheJournalOfThePayer() = runTest {
        PayFixtures.seed(fake)
        journal.record(PAYER, receipt(1, contribution = 840_000L))
        now = 1L
        journal.record(PAYER, receipt(2, merchant = OTHER_MERCHANT, territory = OTHER_TERRITORY, contribution = 1L))
        now = 2L
        journal.record(PAYER, receipt(3))
        journal.record(SIGNER, receipt(4, contribution = 5_000_000L))

        val passport = overview.passport(PAYER)
        assertEquals(840_001L, passport.contributionStroops)
        assertEquals(2, passport.merchantsPaid)
        assertEquals(listOf(TERRITORY, OTHER_TERRITORY), passport.territories.map { it.id })
        assertEquals(PaymentVectors.territoryName, passport.territories.first().name)
        assertTrue("el pasaporte no pide eventos", fake.records.none { it is FakeContractInvoker.EventsRead })
    }

    @Test
    fun theHistoryMergesTheJournalAndHorizonWithoutRepeatingThePaymentTransfers() = runTest {
        PayFixtures.seed(fake)
        now = millis("2026-12-10T10:00:00Z")
        journal.record(PAYER, receipt(1))
        now = millis("2026-12-12T10:00:00Z")
        journal.record(PAYER, receipt(2))
        classicResult = RaizResult.Success(
            listOf(
                // La transferencia del mismo pay_merchant que ya está en el diario: no se repite.
                classic(receipt(2).txHash, "2026-12-12T10:00:05Z"),
                classic("c1", "2026-12-11T10:00:00Z"),
                classic("c2", "2026-12-13T10:00:00Z"),
            ),
        )

        val page = overview.history(PAYER)
        assertNull(page.error)
        assertEquals(listOf("c2", receipt(2).txHash, "c1", receipt(1).txHash), page.entries.map(::txHashOf))
        val payment = page.entries[1] as HistoryEntry.MerchantPayment
        assertEquals(PayFixtures.MERCHANT_NAME, payment.merchantName)
        assertEquals(PaymentVectors.territoryName, payment.territoryName)
        assertEquals(listOf(PAYER to PayerOverview.CLASSIC_LIMIT), classicRequests)
    }

    @Test
    fun theHistoryOfAMerchantAlsoShowsItsSales() = runTest {
        PayFixtures.seed(fake)
        val cases = PaymentVectors.cases.take(2)
        fake.eventsReturn(
            cases.mapIndexed { i, case ->
                LedgerEvent(PaymentVectors.eventOf(case), "cobro-$i", "venta$i", 1_000L + i, "2026-12-1${1 + 2 * i}T10:00:00Z")
            },
        )
        now = millis("2026-12-12T10:00:00Z")
        journal.record(MERCHANT, receipt(1, merchant = OTHER_MERCHANT))
        // La transferencia del mismo cobro en Horizon: no se repite.
        classicResult = RaizResult.Success(listOf(classic("venta0", "2026-12-11T10:00:00Z"), classic("c1", "2026-12-10T10:00:00Z")))

        val page = overview.history(MERCHANT, isMerchant = true)
        assertEquals(listOf("venta1", receipt(1).txHash, "venta0", "c1"), page.entries.map(::txHashOf))
        val sale = page.entries.first() as HistoryEntry.Sale
        assertEquals(PaymentVectors.price(cases[1]), sale.cobro.price)
        assertEquals(PaymentVectors.territoryName, sale.cobro.territoryName)
        val query = fake.records.filterIsInstance<FakeContractInvoker.EventsRead>().single().query
        assertEquals(ScWrite.address(MERCHANT).toXdrBase64(), query.topics[2]?.toXdrBase64())

        // Sin saber que es un comercio, la misma cuenta no pide eventos con su dirección.
        fake.records.clear()
        assertEquals(listOf(receipt(1).txHash, "venta0", "c1"), overview.history(MERCHANT).entries.map(::txHashOf))
        assertTrue(fake.records.none { it is FakeContractInvoker.EventsRead })
    }

    @Test
    fun aFailureReadingTheSalesOnlyShowsWhenThereIsNothingElse() = runTest {
        PayFixtures.seed(fake)
        fake.onEvents = { ChainResult.Failed(ChainFailure.Network("sin red")) }
        assertEquals(RaizErrorCode.NETWORK_ERROR, overview.history(MERCHANT, isMerchant = true).error)

        classicResult = RaizResult.Success(listOf(classic("c1", "2026-12-10T10:00:00Z")))
        val page = overview.history(MERCHANT, isMerchant = true)
        assertNull(page.error)
        assertEquals(1, page.entries.size)
    }

    @Test
    fun theHistoryShowsAnErrorOnlyWhenThereIsNothingToShow() = runTest {
        PayFixtures.seed(fake)
        classicResult = RaizResult.Error(RaizErrorCode.NETWORK_ERROR, "sin red")
        assertEquals(RaizErrorCode.NETWORK_ERROR, overview.history(PAYER).error)

        journal.record(PAYER, receipt(1))
        val page = overview.history(PAYER)
        assertNull(page.error)
        assertEquals(1, page.entries.size)
    }

    @Test
    fun thePoolLineUsesTheResidentTerritoryThenTheLastPaidThenTheLastRegistered() = runTest {
        PayFixtures.seed(fake)
        fake.simulateReturns("get_pool_balance", PayFixtures.amount(840_000L))
        fake.simulateReturns("list_territories", Scv.toVec(listOf(ScWrite.bytes32(TERRITORY), ScWrite.bytes32(OTHER_TERRITORY))))

        assertEquals(
            RaizResult.Success(PoolLine(OTHER_TERRITORY, PaymentVectors.territoryName, 840_000L)),
            overview.poolLine(PAYER),
        )
        journal.record(PAYER, receipt(1))
        assertEquals(TERRITORY, overview.poolLine(PAYER).getOrNull()?.territoryId)
        assertEquals(OTHER_TERRITORY, overview.poolLine(PAYER, preferred = OTHER_TERRITORY).getOrNull()?.territoryId)
    }

    private fun txHashOf(entry: HistoryEntry): String = when (entry) {
        is HistoryEntry.MerchantPayment -> entry.payment.receipt.txHash
        is HistoryEntry.Sale -> entry.cobro.txHash
        is HistoryEntry.Classic -> entry.record.txHash
    }

    private fun classic(txHash: String, at: String) = PaymentRecord(
        txHash = txHash,
        from = PAYER,
        to = MERCHANT,
        amountStroops = 1_000_000L,
        assetCode = "USDC",
        createdAt = at,
        isOutgoing = true,
    )

    private fun millis(at: String): Long = Instant.parse(at).toEpochMilli()

    private companion object {
        val OTHER_TERRITORY = "%064x".format(99)
    }
}
