package com.raiz.app.di

import com.raiz.app.data.chain.ContractInvoker
import com.raiz.app.data.chain.DeploymentsV2Loader
import com.raiz.app.data.chain.DeploymentsV2Source
import com.raiz.app.data.chain.SorobanContractInvoker
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * La capa v2 (`data/chain`): la puerta hacia los contratos y el despliegue v2. Los clientes
 * (`PoolClient`, `GovernanceClient`, `TreasuryClient`, `RewardsClient`) se inyectan por su
 * constructor. Nada de lo que ya se inyectaba cambia (`DataModule` sigue igual).
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class ChainModule {
    @Binds
    @Singleton
    abstract fun bindContractInvoker(impl: SorobanContractInvoker): ContractInvoker

    @Binds
    @Singleton
    abstract fun bindDeploymentsV2Source(impl: DeploymentsV2Loader): DeploymentsV2Source
}
