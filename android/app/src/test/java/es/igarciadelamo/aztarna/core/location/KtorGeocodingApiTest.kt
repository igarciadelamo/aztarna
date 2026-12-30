package es.igarciadelamo.aztarna.core.location

import es.igarciadelamo.aztarna.core.network.ApiError
import es.igarciadelamo.aztarna.core.network.ApiResult
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class KtorGeocodingApiTest {

    private val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")

    /** Trimmed from a real answer, unknown fields included on purpose. */
    private val bilbao = """
        {
          "results": [
            {
              "id": 3128026,
              "name": "Bilbao",
              "latitude": 43.26271,
              "longitude": -2.92528,
              "elevation": 19.0,
              "feature_code": "PPLA2",
              "country_code": "ES",
              "admin1_id": 3336903,
              "timezone": "Europe/Madrid",
              "population": 345821,
              "country_id": 2510769,
              "country": "Spain",
              "admin1": "Basque Country"
            }
          ],
          "generationtime_ms": 0.8
        }
    """.trimIndent()

    @Test
    fun `a city search parses the answer`() = runBlocking {
        val api = api { respond(bilbao, HttpStatusCode.OK, jsonHeaders) }

        val cities = api.search("bilbao").value()

        val city = cities.single()
        assertEquals("Bilbao", city.name)
        assertEquals(43.26271, city.latitude, 0.0)
        assertEquals("Bilbao, Basque Country, Spain", city.label())
    }

    @Test
    fun `the query goes to the geocoding endpoint with the typed name`() = runBlocking {
        var url: String? = null
        val api = api {
            url = it.url.toString()
            respond(bilbao, HttpStatusCode.OK, jsonHeaders)
        }

        api.search("Bilbao", count = 3)

        assertTrue(url!!.startsWith("https://geocoding-api.open-meteo.com/v1/search"))
        assertTrue(url!!.contains("name=Bilbao"))
        assertTrue(url!!.contains("count=3"))
    }

    @Test
    fun `no results is an empty list, not a failure`() = runBlocking {
        val api = api { respond("""{"generationtime_ms": 0.3}""", HttpStatusCode.OK, jsonHeaders) }

        assertEquals(emptyList<CityDto>(), api.search("nowhere").value())
    }

    @Test
    fun `a rejection keeps its status`() = runBlocking {
        val api = api { respond("""{"error": true, "reason": "Parameter 'name' is required"}""", HttpStatusCode.BadRequest) }

        assertEquals(ApiError.UnexpectedStatus(400), api.search("").error())
    }

    @Test
    fun `a transport failure becomes Offline`() = runBlocking {
        val api = api { throw IOException("offline") }

        assertTrue(api.search("bilbao").error() is ApiError.Offline)
    }

    private fun api(handler: suspend io.ktor.client.engine.mock.MockRequestHandleScope.(io.ktor.client.request.HttpRequestData) -> io.ktor.client.request.HttpResponseData): GeocodingApi =
        KtorGeocodingApi(
            http = HttpClient(MockEngine(handler)) { expectSuccess = false },
            json = Json { ignoreUnknownKeys = true },
        )

    private fun <T> ApiResult<T>.value(): T = (this as? ApiResult.Success)?.value
        ?: throw AssertionError("expected Success, got $this")

    private fun ApiResult<*>.error(): ApiError = (this as? ApiResult.Failure)?.error
        ?: throw AssertionError("expected Failure, got a Success")
}
