package com.raiz.app.di

import com.raiz.app.data.receipts.ClassicPayments
import com.raiz.app.data.receipts.DeviceReceiptJournal
import com.raiz.app.data.receipts.HorizonClassicPayments
import com.raiz.app.data.receipts.JournalPayerHistory
import com.raiz.app.data.receipts.PayerHistory
import com.raiz.app.data.receipts.ReceiptJournal
import com.raiz.app.data.receipts.ReceiptJournalStorage
import com.raiz.app.data.stellar.SecureWalletStore
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** El diario de recibos del teléfono (C7) y las fuentes del historial del pagador. */
@Module
@InstallIn(SingletonComponent::class)
abstract class ReceiptsModule {

    @Binds
    abstract fun bindReceiptJournal(impl: DeviceReceiptJournal): ReceiptJournal

    @Binds
    abstract fun bindReceiptJournalStorage(impl: SecureWalletStore): ReceiptJournalStorage

    @Binds
    abstract fun bindPayerHistory(impl: JournalPayerHistory): PayerHistory

    @Binds
    abstract fun bindClassicPayments(impl: HorizonClassicPayments): ClassicPayments
}
