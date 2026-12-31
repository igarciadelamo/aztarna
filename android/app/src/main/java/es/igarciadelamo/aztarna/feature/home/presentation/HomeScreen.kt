package es.igarciadelamo.aztarna.feature.home.presentation

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import es.igarciadelamo.aztarna.core.ui.AztarnaTopBar
import es.igarciadelamo.aztarna.feature.settings.presentation.AboutScreen
import es.igarciadelamo.aztarna.feature.settings.presentation.AppUpdateViewModel
import es.igarciadelamo.aztarna.feature.settings.presentation.CityPickerDialog
import es.igarciadelamo.aztarna.feature.settings.presentation.LocationSetup
import es.igarciadelamo.aztarna.feature.settings.presentation.LocationViewModel
import es.igarciadelamo.aztarna.feature.settings.presentation.SuggestUpdateNotice
import es.igarciadelamo.aztarna.feature.settings.presentation.UpdateRequiredScreen

private enum class Destination { Forecast, About }

/**
 * The single screen of PRODUCT.md §3, with two destinations: the forecast and About. A navigation
 * library would be one dependency for one switch, so `rememberSaveable` and `BackHandler` do the job
 * until a second real destination exists.
 *
 * The version gate (PRODUCT.md §5) is checked on every foreground start and, when it says
 * `FORCE_UPDATE`, replaces the whole screen: a blocked version has nothing useful to show.
 */
@Composable
fun HomeScreen(
    modifier: Modifier = Modifier,
    locationViewModel: LocationViewModel = hiltViewModel(),
    homeViewModel: HomeViewModel = hiltViewModel(),
    updateViewModel: AppUpdateViewModel = hiltViewModel(),
) {
    val location by locationViewModel.state.collectAsStateWithLifecycle()
    val state by homeViewModel.state.collectAsStateWithLifecycle()
    val update by updateViewModel.state.collectAsStateWithLifecycle()
    val activity = LocalActivity.current
    var destination by rememberSaveable { mutableStateOf(Destination.Forecast) }

    LifecycleEventEffect(Lifecycle.Event.ON_START) { updateViewModel.check() }

    if (update.isBlocked) {
        UpdateRequiredScreen(
            onStartUpdate = { activity?.let { updateViewModel.startImmediateOnce(it) } },
            modifier = modifier,
        )
        return
    }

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
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(insets),
        ) {
            if (update.showSuggestion) {
                SuggestUpdateNotice(
                    onStartUpdate = {
                        activity?.let { updateViewModel.startUpdate(it, immediate = false) }
                    },
                    onDismiss = updateViewModel::dismissSuggestion,
                )
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxSize(),
            ) {
                when (destination) {
                    Destination.About -> AboutScreen(
                        latestVersionCode = update.latestVersionCode,
                        minVersionCode = update.minVersionCode,
                    )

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
