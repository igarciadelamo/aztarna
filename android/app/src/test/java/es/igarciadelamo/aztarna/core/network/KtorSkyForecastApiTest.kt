package es.igarciadelamo.aztarna.core.network

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class KtorSkyForecastApiTest {

    private val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")

    @Test
    fun `parses a response captured from the backend`() = runBlocking {
        val api = api { respond(fixture("sky-forecast.json"), HttpStatusCode.OK, jsonHeaders) }

        val forecast = api.forecast(40.4, -3.7).value()

        assertEquals(3, forecast.events.size)
        assertEquals("PARTLY_CLOUDY", forecast.tonight.conditionCode)
        assertEquals(52, forecast.tonight.cloudCoverPercent)
        assertNotNull(forecast.tonight.highlightEventId)

        val pass = forecast.events.first()
        assertEquals("SATELLITE", pass.category)
        assertEquals("ISS", pass.target)
        assertEquals(268, pass.timing.durationSeconds)
        assertNotNull(pass.timing.notifyAt)
        assertEquals(-3.0, pass.geometry.magnitude!!, 0.0)
        assertEquals("VERY_BRIGHT", pass.geometry.brightnessCode)
        assertEquals("MID", pass.geometry.heightCode)
        assertEquals("SW", pass.geometry.peakDirection)
        assertNull(pass.geometry.ratePerHour)
        assertTrue(pass.evaluation!!.isWorthLooking)
        assertEquals("GOOD_CONDITIONS", pass.evaluation!!.reasonCode)
        assertTrue(pass.tips.contains("NAKED_EYE"))

        // A meteor shower has no magnitude and no satellite path: the optional fields stay null.
        val shower = forecast.events.last()
        assertEquals("METEOR_SHOWER", shower.category)
        assertNull(shower.geometry.magnitude)
        assertNull(shower.geometry.startDirection)
        assertNotNull(shower.geometry.ratePerHour)
        assertNotNull(shower.geometry.moonIlluminationPercent)
    }

    @Test
    fun `unknown fields and unknown codes do not break the parse`() = runBlocking {
        val payload = """
            {
              "generated_at": "2026-01-01T00:00:00Z",
              "valid_until": "2026-01-02T00:00:00Z",
              "brand_new_top_level": {"nested": [1, 2, 3]},
              "tonight": {
                "dusk": null, "dawn": null, "highlight_event_id": null,
                "next_worthwhile_event_id": null, "cloud_cover_percent": null,
                "condition_code": null, "new_flag": true
              },
              "events": [{
                "id": "COMET:NEOWISE:2026-01-01T00:00:00Z",
                "category": "COMET",
                "target": "NEOWISE",
                "source": "FUTURE_SOURCE",
                "timing": {
                  "window_start": "2026-01-01T00:00:00Z",
                  "peak_time": "2026-01-01T00:10:00Z",
                  "window_end": "2026-01-01T00:20:00Z",
                  "duration_seconds": 1200,
                  "notify_at": null,
                  "recheck_at": null,
                  "orbit": "not a field we know"
                },
                "geometry": {
                  "magnitude": null,
                  "brightness_code": "BLAZING",
                  "tail_length_deg": 12.5
                },
                "weather": null,
                "evaluation": {
                  "is_worth_looking": false,
                  "reason_code": "TOO_FAINT",
                  "confidence": 0.42
                },
                "tips": ["UNKNOWN_TIP"]
              }]
            }
        """.trimIndent()
        val api = api { respond(payload, HttpStatusCode.OK, jsonHeaders) }

        val forecast = api.forecast(0.0, 0.0).value()

        val comet = forecast.events.single()
        assertEquals("COMET", comet.category)
        assertEquals("BLAZING", comet.geometry.brightnessCode)
        assertEquals(listOf("UNKNOWN_TIP"), comet.tips)
        assertNull(comet.weather)
        assertNull(forecast.tonight.dusk)
    }

    @Test
    fun `invalid coordinates are reported as such`() = runBlocking {
        val api = api {
            respond("""{"error": "INVALID_COORDINATES"}""", HttpStatusCode.BadRequest, jsonHeaders)
        }

        assertEquals(ApiError.InvalidCoordinates, api.forecast(999.0, 0.0).error())
    }

    @Test
    fun `an invalid version code is reported as such`() = runBlocking {
        val api = api {
            respond("""{"error": "INVALID_VERSION_CODE"}""", HttpStatusCode.BadRequest, jsonHeaders)
        }

        assertEquals(ApiError.InvalidVersionCode, api.appVersion(-1).error())
    }

    @Test
    fun `other failures keep their status`() = runBlocking {
        val api = api { respond("upstream exploded", HttpStatusCode.InternalServerError) }

        assertEquals(ApiError.UnexpectedStatus(500), api.forecast(40.4, -3.7).error())
    }

    @Test
    fun `a transport failure becomes Offline`() = runBlocking {
        val api = api { throw IOException("no route to host") }

        assertTrue(api.forecast(40.4, -3.7).error() is ApiError.Offline)
    }

    @Test
    fun `an unreadable body becomes Unreadable`() = runBlocking {
        val api = api { respond("""{"events": "not a list"}""", HttpStatusCode.OK, jsonHeaders) }

        assertTrue(api.forecast(40.4, -3.7).error() is ApiError.Unreadable)
    }

    @Test
    fun `the version gate parses`() = runBlocking {
        val api = api { respond(fixture("app-version.json"), HttpStatusCode.OK, jsonHeaders) }

        val version = api.appVersion(1).value()

        assertEquals(1, version.minVersionCode)
        assertEquals(1, version.latestVersionCode)
        assertEquals("NONE", version.action)
    }

    @Test
    fun `coordinates leave the device rounded to one decimal place`() = runBlocking {
        var query: String? = null
        val api = api {
            query = it.url.encodedQuery
            respond(fixture("sky-forecast.json"), HttpStatusCode.OK, jsonHeaders)
        }

        api.forecast(40.416775, -3.703790)

        assertEquals("lat=40.4&lon=-3.7", query)
    }

    private fun api(
        handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
    ): SkyForecastApi = KtorSkyForecastApi(
        http = HttpClient(MockEngine(handler)) { expectSuccess = false },
        json = Json { ignoreUnknownKeys = true },
        baseUrl = "https://api.example.test",
    )

    private fun fixture(name: String): String =
        checkNotNull(javaClass.getResource("/fixtures/$name")) { "missing fixture $name" }.readText()

    private fun <T> ApiResult<T>.value(): T = (this as? ApiResult.Success)?.value
        ?: throw AssertionError("expected Success, got $this")

    private fun ApiResult<*>.error(): ApiError = (this as? ApiResult.Failure)?.error
        ?: throw AssertionError("expected Failure, got this Success")
}
