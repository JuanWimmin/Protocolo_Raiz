package com.raiz.app.di

import com.raiz.app.data.wallet.DeviceSignerWallet
import com.raiz.app.data.wallet.SignerWallet
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * Quién firma con la wallet del teléfono (C5): la gobernanza, los premios y el pago (a través de
 * `DevicePayerWallet`) reciben un [SignerWallet], para que sus tests les den uno de mentira, con una
 * cuenta `G…` o con la costura del kit de una wallet passkey.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class WalletModule {
    @Binds
    abstract fun bindSignerWallet(impl: DeviceSignerWallet): SignerWallet
}
