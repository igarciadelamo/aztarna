package es.igarciadelamo.aztarna.feature.home.presentation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import es.igarciadelamo.aztarna.R
import es.igarciadelamo.aztarna.core.database.CelestialEventEntity
import es.igarciadelamo.aztarna.core.database.tipCodes
import es.igarciadelamo.aztarna.core.ui.labels.brightnessLabel
import es.igarciadelamo.aztarna.core.ui.labels.directionLabel
import es.igarciadelamo.aztarna.core.ui.labels.heightLabel
import es.igarciadelamo.aztarna.core.ui.labels.reasonLabel
import es.igarciadelamo.aztarna.core.ui.labels.targetLabel
import es.igarciadelamo.aztarna.core.ui.labels.tipLabels
import kotlin.math.roundToInt

/**
 * The detail sheet: one labelled line per fact, because the compact card line repeats values and
 * leaves the reader guessing which direction is which (it appears in the west and peaks south-west).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EventDetailSheet(event: CelestialEventEntity, onDismiss: () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = targetLabel(event.target) ?: event.target,
                style = MaterialTheme.typography.headlineSmall,
            )

            val labels = listOfNotNull(
                brightnessLabel(event.brightnessCode),
                heightLabel(event.heightCode),
                reasonLabel(event.reasonCode),
            )
            if (labels.isNotEmpty()) {
                Text(
                    text = labels.joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

            Text(
                text = stringResource(R.string.detail_facts_title),
                style = MaterialTheme.typography.titleSmall,
            )

            FactRow(
                stringResource(
                    R.string.detail_window,
                    rememberTimeText(event.windowStart),
                    rememberTimeText(event.windowEnd),
                ),
            )
            FactRow(stringResource(R.string.detail_peak, rememberTimeText(event.peakTime)))

            // Satellites have a path: where it appears and where it peaks are different facts.
            directionLabel(event.startDirection)?.let {
                FactRow(stringResource(R.string.detail_appears, it))
            }
            directionLabel(event.peakDirection)?.let {
                FactRow(
                    if (event.startDirection != null) {
                        stringResource(R.string.detail_highest, it)
                    } else {
                        stringResource(R.string.detail_look, it)
                    },
                )
            }
            event.maxElevationDeg?.let {
                FactRow(stringResource(R.string.detail_elevation, it.roundToInt()))
            }
            event.cloudCoverPercent?.let {
                FactRow(stringResource(R.string.detail_clouds, it))
            }

            SkyDome(
                event = event,
                modifier = Modifier
                    .align(androidx.compose.ui.Alignment.CenterHorizontally)
                    .padding(vertical = 8.dp),
                size = 220.dp,
            )

            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

            FactRow(
                event.notifyAt
                    ?.let { stringResource(R.string.detail_alert, rememberTimeText(it)) }
                    ?: stringResource(R.string.detail_no_alert),
            )

            val tips = tipLabels(event.tipCodes, max = 5)
            if (tips.isNotEmpty()) {
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                Text(
                    text = stringResource(R.string.detail_tips_title),
                    style = MaterialTheme.typography.titleSmall,
                )
                tips.forEach { tip -> FactRow("• $tip") }
            }
        }
    }
}

@Composable
private fun FactRow(text: String) {
    Text(text = text, style = MaterialTheme.typography.bodyMedium)
}
