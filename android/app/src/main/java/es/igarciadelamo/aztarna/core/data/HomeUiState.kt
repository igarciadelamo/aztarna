package es.igarciadelamo.aztarna.core.data

import es.igarciadelamo.aztarna.core.database.CelestialEventEntity
import es.igarciadelamo.aztarna.core.database.ForecastCacheEntity

/** What Home renders (PRODUCT.md §6). Unidirectional: the repository emits it, the screen draws it. */
sealed interface HomeUiState {

    /** No stored forecast for the current location yet, and none has arrived. */
    data object Loading : HomeUiState

    /**
     * A forecast to show. [stale] means `now >= valid_until`: the data is still the last thing the
     * server said, but a new night may already have started.
     */
    data class Success(val forecast: Forecast, val stale: Boolean) : HomeUiState

    /**
     * Something went wrong and it is worth telling the user. [cached] is the last stored forecast
     * when there is one, so a stale agenda can be shown under a "could not refresh" note instead of
     * an empty screen; it is null when there is nothing to fall back to.
     */
    data class Error(val error: HomeError, val cached: Forecast?) : HomeUiState
}

/** A stored response: the `tonight` block and the events that came with it, read together. */
data class Forecast(
    val cache: ForecastCacheEntity,
    val events: List<CelestialEventEntity>,
)

/** Why the screen has no fresh forecast. The app maps each case to its own copy. */
enum class HomeError {
    /** No approximate location and no city picked yet: nothing can be fetched. */
    NO_LOCATION,

    /** The device could not reach the server. */
    OFFLINE,

    /** The server answered, but with an error or something the app could not read. */
    SERVER,
}
