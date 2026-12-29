package com.raiz.app.di

import com.raiz.app.data.local.DeviceMerchantCache
import com.raiz.app.data.local.MerchantCache
import com.raiz.app.data.pocket.AndroidPhoneClock
import com.raiz.app.data.pocket.DeviceLedgerMarkStorage
import com.raiz.app.data.pocket.DevicePocketStorage
import com.raiz.app.data.pocket.EnvelopeKeys
import com.raiz.app.data.pocket.FriendbotAccounts
import com.raiz.app.data.pocket.FundReceiver
import com.raiz.app.data.pocket.HorizonFundReceiver
import com.raiz.app.data.pocket.JobSettleScheduler
import com.raiz.app.data.pocket.KeystoreEnvelopeKeys
import com.raiz.app.data.pocket.LedgerMarkStorage
import com.raiz.app.data.pocket.OneUseAccounts
import com.raiz.app.data.pocket.PhoneClock
import com.raiz.app.data.pocket.PocketDeploymentLoader
import com.raiz.app.data.pocket.PocketDeploymentSource
import com.raiz.app.data.pocket.PocketStorage
import com.raiz.app.data.pocket.SettleScheduler
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** El pago sin señal (`data/pocket`): su contrato, las claves de sus recibos, y lo que pone el teléfono. */
@Module
@InstallIn(SingletonComponent::class)
abstract class PocketModule {
    @Binds
    @Singleton
    abstract fun bindPocketDeploymentSource(impl: PocketDeploymentLoader): PocketDeploymentSource

    @Binds
    abstract fun bindPocketStorage(impl: DevicePocketStorage): PocketStorage

    @Binds
    @Singleton
    abstract fun bindEnvelopeKeys(impl: KeystoreEnvelopeKeys): EnvelopeKeys

    @Binds
    abstract fun bindPhoneClock(impl: AndroidPhoneClock): PhoneClock

    @Binds
    abstract fun bindLedgerMarkStorage(impl: DeviceLedgerMarkStorage): LedgerMarkStorage

    @Binds
    abstract fun bindSettleScheduler(impl: JobSettleScheduler): SettleScheduler

    @Binds
    abstract fun bindMerchantCache(impl: DeviceMerchantCache): MerchantCache

    @Binds
    abstract fun bindFundReceiver(impl: HorizonFundReceiver): FundReceiver

    @Binds
    abstract fun bindOneUseAccounts(impl: FriendbotAccounts): OneUseAccounts
}
