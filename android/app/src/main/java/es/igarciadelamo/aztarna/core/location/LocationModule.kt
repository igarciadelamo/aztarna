package es.igarciadelamo.aztarna.core.location

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import io.ktor.client.HttpClient
import kotlinx.serialization.json.Json
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object LocationModule {

    @Provides
    @Singleton
    fun deviceLocationSource(impl: AndroidDeviceLocationSource): DeviceLocationSource = impl

    @Provides
    @Singleton
    fun geocodingApi(httpClient: HttpClient, json: Json): GeocodingApi =
        KtorGeocodingApi(httpClient, json)
}
