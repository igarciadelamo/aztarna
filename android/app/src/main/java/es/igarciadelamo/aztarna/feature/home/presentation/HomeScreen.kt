package es.igarciadelamo.aztarna.feature.home.presentation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import es.igarciadelamo.aztarna.R
import es.igarciadelamo.aztarna.core.ui.theme.AztarnaTheme
import es.igarciadelamo.aztarna.feature.settings.presentation.CityPickerDialog
import es.igarciadelamo.aztarna.feature.settings.presentation.LocationSetup
import es.igarciadelamo.aztarna.feature.settings.presentation.LocationViewModel

/**
 * The single screen described in PRODUCT.md §3. Until a location exists nothing can be fetched, so
 * the first thing a fresh install shows is the location card; the forecast itself lands in #17.
 */
@Composable
fun HomeScreen(
    modifier: Modifier = Modifier,
    viewModel: LocationViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    if (state.needsLocation) {
        LocationSetup(
            state = state,
            onUseDeviceLocation = viewModel::useDeviceLocation,
            onCancelLocating = viewModel::cancelLocating,
            onPermissionDenied = viewModel::onPermissionDenied,
            onChooseCity = viewModel::openCityPicker,
            modifier = modifier,
        )
    } else {
        ForecastPlaceholder(modifier)
    }

    state.picker?.let { picker ->
        CityPickerDialog(
            state = picker,
            onQueryChange = viewModel::onQueryChange,
            onSearch = viewModel::searchCities,
            onSelect = viewModel::selectCity,
            onDismiss = viewModel::closeCityPicker,
        )
    }
}

@Composable
private fun ForecastPlaceholder(modifier: Modifier = Modifier) {
    Scaffold(modifier = modifier.fillMaxSize()) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = stringResource(R.string.home_title),
                style = MaterialTheme.typography.headlineMedium,
            )
            Text(
                text = stringResource(R.string.home_placeholder),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun ForecastPlaceholderPreview() {
    AztarnaTheme {
        ForecastPlaceholder()
    }
}
