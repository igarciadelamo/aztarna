package es.igarciadelamo.aztarna.feature.home.presentation

import es.igarciadelamo.aztarna.core.database.CelestialEventEntity
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

class ForecastFormatTest {

    private val madrid: ZoneId = ZoneId.of("Europe/Madrid")

    @Test
    fun `an event after local noon belongs to that night`() {
        // 21:39 UTC in winter is 22:39 local, the night of the 30th.
        assertEquals(
            LocalDate.of(2026, 12, 30),
            ForecastFormat.nightOf(at("2026-12-30T21:39:00Z"), madrid),
        )
    }

    @Test
    fun `an event before local noon belongs to the previous night`() {
        // 06:28 UTC is 07:28 local on the 31st, which is still the night of the 30th: the tail of
        // the night that started yesterday, and exactly the case in the production fixture.
        assertEquals(
            LocalDate.of(2026, 12, 30),
            ForecastFormat.nightOf(at("2026-12-31T06:28:00Z"), madrid),
        )
    }

    @Test
    fun `midnight is the same night, not the next one`() {
        // 00:30 local on the 31st still belongs to the night of the 30th.
        assertEquals(
            LocalDate.of(2026, 12, 30),
            ForecastFormat.nightOf(at("2026-12-30T23:30:00Z"), madrid),
        )
    }

    @Test
    fun `events are grouped by night and sorted inside each group`() {
        val events = listOf(
            event("late", at("2026-12-31T06:28:00Z")), // night of the 30th, 07:28 local
            event("tomorrow", at("2026-12-31T20:00:00Z")), // night of the 31st
            event("early", at("2026-12-30T19:00:00Z")), // night of the 30th, 20:00 local
        )

        val groups = ForecastFormat.groupByNight(events, madrid)

        assertEquals(listOf(LocalDate.of(2026, 12, 30), LocalDate.of(2026, 12, 31)), groups.map { it.date })
        assertEquals(listOf("early", "late"), groups.first().events.map { it.id })
        assertEquals(listOf("tomorrow"), groups.last().events.map { it.id })
    }

    @Test
    fun `time is formatted in the device zone`() {
        // 06:28 UTC is 07:28 in Madrid.
        val text = ForecastFormat.time(at("2026-12-31T06:28:00Z"), madrid, Locale.UK)

        assertEquals("07:28", text)
    }

    private fun at(instant: String): Long = Instant.parse(instant).toEpochMilli()

    private fun event(id: String, windowStart: Long) = CelestialEventEntity(
        id = id,
        category = "SATELLITE",
        target = "ISS",
        source = "CELESTRAK_SGP4",
        windowStart = windowStart,
        peakTime = windowStart + 60_000,
        windowEnd = windowStart + 180_000,
        durationSeconds = 180,
        notifyAt = windowStart - 1_800_000,
        recheckAt = null,
        magnitude = -3.0,
        maxElevationDeg = 40.0,
        startAzimuthDeg = 270.0,
        startElevationDeg = 10.0,
        peakAzimuthDeg = 300.0,
        endAzimuthDeg = 45.0,
        endElevationDeg = 12.0,
        startDirection = "W",
        peakDirection = "NW",
        endDirection = "NE",
        brightnessCode = "VERY_BRIGHT",
        heightCode = "MID",
        ratePerHour = null,
        moonIlluminationPercent = null,
        moonElevationDeg = null,
        cloudCoverPercent = 0,
        conditionCode = "CLEAR",
        isWorthLooking = true,
        reasonCode = "GOOD_CONDITIONS",
        tips = "NAKED_EYE",
    )
}
