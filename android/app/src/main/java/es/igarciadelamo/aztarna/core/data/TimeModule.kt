package es.igarciadelamo.aztarna.core.data

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.time.Clock
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object TimeModule {

    /** Injected instead of calling `System.currentTimeMillis()` so "is this forecast stale?" is testable. */
    @Provides
    @Singleton
    fun clock(): Clock = Clock.systemUTC()
}
