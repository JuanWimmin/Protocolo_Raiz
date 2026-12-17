package com.raiz.app.data.receipts

import com.raiz.app.data.chain.V2Fixtures.MERCHANT
import com.raiz.app.data.chain.V2Fixtures.OTHER_MERCHANT
import com.raiz.app.data.chain.V2Fixtures.PAYER
import com.raiz.app.data.chain.V2Fixtures.SIGNER
import com.raiz.app.data.chain.V2Fixtures.TERRITORY
import com.raiz.app.data.model.v2.PaymentReceipt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** El diario de recibos (C7): por dirección, del más reciente al más antiguo, con tope y sin repetir. */
class ReceiptJournalTest {

    private val storage = MemoryReceiptStorage()
    private var now = 1_000L
    private val journal = DeviceReceiptJournal(storage) { now }

    @Test
    fun savesAndReadsTheReceiptsOfAnAddressNewestFirst() {
        journal.record(PAYER, receipt(1))
        now = 2_000L
        journal.record(PAYER, receipt(2, merchant = OTHER_MERCHANT))

        val payments = journal.payments(PAYER)
        assertEquals(listOf(receipt(2, merchant = OTHER_MERCHANT), receipt(1)), payments.map { it.receipt })
        assertEquals(listOf(2_000L, 1_000L), payments.map { it.paidAtMillis })
        // Lo guardado sobrevive a otra instancia sobre el mismo almacén (otra apertura de la app).
        assertEquals(payments, DeviceReceiptJournal(storage) { 0L }.payments(PAYER))
    }

    @Test
    fun eachAddressOnlySeesItsOwnReceipts() {
        journal.record(PAYER, receipt(1))
        journal.record(SIGNER, receipt(2))

        assertEquals(listOf(receipt(1)), journal.payments(PAYER).map { it.receipt })
        assertEquals(listOf(receipt(2)), journal.payments(SIGNER).map { it.receipt })
        assertTrue(journal.payments(MERCHANT).isEmpty())
        assertEquals(setOf(PAYER, SIGNER), storage.values.keys)
    }

    @Test
    fun keepsAtMostTheCapAndDropsTheOldest() {
        val total = DeviceReceiptJournal.MAX_PER_ADDRESS + 5
        for (i in 1..total) journal.record(PAYER, receipt(i))

        val payments = journal.payments(PAYER)
        assertEquals(DeviceReceiptJournal.MAX_PER_ADDRESS, payments.size)
        assertEquals(receipt(total), payments.first().receipt)
        assertEquals(receipt(6), payments.last().receipt)
    }

    @Test
    fun theSameTransactionIsNotSavedTwice() {
        journal.record(PAYER, receipt(1))
        journal.record(PAYER, receipt(1))

        assertEquals(1, journal.payments(PAYER).size)
    }

    @Test
    fun unreadableDataLeavesTheJournalEmptyAndAFailingStoreThrowsNothing() {
        storage.values[PAYER] = "{no es un diario"
        assertTrue(journal.payments(PAYER).isEmpty())

        val broken = DeviceReceiptJournal(
            object : ReceiptJournalStorage {
                override fun readReceipts(address: String): String? = throw IllegalStateException("almacén roto")
                override fun writeReceipts(address: String, encoded: String) = throw IllegalStateException("almacén roto")
            },
        ) { now }
        broken.record(PAYER, receipt(1))
        assertTrue(broken.payments(PAYER).isEmpty())
    }

    companion object {
        /** Un recibo distinto por [n]: su hash y su ledger dependen de [n]. */
        fun receipt(n: Int, merchant: String = MERCHANT, territory: String = TERRITORY, contribution: Long = 0L) = PaymentReceipt(
            territoryId = territory,
            merchant = merchant,
            asset = "asset",
            price = 1_000_000L * n,
            contribution = contribution,
            contribute = contribution > 0L,
            txHash = "%064x".format(n),
            ledger = 100L + n,
        )
    }
}

/** El almacén cifrado, en memoria. */
class MemoryReceiptStorage : ReceiptJournalStorage {
    val values = mutableMapOf<String, String>()
    override fun readReceipts(address: String): String? = values[address]
    override fun writeReceipts(address: String, encoded: String) {
        values[address] = encoded
    }
}
