package es.igarciadelamo.aztarna.core.database

import es.igarciadelamo.aztarna.core.network.dto.ForecastResponseDto
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.format.DateTimeParseException

class ForecastMappersTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun forecast(): ForecastResponseDto = json.decodeFromString(
        checkNotNull(javaClass.getResource("/fixtures/sky-forecast.json")).readText(),
    )

    @Test
    fun `a satellite keeps its path and alert times`() {
        val pass = forecast().toEventEntities().first()

        assertEquals("SATELLITE", pass.category)
        assertEquals("ISS", pass.target)
        assertEquals("CELESTRAK_SGP4", pass.source)
        assertEquals(Instant.parse("2026-12-31T06:28:10.965957Z").toEpochMilli(), pass.windowStart)
        assertEquals(268, pass.durationSeconds)
        // Without these two the app cannot reschedule alarms after a reboot.
        assertEquals(Instant.parse("2026-12-31T05:58:10.965957Z").toEpochMilli(), pass.notifyAt)
        assertEquals(Instant.parse("2026-12-31T04:28:10.965957Z").toEpochMilli(), pass.recheckAt)
        assertEquals(271.0, pass.startAzimuthDeg!!, 0.0)
        assertEquals(10.0, pass.endElevationDeg!!, 0.0)
        assertEquals("W", pass.startDirection)
        assertEquals("SW", pass.peakDirection)
        assertEquals("VERY_BRIGHT", pass.brightnessCode)
        assertEquals("MID", pass.heightCode)
        assertEquals(0, pass.cloudCoverPercent)
        assertEquals("CLEAR", pass.conditionCode)
        assertTrue(pass.isWorthLooking)
        assertEquals("GOOD_CONDITIONS", pass.reasonCode)
        assertEquals(listOf("ARRIVE_EARLY", "FACE_START_DIRECTION"), pass.tipCodes.take(2))
    }

    @Test
    fun `a meteor shower maps its own fields and leaves satellite ones null`() {
        val shower = forecast().toEventEntities().last()

        assertEquals("METEOR_SHOWER", shower.category)
        assertNull(shower.magnitude)
        assertNull(shower.startDirection)
        assertTrue(shower.ratePerHour != null && shower.ratePerHour!! > 0)
        assertTrue(shower.moonIlluminationPercent != null)
        assertTrue(shower.tipCodes.isNotEmpty())
    }

    @Test
    fun `the cache keeps the tonight block and the rounded location`() {
        val cache = forecast().toCacheEntity(latitude = 40.4, longitude = -3.7)

        assertEquals(Instant.parse("2026-12-30T17:27:53.096388Z").toEpochMilli(), cache.dusk)
        assertEquals(Instant.parse("2026-12-31T07:07:01.259798Z").toEpochMilli(), cache.dawn)
        assertEquals("PARTLY_CLOUDY", cache.conditionCode)
        assertEquals(52, cache.cloudCoverPercent)
        assertTrue(cache.highlightEventId!!.startsWith("SATELLITE:ISS:"))
        assertEquals(40.4, cache.latitude, 0.0)
        assertEquals(-3.7, cache.longitude, 0.0)
        assertEquals(ForecastCacheEntity.SINGLE_ROW, cache.id)
    }

    @Test
    fun `an event without weather or evaluation does not lie about being worth looking`() {
        val payload = """
            {
              "generated_at": "2026-01-01T00:00:00Z",
              "valid_until": "2026-01-02T00:00:00Z",
              "tonight": {"dusk": null, "dawn": null},
              "events": [{
                "id": "MOON:full:2026-01-01T22:00:00Z",
                "category": "MOON",
                "target": "FULL_MOON",
                "source": "SKYFIELD",
                "timing": {
                  "window_start": "2026-01-01T22:00:00Z",
                  "peak_time": "2026-01-01T22:00:00Z",
                  "window_end": "2026-01-01T22:30:00Z",
                  "duration_seconds": 1800
                },
                "geometry": {"magnitude": null}
              }]
            }
        """.trimIndent()

        val event = json.decodeFromString<ForecastResponseDto>(payload).toEventEntities().single()

        assertNull(event.notifyAt)
        assertNull(event.recheckAt)
        assertNull(event.cloudCoverPercent)
        // Unknown is not "worth looking": an alert must never fire on a guess.
        assertEquals(false, event.isWorthLooking)
        assertEquals("", event.reasonCode)
        assertTrue(event.tipCodes.isEmpty())
    }

    @Test
    fun `a timestamp the app cannot read fails loudly`() {
        val payload = """
            {
              "generated_at": "yesterday",
              "valid_until": "2026-01-02T00:00:00Z",
              "tonight": {},
              "events": []
            }
        """.trimIndent()

        try {
            json.decodeFromString<ForecastResponseDto>(payload).toCacheEntity(0.0, 0.0)
            throw AssertionError("expected the mapper to reject an unparseable timestamp")
        } catch (expected: DateTimeParseException) {
            // The caller keeps the previous cache; see ForecastMappers.
        }
    }
}
