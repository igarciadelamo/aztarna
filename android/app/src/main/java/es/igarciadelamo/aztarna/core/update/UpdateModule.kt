package es.igarciadelamo.aztarna.core.update

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class UpdateModule {

    @Binds
    @Singleton
    abstract fun appUpdateLauncher(impl: PlayAppUpdateLauncher): AppUpdateLauncher
}
