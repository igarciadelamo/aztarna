package es.igarciadelamo.aztarna.core.network

import es.igarciadelamo.aztarna.core.network.dto.AppVersionDto
import es.igarciadelamo.aztarna.core.network.dto.ErrorDto
import es.igarciadelamo.aztarna.core.network.dto.ForecastResponseDto
import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.IOException
import kotlin.math.round

class KtorSkyForecastApi(
    private val http: HttpClient,
    private val json: Json,
    private val baseUrl: String,
) : SkyForecastApi {

    override suspend fun forecast(
        latitude: Double,
        longitude: Double,
    ): ApiResult<ForecastResponseDto> = call("/v1/sky-forecast") {
        parameter("lat", latitude.roundedToTenths())
        parameter("lon", longitude.roundedToTenths())
    }

    override suspend fun appVersion(versionCode: Int): ApiResult<AppVersionDto> =
        call("/v1/app-version") { parameter("version_code", versionCode) }

    private suspend inline fun <reified T> call(
        path: String,
        crossinline parameters: HttpRequestBuilder.() -> Unit,
    ): ApiResult<T> = try {
        val response = http.get(baseUrl.trimEnd('/') + path) { parameters() }
        if (response.status.isSuccess()) {
            ApiResult.Success(json.decodeFromString<T>(response.bodyAsText()))
        } else {
            ApiResult.Failure(response.toApiError())
        }
    } catch (cause: IOException) {
        // No network, DNS failure, timeout: the caller falls back to the cached forecast.
        ApiResult.Failure(ApiError.Offline(cause))
    } catch (cause: SerializationException) {
        ApiResult.Failure(ApiError.Unreadable(cause))
    }

    private suspend fun HttpResponse.toApiError(): ApiError {
        val body = bodyAsText()
        val code = runCatching { json.decodeFromString<ErrorDto>(body).error }.getOrNull()
        return when (code) {
            "INVALID_COORDINATES" -> ApiError.InvalidCoordinates
            "INVALID_VERSION_CODE" -> ApiError.InvalidVersionCode
            else -> ApiError.UnexpectedStatus(status.value)
        }
    }
}

/**
 * One decimal place (~11 km) before the coordinates leave the device, per PRODUCT.md §7. Kept next
 * to the request that sends them so no caller can bypass it.
 */
internal fun Double.roundedToTenths(): String = (round(this * 10) / 10).toString()
