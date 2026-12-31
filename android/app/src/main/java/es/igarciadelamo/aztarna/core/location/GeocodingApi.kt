package es.igarciadelamo.aztarna.core.location

import es.igarciadelamo.aztarna.core.network.ApiError
import es.igarciadelamo.aztarna.core.network.ApiResult
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlinx.serialization.SerialName
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.IOException

/** A city the user can pick when automatic location is denied or unwanted. */
@Serializable
data class CityDto(
    val id: Long,
    val name: String,
    val latitude: Double,
    val longitude: Double,
    val country: String? = null,
    @SerialName("admin1") val region: String? = null,
) {
    /**
     * "Bilbao, Bizkaia, Spain" — the label stored next to the coordinates. Repeated parts are
     * dropped: Open-Meteo answers "Madrid, Madrid, Spain" for the city inside its own region.
     */
    fun label(): String = listOfNotNull(name, region, country)
        .distinctBy { it.lowercase() }
        .joinToString(", ")
}

@Serializable
private data class GeocodingResponseDto(val results: List<CityDto> = emptyList())

/**
 * Open-Meteo geocoding, the manual fallback of PRODUCT.md §7: free, no key, and called **from the
 * device**. The typed query never passes through our backend; only the chosen rounded coordinates
 * are stored and later sent to the forecast API.
 */
interface GeocodingApi {
    suspend fun search(query: String, count: Int = 5): ApiResult<List<CityDto>>
}

class KtorGeocodingApi(
    private val http: HttpClient,
    private val json: Json,
) : GeocodingApi {

    override suspend fun search(query: String, count: Int): ApiResult<List<CityDto>> = try {
        val response = http.get("$BASE_URL/v1/search") {
            parameter("name", query)
            parameter("count", count)
        }
        if (response.status.isSuccess()) {
            ApiResult.Success(json.decodeFromString<GeocodingResponseDto>(response.bodyAsText()).results)
        } else {
            // Open-Meteo answers bad input with 400 and a reason string we do not act on.
            ApiResult.Failure(ApiError.UnexpectedStatus(response.status.value))
        }
    } catch (cause: IOException) {
        ApiResult.Failure(ApiError.Offline(cause))
    } catch (cause: SerializationException) {
        ApiResult.Failure(ApiError.Unreadable(cause))
    }

    private companion object {
        const val BASE_URL = "https://geocoding-api.open-meteo.com"
    }
}
