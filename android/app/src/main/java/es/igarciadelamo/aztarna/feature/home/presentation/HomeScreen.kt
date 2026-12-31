package es.igarciadelamo.aztarna.feature.home.presentation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import es.igarciadelamo.aztarna.core.ui.AztarnaTopBar
import es.igarciadelamo.aztarna.feature.settings.presentation.AboutScreen
import es.igarciadelamo.aztarna.feature.settings.presentation.CityPickerDialog
import es.igarciadelamo.aztarna.feature.settings.presentation.LocationSetup
import es.igarciadelamo.aztarna.feature.settings.presentation.LocationViewModel

private enum class Destination { Forecast, About }

/**
 * The single screen of PRODUCT.md §3, with two destinations: the forecast and About. A navigation
 * library would be one dependency for one switch, so `rememberSaveable` and `BackHandler` do the job
 * until a second real destination exists.
 */
@Composable
fun HomeScreen(
    modifier: Modifier = Modifier,
    locationViewModel: LocationViewModel = hiltViewModel(),
    homeViewModel: HomeViewModel = hiltViewModel(),
) {
    val location by locationViewModel.state.collectAsStateWithLifecycle()
    val state by homeViewModel.state.collectAsStateWithLifecycle()
    var destination by rememberSaveable { mutableStateOf(Destination.Forecast) }

    BackHandler(enabled = destination == Destination.About) {
        destination = Destination.Forecast
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            AztarnaTopBar(
                onAbout = if (destination == Destination.Forecast) {
                    { destination = Destination.About }
                } else {
                    null
                },
                onBack = if (destination == Destination.About) {
                    { destination = Destination.Forecast }
                } else {
                    null
                },
            )
        },
    ) { insets ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(insets),
        ) {
            when (destination) {
                Destination.About -> AboutScreen()

                Destination.Forecast -> if (location.needsLocation) {
                    LocationSetup(
                        state = location,
                        onUseDeviceLocation = locationViewModel::useDeviceLocation,
                        onCancelLocating = locationViewModel::cancelLocating,
                        onPermissionDenied = locationViewModel::onPermissionDenied,
                        onChooseCity = locationViewModel::openCityPicker,
                    )
                } else {
                    HomeContent(state = state, onRefresh = homeViewModel::refresh)
                }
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
