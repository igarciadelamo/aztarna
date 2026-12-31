package es.igarciadelamo.aztarna.core.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import es.igarciadelamo.aztarna.core.database.AztarnaDatabase
import es.igarciadelamo.aztarna.core.database.ForecastDao
import es.igarciadelamo.aztarna.core.datastore.SavedLocation
import es.igarciadelamo.aztarna.core.datastore.SettingsDataSource
import es.igarciadelamo.aztarna.core.network.ApiError
import es.igarciadelamo.aztarna.core.network.ApiResult
import es.igarciadelamo.aztarna.core.network.SkyForecastApi
import es.igarciadelamo.aztarna.core.network.dto.AppVersionDto
import es.igarciadelamo.aztarna.core.network.dto.ForecastResponseDto
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
class ForecastRepositoryTest {

    private val json = Json { ignoreUnknownKeys = true }
    private val fixture: ForecastResponseDto = json.decodeFromString(
        checkNotNull(javaClass.getResource("/fixtures/sky-forecast.json")).readText(),
    )

    private lateinit var database: AztarnaDatabase
    private lateinit var dao: ForecastDao

    private val api = FakeSkyForecastApi()
    private val settings = FakeSettings(SavedLocation(40.4, -3.7, "Madrid"))

    /** The fixture's `valid_until` is 2026-12-31T07:07:01Z. */
    private val clock = MoveableClock("2026-12-31T06:00:00Z")

    private lateinit var repository: ForecastRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AztarnaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = database.forecastDao()
        repository = ForecastRepository(api = api, dao = dao, settings = settings, clock = clock)
    }

    @After
    fun tearDown() = database.close()

    @Test
    fun `without a saved location the screen says so instead of loading forever`() = runBlocking {
        settings.current = null

        assertEquals(
            HomeUiState.Error(HomeError.NO_LOCATION, null),
            repository.state.awaitState(),
        )
    }

    @Test
    fun `a sync puts the forecast on screen`() = runBlocking {
        api.response = ApiResult.Success(fixture)

        assertTrue(repository.refresh())

        val state = repository.state.awaitState { it is HomeUiState.Success } as HomeUiState.Success
        assertEquals(3, state.forecast.events.size)
        assertEquals("PARTLY_CLOUDY", state.forecast.cache.conditionCode)
        assertFalse(state.stale)
    }

    @Test
    fun `airplane mode keeps showing what was already stored`() = runBlocking {
        api.response = ApiResult.Success(fixture)
        repository.refresh()
        // The night is over and the refresh fails: the cache is all there is, and it is stale.
        clock.moveTo("2026-12-31T09:00:00Z")
        api.response = ApiResult.Failure(ApiError.Offline(RuntimeException("no network")))

        assertFalse(repository.refresh())

        val state = repository.state.awaitState { it is HomeUiState.Error } as HomeUiState.Error
        assertEquals(HomeError.OFFLINE, state.error)
        assertEquals(3, state.cached!!.events.size)
    }

    @Test
    fun `a failed background refresh does not hide a fresh forecast`() = runBlocking {
        api.response = ApiResult.Success(fixture)
        repository.refresh()
        api.response = ApiResult.Failure(ApiError.Offline(RuntimeException("no network")))

        repository.refresh()

        val state = repository.state.awaitState { it is HomeUiState.Success } as HomeUiState.Success
        assertFalse(state.stale)
        assertEquals(3, state.forecast.events.size)
    }

    @Test
    fun `a forecast for another city is never shown`() = runBlocking {
        api.response = ApiResult.Success(fixture)
        repository.refresh()

        // Same valid_until, different place: Bilbao.
        settings.current = SavedLocation(43.3, -2.9, "Bilbao")

        assertEquals(HomeUiState.Loading, repository.state.awaitState())
    }

    @Test
    fun `a fresh cache is not fetched again`() = runBlocking {
        api.response = ApiResult.Success(fixture)
        repository.refresh()
        val callsAfterFirstSync = api.calls

        val synced = repository.refreshIfNeeded()

        assertTrue(synced)
        assertEquals(callsAfterFirstSync, api.calls)
    }

    @Test
    fun `an expired cache is fetched again`() = runBlocking {
        api.response = ApiResult.Success(fixture)
        repository.refresh()
        val callsAfterFirstSync = api.calls
        clock.moveTo("2026-12-31T09:00:00Z")

        repository.refreshIfNeeded()

        assertEquals(callsAfterFirstSync + 1, api.calls)
    }

    @Test
    fun `a changed location is fetched again even if the cache is fresh`() = runBlocking {
        api.response = ApiResult.Success(fixture)
        repository.refresh()
        val callsAfterFirstSync = api.calls
        settings.current = SavedLocation(43.3, -2.9, "Bilbao")

        repository.refreshIfNeeded()

        assertEquals(callsAfterFirstSync + 1, api.calls)
    }

    @Test
    fun `a server reply the app cannot read keeps the old cache`() = runBlocking {
        api.response = ApiResult.Success(fixture)
        repository.refresh()
        clock.moveTo("2026-12-31T09:00:00Z")
        api.response = ApiResult.Failure(ApiError.Unreadable(RuntimeException("bad json")))

        repository.refresh()

        val state = repository.state.awaitState { it is HomeUiState.Error } as HomeUiState.Error
        assertEquals(HomeError.SERVER, state.error)
        assertEquals(3, state.cached!!.events.size)
    }

    /** Bounded wait: a state that never arrives fails the test instead of hanging CI. */
    private suspend fun Flow<HomeUiState>.awaitState(
        predicate: (HomeUiState) -> Boolean = { true },
    ): HomeUiState = withTimeout(5_000) { first(predicate) }

    private class MoveableClock(start: String) : Clock() {
        private var now: Instant = Instant.parse(start)

        fun moveTo(instant: String) {
            now = Instant.parse(instant)
        }

        override fun instant(): Instant = now
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = this
    }

    private class FakeSkyForecastApi : SkyForecastApi {
        var response: ApiResult<ForecastResponseDto> = ApiResult.Failure(ApiError.Offline(RuntimeException()))
        var calls = 0

        override suspend fun forecast(latitude: Double, longitude: Double): ApiResult<ForecastResponseDto> {
            calls++
            return response
        }

        override suspend fun appVersion(versionCode: Int): ApiResult<AppVersionDto> =
            error("the repository does not use the version gate")
    }

    private class FakeSettings(initial: SavedLocation?) : SettingsDataSource {
        private val flow = MutableStateFlow(initial)

        override val location: Flow<SavedLocation?> = flow

        /** What the user has stored; tests write here the way #12 will. */
        var current: SavedLocation?
            get() = flow.value
            set(value) {
                flow.value = value
            }

        override suspend fun setLocation(location: SavedLocation) {
            flow.value = location
        }

        override val nightVision: Flow<Boolean> = MutableStateFlow(false)

        override suspend fun setNightVision(enabled: Boolean) = Unit
    }
}
