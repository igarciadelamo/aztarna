package es.igarciadelamo.aztarna.core.network

import es.igarciadelamo.aztarna.core.network.dto.AppVersionDto
import es.igarciadelamo.aztarna.core.network.dto.ForecastResponseDto

/**
 * The two product endpoints (PRODUCT.md §5). No `lang` parameter: the API returns codes and the app
 * localizes them.
 */
interface SkyForecastApi {
    /**
     * Tonight's forecast and the agenda. Coordinates are rounded to one decimal place here, inside
     * the client, so the privacy rule holds for every caller and cannot be forgotten.
     */
    suspend fun forecast(latitude: Double, longitude: Double): ApiResult<ForecastResponseDto>

    suspend fun appVersion(versionCode: Int): ApiResult<AppVersionDto>
}
