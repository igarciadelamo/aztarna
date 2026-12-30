package es.igarciadelamo.aztarna.core.data

import es.igarciadelamo.aztarna.core.database.CelestialEventEntity
import es.igarciadelamo.aztarna.core.database.ForecastCacheEntity
import es.igarciadelamo.aztarna.core.database.ForecastDao
import es.igarciadelamo.aztarna.core.database.toCacheEntity
import es.igarciadelamo.aztarna.core.database.toEventEntities
import es.igarciadelamo.aztarna.core.datastore.SavedLocation
import es.igarciadelamo.aztarna.core.datastore.SettingsDataSource
import es.igarciadelamo.aztarna.core.network.ApiError
import es.igarciadelamo.aztarna.core.network.ApiResult
import es.igarciadelamo.aztarna.core.network.SkyForecastApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Clock
import java.time.format.DateTimeParseException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.round

/**
 * Offline-first coordinator (PRODUCT.md §3, §6): Room is the single source of truth, the network only
 * writes into it, and the screen reads [state].
 *
 * Two rules make the offline behaviour predictable:
 * - a stored forecast is only shown for the location it was computed for, so changing city never
 *   shows the previous city's sky;
 * - a failed refresh is only surfaced when there is nothing fresh to show, so a background failure
 *   does not wipe a perfectly good forecast off the screen.
 */
@Singleton
class ForecastRepository @Inject constructor(
    private val api: SkyForecastApi,
    private val dao: ForecastDao,
    private val settings: SettingsDataSource,
    private val clock: Clock,
) {
    private val lastError = MutableStateFlow<HomeError?>(null)

    /** Serializes refreshes: two screens or a worker asking at once must not double-fetch. */
    private val refreshLock = Mutex()

    val state: Flow<HomeUiState> = combine(
        settings.location,
        dao.observeCache(),
        dao.observeEvents(),
        lastError,
    ) { location, cache, events, error ->
        render(location, cache, events, error)
    }

    /**
     * Fetches and stores a new forecast, whatever is in Room. Returns true when the network answered
     * and the cache was replaced.
     */
    suspend fun refresh(): Boolean = refreshLock.withLock {
        val location = settings.location.first()
            ?: return@withLock fail(HomeError.NO_LOCATION)

        when (val result = api.forecast(location.latitude, location.longitude)) {
            is ApiResult.Success -> store(
                result.value.toCacheEntity(location.latitude, location.longitude),
                result.value.toEventEntities(),
            )
            is ApiResult.Failure -> fail(result.error.toHomeError())
        }
    }

    /**
     * What the screen calls when it opens: syncs only when the stored forecast cannot be trusted —
     * there is none, it belongs to another location, or `valid_until` has passed.
     */
    suspend fun refreshIfNeeded(): Boolean {
        val location = settings.location.first() ?: return fail(HomeError.NO_LOCATION)
        val cache = dao.observeCache().first()
        val usable = cache != null &&
            cache.belongsTo(location) &&
            clock.millis() < cache.validUntil
        return if (usable) true else refresh()
    }

    private suspend fun store(
        cache: ForecastCacheEntity,
        events: List<CelestialEventEntity>,
    ): Boolean = try {
        dao.replaceForecast(cache, events)
        lastError.value = null
        true
    } catch (cause: DateTimeParseException) {
        // A timestamp we cannot read is a server contract break; keep the previous cache.
        lastError.value = HomeError.SERVER
        false
    }

    private fun fail(error: HomeError): Boolean {
        lastError.value = error
        return false
    }

    private fun render(
        location: SavedLocation?,
        cache: ForecastCacheEntity?,
        events: List<CelestialEventEntity>,
        error: HomeError?,
    ): HomeUiState {
        if (location == null) return HomeUiState.Error(HomeError.NO_LOCATION, null)

        val forecast = cache?.takeIf { it.belongsTo(location) }?.let { Forecast(it, events) }
            ?: return if (error == null) HomeUiState.Loading else HomeUiState.Error(error, null)

        val stale = clock.millis() >= forecast.cache.validUntil
        return if (error != null && stale) {
            HomeUiState.Error(error, forecast)
        } else {
            HomeUiState.Success(forecast, stale)
        }
    }
}

private fun ForecastCacheEntity.belongsTo(location: SavedLocation): Boolean =
    round(latitude * 10) == round(location.latitude * 10) &&
        round(longitude * 10) == round(location.longitude * 10)

private fun ApiError.toHomeError(): HomeError = when (this) {
    is ApiError.Offline -> HomeError.OFFLINE
    // INVALID_COORDINATES is our own bug (we rounded them), and the rest are server-side failures.
    ApiError.InvalidCoordinates, ApiError.InvalidVersionCode -> HomeError.SERVER
    is ApiError.UnexpectedStatus -> HomeError.SERVER
    is ApiError.Unreadable -> HomeError.SERVER
}
