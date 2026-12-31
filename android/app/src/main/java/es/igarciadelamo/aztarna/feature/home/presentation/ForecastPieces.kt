package es.igarciadelamo.aztarna.feature.home.presentation

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.intl.Locale as ComposeLocale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import es.igarciadelamo.aztarna.R
import es.igarciadelamo.aztarna.core.data.Forecast
import es.igarciadelamo.aztarna.core.database.CelestialEventEntity
import es.igarciadelamo.aztarna.core.ui.labels.brightnessLabel
import es.igarciadelamo.aztarna.core.ui.labels.conditionLabel
import es.igarciadelamo.aztarna.core.ui.labels.directionLabel
import es.igarciadelamo.aztarna.core.ui.labels.heightLabel
import es.igarciadelamo.aztarna.core.ui.labels.reasonLabel
import es.igarciadelamo.aztarna.core.ui.labels.targetLabel
import java.time.ZoneId
import java.util.Locale
import kotlin.math.roundToInt

/**
 * The one thing worth reading first: tonight's verdict. Either the highlighted event, or an honest
 * rest state that says why there is nothing and when the next chance is (PRODUCT.md §5).
 */
@Composable
internal fun HeroCard(forecast: Forecast, modifier: Modifier = Modifier) {
    val highlight = forecast.events.firstOrNull { it.id == forecast.cache.highlightEventId }

    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            conditionLabel(forecast.cache.conditionCode)?.let { condition ->
                Text(
                    text = stringResource(R.string.hero_condition, condition),
                    style = MaterialTheme.typography.labelLarge,
                )
            }

            if (highlight != null) {
                HeroEvent(highlight)
            } else {
                HeroRest(forecast)
            }
        }
    }
}

@Composable
private fun HeroEvent(event: CelestialEventEntity) {
    Text(
        text = targetLabel(event.target) ?: event.target,
        style = MaterialTheme.typography.headlineSmall,
    )

    val labels = listOfNotNull(brightnessLabel(event.brightnessCode), heightLabel(event.heightCode))
    if (labels.isNotEmpty()) {
        Text(text = labels.joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
    }

    Text(
        text = factsLine(event),
        style = MaterialTheme.typography.bodyMedium,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )

    CountdownText(event, style = MaterialTheme.typography.titleMedium)

    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        SkyDome(event = event, modifier = Modifier.padding(top = 4.dp), size = 132.dp)
    }
}

@Composable
private fun HeroRest(forecast: Forecast) {
    Text(
        text = stringResource(R.string.hero_rest_title),
        style = MaterialTheme.typography.headlineSmall,
    )

    val next = forecast.events.firstOrNull { it.id == forecast.cache.nextWorthwhileEventId }
    if (next == null) {
        Text(
            text = stringResource(R.string.hero_nothing),
            style = MaterialTheme.typography.bodyMedium,
        )
        return
    }

    val zone = ZoneId.systemDefault()
    val locale = ComposeLocale.current.platformLocale
    val whenText = rememberThreeLines(next, zone, locale)
    Text(
        text = stringResource(R.string.hero_next_chance, whenText),
        style = MaterialTheme.typography.bodyMedium,
    )
}

/** "Perseids · Fri 2 Jan, 21:30", so the rest state says when to look again. */
@Composable
private fun rememberThreeLines(
    next: CelestialEventEntity,
    zone: ZoneId,
    locale: Locale,
): String {
    val name = targetLabel(next.target) ?: next.target
    val date = ForecastFormat.date(ForecastFormat.nightOf(next.windowStart, zone), locale)
    val time = ForecastFormat.time(next.windowStart, zone, locale)
    return "$name · $date, $time"
}

/** "21:39 – 21:45 · up to 32° · look SW", skipping whatever the event does not carry. */
@Composable
internal fun factsLine(event: CelestialEventEntity): String {
    val parts = buildList {
        add(
            stringResource(
                R.string.fact_window,
                rememberTimeText(event.windowStart),
                rememberTimeText(event.windowEnd),
            ),
        )
        event.maxElevationDeg?.let { add(stringResource(R.string.fact_elevation, it.roundToInt())) }
        val direction = event.startDirection ?: event.peakDirection
        directionLabel(direction)?.let { add(stringResource(R.string.fact_direction, it)) }
    }
    return parts.joinToString(" · ")
}

/** Live countdown to the window, then "Now" while it lasts, then "Finished". */
@Composable
internal fun CountdownText(
    event: CelestialEventEntity,
    style: androidx.compose.ui.text.TextStyle,
) {
    val now = rememberNowMs()
    val text = when {
        now < event.windowStart -> stringResource(R.string.countdown_in, durationText(event.windowStart - now))
        now <= event.windowEnd -> stringResource(R.string.countdown_now)
        else -> stringResource(R.string.countdown_over)
    }
    Text(text = text, style = style, color = MaterialTheme.colorScheme.primary)
}

/** Night heading: "Tonight", "Tomorrow", or the local date for anything further out. */
@Composable
internal fun NightHeader(zone: ZoneId, date: java.time.LocalDate) {
    val todayNight = ForecastFormat.nightOf(System.currentTimeMillis(), zone)
    val label = when (date) {
        todayNight -> stringResource(R.string.night_tonight)
        todayNight.plusDays(1) -> stringResource(R.string.night_tomorrow)
        else -> ForecastFormat.date(date, ComposeLocale.current.platformLocale)
    }
    Text(
        text = label,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 8.dp),
    )
}

@Composable
internal fun AgendaRow(event: CelestialEventEntity, onClick: () -> Unit) {
    val dimmed = !event.isWorthLooking
    val alpha = if (dimmed) 0.45f else 1f

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = targetLabel(event.target) ?: event.target,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha),
                )
                val secondary = if (dimmed) {
                    reasonLabel(event.reasonCode)
                } else {
                    listOfNotNull(brightnessLabel(event.brightnessCode), heightLabel(event.heightCode))
                        .joinToString(" · ")
                        .ifEmpty { null }
                }
                secondary?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha),
                    )
                }
            }
            Text(
                text = rememberTimeText(event.windowStart),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha),
            )
        }
    }
}
