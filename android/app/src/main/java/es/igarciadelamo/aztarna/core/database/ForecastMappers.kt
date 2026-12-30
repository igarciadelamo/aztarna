package es.igarciadelamo.aztarna.core.database

import es.igarciadelamo.aztarna.core.network.dto.ForecastResponseDto
import es.igarciadelamo.aztarna.core.network.dto.SkyEventDto
import java.time.Instant

/**
 * DTO -> entity (PRODUCT.md §6). The reverse direction is not needed: Room is the single source of
 * truth and nothing in the app turns an entity back into a DTO.
 */

fun ForecastResponseDto.toCacheEntity(latitude: Double, longitude: Double): ForecastCacheEntity =
    ForecastCacheEntity(
        generatedAt = generatedAt.toEpochMillis(),
        validUntil = validUntil.toEpochMillis(),
        dusk = tonight.dusk?.toEpochMillis(),
        dawn = tonight.dawn?.toEpochMillis(),
        highlightEventId = tonight.highlightEventId,
        nextWorthwhileEventId = tonight.nextWorthwhileEventId,
        cloudCoverPercent = tonight.cloudCoverPercent,
        conditionCode = tonight.conditionCode,
        latitude = latitude,
        longitude = longitude,
    )

fun ForecastResponseDto.toEventEntities(): List<CelestialEventEntity> = events.map { it.toEntity() }

fun SkyEventDto.toEntity(): CelestialEventEntity = CelestialEventEntity(
    id = id,
    category = category,
    target = target,
    source = source,
    windowStart = timing.windowStart.toEpochMillis(),
    peakTime = timing.peakTime.toEpochMillis(),
    windowEnd = timing.windowEnd.toEpochMillis(),
    durationSeconds = timing.durationSeconds,
    notifyAt = timing.notifyAt?.toEpochMillis(),
    recheckAt = timing.recheckAt?.toEpochMillis(),
    magnitude = geometry.magnitude,
    maxElevationDeg = geometry.maxElevationDeg,
    startAzimuthDeg = geometry.startAzimuthDeg,
    startElevationDeg = geometry.startElevationDeg,
    peakAzimuthDeg = geometry.peakAzimuthDeg,
    endAzimuthDeg = geometry.endAzimuthDeg,
    endElevationDeg = geometry.endElevationDeg,
    startDirection = geometry.startDirection,
    peakDirection = geometry.peakDirection,
    endDirection = geometry.endDirection,
    brightnessCode = geometry.brightnessCode,
    heightCode = geometry.heightCode,
    ratePerHour = geometry.ratePerHour,
    moonIlluminationPercent = geometry.moonIlluminationPercent,
    moonElevationDeg = geometry.moonElevationDeg,
    cloudCoverPercent = weather?.cloudCoverPercent,
    conditionCode = weather?.conditionCode,
    isWorthLooking = evaluation?.isWorthLooking ?: false,
    reasonCode = evaluation?.reasonCode ?: "",
    tips = tips.joinToString(separator = TIP_SEPARATOR),
)

/** Tip codes as the app localizes them. Empty list rather than an empty string. */
val CelestialEventEntity.tipCodes: List<String>
    get() = if (tips.isEmpty()) emptyList() else tips.split(TIP_SEPARATOR)

private const val TIP_SEPARATOR = ","

/**
 * The API sends ISO-8601 UTC (PRODUCT.md §5). A value that cannot be parsed is a server contract
 * break: `Instant.parse` throws `DateTimeParseException`, so the caller keeps the previous cache
 * instead of storing half a forecast.
 */
private fun String.toEpochMillis(): Long = Instant.parse(this).toEpochMilli()
