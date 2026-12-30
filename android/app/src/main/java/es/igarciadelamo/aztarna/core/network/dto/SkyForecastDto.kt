package es.igarciadelamo.aztarna.core.network.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Wire shape of `GET /v1/sky-forecast` (PRODUCT.md §5), mirroring `backend/aztarna/models.py`.
 *
 * Two deliberate differences from the backend models:
 * - **Codes are `String`, never enums.** The server can add a category, a tip or a reason before
 *   this app knows it, and an unknown value must not fail the parse (PRODUCT.md §5, `tips`).
 * - **Timestamps stay `String`** (ISO-8601 UTC). Parsing and formatting belong to the presentation
 *   layer, which renders them in the device time zone (PRODUCT.md §3).
 */
@Serializable
data class ForecastResponseDto(
    @SerialName("generated_at") val generatedAt: String,
    @SerialName("valid_until") val validUntil: String,
    val tonight: TonightDto,
    val events: List<SkyEventDto>,
)

@Serializable
data class TonightDto(
    /** Null during polar night, when there is no dusk or dawn. */
    val dusk: String? = null,
    val dawn: String? = null,
    @SerialName("highlight_event_id") val highlightEventId: String? = null,
    /** First worthwhile event in the whole horizon: what the rest state shows as "next chance". */
    @SerialName("next_worthwhile_event_id") val nextWorthwhileEventId: String? = null,
    @SerialName("cloud_cover_percent") val cloudCoverPercent: Int? = null,
    @SerialName("condition_code") val conditionCode: String? = null,
)

@Serializable
data class SkyEventDto(
    val id: String,
    val category: String,
    val target: String,
    val source: String,
    val timing: TimingDto,
    val geometry: GeometryDto,
    /** Null when the weather provider failed; the response is still `200`. */
    val weather: WeatherDto? = null,
    /** Never null in the API shape; optional here so one incomplete event cannot void the whole list. */
    val evaluation: EvaluationDto? = null,
    val tips: List<String> = emptyList(),
)

@Serializable
data class TimingDto(
    @SerialName("window_start") val windowStart: String,
    @SerialName("peak_time") val peakTime: String,
    @SerialName("window_end") val windowEnd: String,
    @SerialName("duration_seconds") val durationSeconds: Int,
    /** Null for events that are not worth looking; there is nothing to alert about. */
    @SerialName("notify_at") val notifyAt: String? = null,
    @SerialName("recheck_at") val recheckAt: String? = null,
)

@Serializable
data class GeometryDto(
    val magnitude: Double? = null,
    @SerialName("max_elevation_deg") val maxElevationDeg: Double? = null,
    // Satellites have a path (start -> peak -> end); the rest only a peak position.
    @SerialName("start_azimuth_deg") val startAzimuthDeg: Double? = null,
    @SerialName("start_elevation_deg") val startElevationDeg: Double? = null,
    @SerialName("peak_azimuth_deg") val peakAzimuthDeg: Double? = null,
    @SerialName("end_azimuth_deg") val endAzimuthDeg: Double? = null,
    @SerialName("end_elevation_deg") val endElevationDeg: Double? = null,
    @SerialName("start_direction") val startDirection: String? = null,
    @SerialName("peak_direction") val peakDirection: String? = null,
    @SerialName("end_direction") val endDirection: String? = null,
    @SerialName("brightness_code") val brightnessCode: String? = null,
    @SerialName("height_code") val heightCode: String? = null,
    @SerialName("rate_per_hour") val ratePerHour: Double? = null,
    @SerialName("moon_illumination_percent") val moonIlluminationPercent: Double? = null,
    @SerialName("moon_elevation_deg") val moonElevationDeg: Double? = null,
)

@Serializable
data class WeatherDto(
    @SerialName("cloud_cover_percent") val cloudCoverPercent: Int,
    @SerialName("condition_code") val conditionCode: String,
)

@Serializable
data class EvaluationDto(
    @SerialName("is_worth_looking") val isWorthLooking: Boolean,
    @SerialName("reason_code") val reasonCode: String,
)

/** Wire shape of `GET /v1/app-version` (PRODUCT.md §5). */
@Serializable
data class AppVersionDto(
    @SerialName("min_version_code") val minVersionCode: Int,
    @SerialName("latest_version_code") val latestVersionCode: Int,
    /** `FORCE_UPDATE`, `SUGGEST_UPDATE` or `NONE`, decided by the server. */
    val action: String,
)

/** The API's error body: `{"error": "INVALID_COORDINATES"}`. */
@Serializable
data class ErrorDto(val error: String)
