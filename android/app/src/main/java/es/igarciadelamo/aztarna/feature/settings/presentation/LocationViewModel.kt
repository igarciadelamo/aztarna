package es.igarciadelamo.aztarna.feature.settings.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import es.igarciadelamo.aztarna.core.data.ForecastRepository
import es.igarciadelamo.aztarna.core.data.HomeError
import es.igarciadelamo.aztarna.core.data.HomeUiState
import es.igarciadelamo.aztarna.core.datastore.SavedLocation
import es.igarciadelamo.aztarna.core.datastore.SettingsDataSource
import es.igarciadelamo.aztarna.core.location.CityDto
import es.igarciadelamo.aztarna.core.location.DeviceLocationSource
import es.igarciadelamo.aztarna.core.location.GeocodingApi
import es.igarciadelamo.aztarna.core.location.LocationFix
import es.igarciadelamo.aztarna.core.network.ApiResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** What the location card shows. */
data class LocationUiState(
    /** Nothing can be fetched until the user picks somewhere (ForecastRepository says NO_LOCATION). */
    val needsLocation: Boolean = false,
    /** A device fix is in flight; the button shows its own progress. */
    val locating: Boolean = false,
    val problem: LocationProblem? = null,
    /** Non-null while the city picker is open. */
    val picker: CityPickerUiState? = null,
)

enum class LocationProblem {
    /** The user said no to the permission dialog. */
    PERMISSION_DENIED,

    /** Location is switched off in system settings. */
    PROVIDER_DISABLED,

    /** Nothing came back in time, or the provider had no fix. Retry or pick a city instead. */
    NO_SIGNAL,
}

data class CityPickerUiState(
    val query: String = "",
    val cities: List<CityDto> = emptyList(),
    val searching: Boolean = false,
    val failed: Boolean = false,
    /** True after a search, so an empty list can say "nothing matches" instead of staying blank. */
    val searched: Boolean = false,
)

@HiltViewModel
class LocationViewModel @Inject constructor(
    private val deviceLocation: DeviceLocationSource,
    private val geocoding: GeocodingApi,
    private val settings: SettingsDataSource,
    private val repository: ForecastRepository,
) : ViewModel() {

    private val ui = MutableStateFlow(LocationUiState())

    val state: StateFlow<LocationUiState> = combine(
        ui,
        repository.state.map { it.needsLocation() }.distinctUntilChanged(),
    ) { current, needsLocation ->
        current.copy(needsLocation = needsLocation)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LocationUiState())

    private var locating: Job? = null

    /** The user tapped "Use my location" and already granted the permission. */
    fun useDeviceLocation() {
        if (ui.value.locating) return
        ui.update { it.copy(locating = true, problem = null) }
        locating = viewModelScope.launch {
            val fix = deviceLocation.current()
            when (fix) {
                is LocationFix.Found -> save(fix.location)
                LocationFix.PermissionDenied -> problem(LocationProblem.PERMISSION_DENIED)
                LocationFix.ProviderDisabled -> problem(LocationProblem.PROVIDER_DISABLED)
                LocationFix.Timeout, LocationFix.Unavailable -> problem(LocationProblem.NO_SIGNAL)
            }
            ui.update { it.copy(locating = false) }
        }
    }

    /** Abandons a fix that is taking too long; the request itself is cancelled with the job. */
    fun cancelLocating() {
        locating?.cancel()
        locating = null
        ui.update { it.copy(locating = false, problem = null) }
    }

    /** The permission dialog came back negative: offer the city picker, never a dead end. */
    fun onPermissionDenied() {
        ui.update { it.copy(locating = false, problem = LocationProblem.PERMISSION_DENIED) }
    }

    fun openCityPicker() {
        ui.update { it.copy(picker = CityPickerUiState()) }
    }

    fun closeCityPicker() {
        ui.update { it.copy(picker = null) }
    }

    fun onQueryChange(query: String) {
        ui.update { it.copy(picker = it.picker?.copy(query = query)) }
    }

    fun searchCities() {
        val picker = ui.value.picker ?: return
        val query = picker.query.trim()
        if (query.isEmpty() || picker.searching) return

        ui.update { it.copy(picker = picker.copy(searching = true, failed = false)) }
        viewModelScope.launch {
            when (val result = geocoding.search(query)) {
                is ApiResult.Success -> ui.update {
                    it.copy(
                        picker = it.picker?.copy(
                            searching = false,
                            searched = true,
                            failed = false,
                            cities = result.value,
                        ),
                    )
                }
                is ApiResult.Failure -> ui.update {
                    it.copy(picker = it.picker?.copy(searching = false, searched = true, failed = true))
                }
            }
        }
    }

    fun selectCity(city: CityDto) {
        ui.update { it.copy(picker = null) }
        viewModelScope.launch {
            // Rounded by SavedLocation.of() and again by SettingsDataSource: only ~11 km is kept.
            save(SavedLocation.of(city.latitude, city.longitude, city.label()))
        }
    }

    private suspend fun save(location: SavedLocation) {
        settings.setLocation(location)
        ui.update { it.copy(problem = null) }
        // The screen now has a location but no forecast for it: fetch right away.
        repository.refreshIfNeeded()
    }

    private fun problem(problem: LocationProblem) {
        ui.update { it.copy(problem = problem) }
    }
}

private fun HomeUiState.needsLocation(): Boolean =
    this is HomeUiState.Error && error == HomeError.NO_LOCATION
