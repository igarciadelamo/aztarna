package es.igarciadelamo.aztarna.feature.home.presentation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import es.igarciadelamo.aztarna.feature.settings.presentation.CityPickerDialog
import es.igarciadelamo.aztarna.feature.settings.presentation.LocationSetup
import es.igarciadelamo.aztarna.feature.settings.presentation.LocationViewModel

/**
 * The single screen of PRODUCT.md §3. Two states own the whole screen: no location yet (nothing can
 * be fetched, so the card asks), and the forecast itself.
 */
@Composable
fun HomeScreen(
    modifier: Modifier = Modifier,
    locationViewModel: LocationViewModel = hiltViewModel(),
    homeViewModel: HomeViewModel = hiltViewModel(),
) {
    val location by locationViewModel.state.collectAsStateWithLifecycle()
    val state by homeViewModel.state.collectAsStateWithLifecycle()

    if (location.needsLocation) {
        LocationSetup(
            state = location,
            onUseDeviceLocation = locationViewModel::useDeviceLocation,
            onCancelLocating = locationViewModel::cancelLocating,
            onPermissionDenied = locationViewModel::onPermissionDenied,
            onChooseCity = locationViewModel::openCityPicker,
            modifier = modifier,
        )
    } else {
        HomeContent(
            state = state,
            onRefresh = homeViewModel::refresh,
            modifier = modifier,
        )
    }

    location.picker?.let { picker ->
        CityPickerDialog(
            state = picker,
            onQueryChange = locationViewModel::onQueryChange,
            onSearch = locationViewModel::searchCities,
            onSelect = locationViewModel::selectCity,
            onDismiss = locationViewModel::closeCityPicker,
        )
    }
}
