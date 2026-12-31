package es.igarciadelamo.aztarna.core.data

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import es.igarciadelamo.aztarna.BuildConfig
import javax.inject.Qualifier
import javax.inject.Singleton

/** The app's own `versionCode`, the value the gate sends to `/v1/app-version`. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class InstalledVersionCode

@Module
@InstallIn(SingletonComponent::class)
object VersionModule {

    @Provides
    @Singleton
    @InstalledVersionCode
    fun installedVersionCode(): Int = BuildConfig.VERSION_CODE
}
