package com.raiz.app.di

import com.raiz.app.ui.pay.DevicePayerWallet
import com.raiz.app.ui.pay.PayerWallet
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * El pago v2 (C2): la wallet del teléfono vista desde el pago. `PayViewModel` recibe un [PayerWallet]
 * para que su test le dé uno de mentira, con una cuenta `G…` o con la costura del kit de una wallet
 * passkey.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class PayModule {
    @Binds
    abstract fun bindPayerWallet(impl: DevicePayerWallet): PayerWallet
}
