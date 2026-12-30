package es.igarciadelamo.aztarna.core.database

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Flattened `NormalizedSkyEvent` (PRODUCT.md §6): everything Home and `BootReceiver` need offline.
 *
 * Timestamps are epoch milliseconds, not the ISO-8601 strings the API sends. `BootReceiver` has to
 * ask "which alerts are still in the future?", and an integer comparison is exact and cheap where
 * comparing timestamp strings depends on the server keeping one format forever.
 */
@Entity(tableName = "celestial_events")
data class CelestialEventEntity(
    // Ids are not stable across syncs (PRODUCT.md §5), so the table is replaced wholesale and this
    // primary key is only unique within one stored forecast.
    @PrimaryKey val id: String,
    val category: String,
    val target: String,
    val source: String,
    // Timing
    val windowStart: Long,
    val peakTime: Long,
    val windowEnd: Long,
    val durationSeconds: Int,
    /** Null when the event is not worth looking: there is nothing to alert about. */
    val notifyAt: Long?,
    val recheckAt: Long?,
    // Geometry
    val magnitude: Double?,
    val maxElevationDeg: Double?,
    val startAzimuthDeg: Double?,
    val startElevationDeg: Double?,
    val peakAzimuthDeg: Double?,
    val endAzimuthDeg: Double?,
    val endElevationDeg: Double?,
    val startDirection: String?,
    val peakDirection: String?,
    val endDirection: String?,
    val brightnessCode: String?,
    val heightCode: String?,
    val ratePerHour: Double?,
    val moonIlluminationPercent: Double?,
    val moonElevationDeg: Double?,
    // Weather: null when the provider failed, which is not the same as "clear".
    val cloudCoverPercent: Int?,
    val conditionCode: String?,
    // Evaluation
    val isWorthLooking: Boolean,
    val reasonCode: String,
    /** Comma-separated codes; they are `SCREAMING_SNAKE` constants, so no escaping is needed. */
    val tips: String,
)

/**
 * Single-row table with the forecast metadata and the whole `tonight` block. The coordinates are
 * stored rounded, so the app can tell whether the cache belongs to the current location: a forecast
 * for Madrid must not be shown after the user picks another city.
 */
@Entity(tableName = "forecast_cache")
data class ForecastCacheEntity(
    @PrimaryKey val id: Int = SINGLE_ROW,
    val generatedAt: Long,
    val validUntil: Long,
    val dusk: Long?,
    val dawn: Long?,
    val highlightEventId: String?,
    val nextWorthwhileEventId: String?,
    val cloudCoverPercent: Int?,
    val conditionCode: String?,
    val latitude: Double,
    val longitude: Double,
) {
    companion object {
        const val SINGLE_ROW: Int = 1
    }
}
