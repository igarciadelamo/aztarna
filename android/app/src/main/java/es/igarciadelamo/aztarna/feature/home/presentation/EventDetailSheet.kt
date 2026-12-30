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
 * The detail sheet: everything the API already decided, plus the tips, which are codes the app
 * localizes. No numbers are calculated here.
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
            Text(
                text = factsLine(event),
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = stringResource(R.string.detail_peak, rememberTimeText(event.peakTime)),
                style = MaterialTheme.typography.bodyMedium,
            )
            event.cloudCoverPercent?.let { cloud ->
                Text(
                    text = stringResource(R.string.detail_clouds, cloud),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            val direction = event.peakDirection ?: event.endDirection
            directionLabel(direction)?.let {
                Text(
                    text = stringResource(R.string.fact_direction, it),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            event.maxElevationDeg?.let { elevation ->
                Text(
                    text = stringResource(R.string.fact_elevation, elevation.roundToInt()),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

            Text(
                text = event.notifyAt?.let { stringResource(R.string.detail_alert, rememberTimeText(it)) }
                    ?: stringResource(R.string.detail_no_alert),
                style = MaterialTheme.typography.bodyMedium,
            )

            val tips = tipLabels(event.tipCodes, max = 5)
            if (tips.isNotEmpty()) {
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                Text(
                    text = stringResource(R.string.detail_tips_title),
                    style = MaterialTheme.typography.titleSmall,
                )
                tips.forEach { tip ->
                    Text(
                        text = "• $tip",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
    }
}
