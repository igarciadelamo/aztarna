package es.igarciadelamo.aztarna.feature.home.presentation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import es.igarciadelamo.aztarna.R
import es.igarciadelamo.aztarna.core.data.Forecast
import es.igarciadelamo.aztarna.core.data.HomeError
import es.igarciadelamo.aztarna.core.data.HomeUiState
import es.igarciadelamo.aztarna.core.database.CelestialEventEntity
import java.time.ZoneId

/** Loading, error, cache notice and the list itself. The screen never shows an empty forecast. */
@Composable
internal fun HomeContent(
    state: HomeUiState,
    onRefresh: () -> Unit,
    nightVision: Boolean,
    onToggleNightVision: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var selected by remember { mutableStateOf<CelestialEventEntity?>(null) }

    when (state) {
        HomeUiState.Loading -> Loading(modifier)

        is HomeUiState.Error -> {
            val cached = state.cached
            if (cached == null) {
                ErrorState(state.error, onRefresh, modifier)
            } else {
                ForecastList(
                    forecast = cached,
                    notice = Notice.RefreshFailed,
                    onRefresh = onRefresh,
                    onSelect = { selected = it },
                    nightVision = nightVision,
                    onToggleNightVision = onToggleNightVision,
                    modifier = modifier,
                )
            }
        }

        is HomeUiState.Success -> ForecastList(
            forecast = state.forecast,
            notice = if (state.stale) Notice.Stale else null,
            onRefresh = onRefresh,
            onSelect = { selected = it },
            nightVision = nightVision,
            onToggleNightVision = onToggleNightVision,
            modifier = modifier,
        )
    }

    selected?.let { event ->
        EventDetailSheet(event = event, onDismiss = { selected = null })
    }
}

@Composable
private fun ForecastList(
    forecast: Forecast,
    notice: Notice?,
    onRefresh: () -> Unit,
    onSelect: (CelestialEventEntity) -> Unit,
    nightVision: Boolean,
    onToggleNightVision: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val zone = remember(forecast.events) { ZoneId.systemDefault() }
    val nights = remember(forecast.events) { ForecastFormat.groupByNight(forecast.events, zone) }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = onToggleNightVision) {
                    Text(
                        stringResource(
                            if (nightVision) R.string.night_vision_on else R.string.night_vision_off,
                        ),
                    )
                }
            }
        }

        item { HeroCard(forecast) }

        if (notice != null) {
            item { NoticeBar(notice, onRefresh) }
        }

        if (nights.isEmpty()) {
            item {
                Text(
                    text = stringResource(R.string.hero_nothing),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }

        nights.forEach { night ->
            item(key = "night-${night.date}") { NightHeader(zone, night.date) }
            items(night.events, key = { it.id }) { event ->
                AgendaRow(event = event, onClick = { onSelect(event) })
            }
        }
    }
}

/** Why the list is not fresh. Retry is always offered; a stale list is useful, a blank one is not. */
internal enum class Notice { Stale, RefreshFailed }

@Composable
private fun NoticeBar(notice: Notice, onRefresh: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(
                    when (notice) {
                        Notice.Stale -> R.string.notice_stale
                        Notice.RefreshFailed -> R.string.notice_failed
                    },
                ),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onRefresh) { Text(stringResource(R.string.action_retry)) }
        }
    }
}

@Composable
private fun Loading(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator()
    }
}

@Composable
private fun ErrorState(error: HomeError, onRefresh: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = stringResource(
                when (error) {
                    HomeError.OFFLINE -> R.string.error_offline
                    HomeError.SERVER -> R.string.error_server
                    // The location card owns this case; the error state just says something true.
                    HomeError.NO_LOCATION -> R.string.location_no_signal
                },
            ),
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
        )
        TextButton(onClick = onRefresh) { Text(stringResource(R.string.action_retry)) }
    }
}
