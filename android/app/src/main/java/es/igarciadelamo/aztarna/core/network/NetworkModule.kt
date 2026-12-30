package es.igarciadelamo.aztarna.core.network

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import es.igarciadelamo.aztarna.BuildConfig
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json
import javax.inject.Qualifier
import javax.inject.Singleton

/** The API host, injected so tests and future flavours can replace it. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ApiBaseUrl

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {

    @Provides
    @Singleton
    fun json(): Json = Json {
        // The server may add fields and codes before this app knows them; a new key must never
        // break the parse (PRODUCT.md §5).
        ignoreUnknownKeys = true
    }

    @Provides
    @Singleton
    fun httpClient(json: Json): HttpClient = HttpClient(OkHttp) {
        // Status codes are mapped by KtorSkyForecastApi, not turned into exceptions here.
        expectSuccess = false
        install(ContentNegotiation) { json(json) }
        install(HttpTimeout) {
            connectTimeoutMillis = 10_000
            requestTimeoutMillis = 20_000
        }
    }

    @Provides
    @Singleton
    @ApiBaseUrl
    fun apiBaseUrl(): String = BuildConfig.API_BASE_URL

    @Provides
    @Singleton
    fun skyForecastApi(
        httpClient: HttpClient,
        json: Json,
        @ApiBaseUrl baseUrl: String,
    ): SkyForecastApi = KtorSkyForecastApi(httpClient, json, baseUrl)
}
