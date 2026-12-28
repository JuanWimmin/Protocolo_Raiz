package com.raiz.app.di

import com.raiz.app.data.pocket.PocketDeploymentLoader
import com.raiz.app.data.pocket.PocketDeploymentSource
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** El pago sin señal (`data/pocket`): de dónde salen su contrato y las claves de sus recibos. */
@Module
@InstallIn(SingletonComponent::class)
abstract class PocketModule {
    @Binds
    @Singleton
    abstract fun bindPocketDeploymentSource(impl: PocketDeploymentLoader): PocketDeploymentSource
}
