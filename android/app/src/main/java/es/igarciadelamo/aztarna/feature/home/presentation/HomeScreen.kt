package es.igarciadelamo.aztarna.feature.home.presentation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import es.igarciadelamo.aztarna.feature.settings.presentation.CityPickerDialog
import es.igarciadelamo.aztarna.feature.settings.presentation.LocationSetup
import es.igarciadelamo.aztarna.feature.settings.presentation.LocationViewModel
import es.igarciadelamo.aztarna.feature.settings.presentation.NightVisionViewModel

/**
 * The single screen of PRODUCT.md §3. Two states own the whole screen: no location yet (nothing can
 * be fetched, so the card asks), and the forecast itself.
 *
 * The `Scaffold` is what keeps content out from under the status and navigation bars: the activity
 * draws edge to edge, so without it the hero card slides under the clock.
 */
@Composable
fun HomeScreen(
    modifier: Modifier = Modifier,
    locationViewModel: LocationViewModel = hiltViewModel(),
    homeViewModel: HomeViewModel = hiltViewModel(),
    nightVisionViewModel: NightVisionViewModel = hiltViewModel(),
) {
    val location by locationViewModel.state.collectAsStateWithLifecycle()
    val state by homeViewModel.state.collectAsStateWithLifecycle()
    val nightVision by nightVisionViewModel.enabled.collectAsStateWithLifecycle()

    Scaffold(modifier = modifier.fillMaxSize()) { insets ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(insets),
        ) {
            if (location.needsLocation) {
                LocationSetup(
                    state = location,
                    onUseDeviceLocation = locationViewModel::useDeviceLocation,
                    onCancelLocating = locationViewModel::cancelLocating,
                    onPermissionDenied = locationViewModel::onPermissionDenied,
                    onChooseCity = locationViewModel::openCityPicker,
                )
            } else {
                HomeContent(
                    state = state,
                    onRefresh = homeViewModel::refresh,
                    nightVision = nightVision,
                    onToggleNightVision = nightVisionViewModel::toggle,
                )
            }
        }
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
