package es.igarciadelamo.aztarna.feature.settings.presentation

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import es.igarciadelamo.aztarna.R
import es.igarciadelamo.aztarna.core.location.CityDto

/**
 * The screen that stands between "app installed" and "app can fetch anything". It is a real state,
 * not an error: without a location the product cannot work, so the card offers both ways out and
 * never leaves the user without a next step.
 */
@Composable
fun LocationSetup(
    state: LocationUiState,
    onUseDeviceLocation: () -> Unit,
    onCancelLocating: () -> Unit,
    onPermissionDenied: () -> Unit,
    onChooseCity: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted -> if (granted) onUseDeviceLocation() else onPermissionDenied() }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = stringResource(R.string.location_title),
            style = MaterialTheme.typography.headlineMedium,
        )
        Text(
            text = stringResource(R.string.location_body),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )

        ProblemMessage(state.problem)

        Button(
            onClick = {
                if (context.hasCoarseLocation()) {
                    onUseDeviceLocation()
                } else {
                    permission.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
                }
            },
            enabled = !state.locating,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (state.locating) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
                Text(
                    text = stringResource(R.string.location_locating),
                    modifier = Modifier.padding(start = 12.dp),
                )
            } else {
                Text(stringResource(R.string.location_use_device))
            }
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (state.locating) {
                TextButton(onClick = onCancelLocating) { Text(stringResource(R.string.action_cancel)) }
            }
            TextButton(onClick = onChooseCity) { Text(stringResource(R.string.location_choose_city)) }
        }
    }
}

@Composable
private fun ProblemMessage(problem: LocationProblem?) {
    val text = when (problem) {
        null -> return
        LocationProblem.PERMISSION_DENIED -> R.string.location_permission_denied
        LocationProblem.PROVIDER_DISABLED -> R.string.location_provider_disabled
        LocationProblem.NO_SIGNAL -> R.string.location_no_signal
    }
    Text(
        text = stringResource(text),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.secondary,
        textAlign = TextAlign.Center,
    )
}

@Composable
fun CityPickerDialog(
    state: CityPickerUiState,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    onSelect: (CityDto) -> Unit,
    onDismiss: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }

    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(),
        title = { Text(stringResource(R.string.city_picker_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = state.query,
                    onValueChange = onQueryChange,
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focus),
                    singleLine = true,
                    label = { Text(stringResource(R.string.city_picker_hint)) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { onSearch() }),
                    enabled = !state.searching,
                )

                when {
                    state.searching -> CircularProgressIndicator(modifier = Modifier.size(20.dp))
                    state.failed -> Text(
                        text = stringResource(R.string.city_picker_failed),
                        color = MaterialTheme.colorScheme.secondary,
                    )
                    state.searched && state.cities.isEmpty() -> Text(
                        text = stringResource(R.string.city_picker_empty),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    else -> Column {
                        state.cities.forEach { city ->
                            TextButton(onClick = { onSelect(city) }) { Text(city.label()) }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onSearch, enabled = state.query.isNotBlank() && !state.searching) {
                Text(stringResource(R.string.city_picker_search))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

private fun Context.hasCoarseLocation(): Boolean =
    ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED
