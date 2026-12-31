package es.igarciadelamo.aztarna.core.datastore

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DataStoreModule {

    @Provides
    @Singleton
    fun settingsDataSource(impl: DataStoreSettingsDataSource): SettingsDataSource = impl

    @Provides
    @Singleton
    fun appVersionCache(impl: DataStoreAppVersionCache): AppVersionCache = impl
}
