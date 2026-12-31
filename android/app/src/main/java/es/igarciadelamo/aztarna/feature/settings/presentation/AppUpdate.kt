package es.igarciadelamo.aztarna.feature.settings.presentation

import android.app.Activity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import es.igarciadelamo.aztarna.R
import es.igarciadelamo.aztarna.core.data.VersionGate
import es.igarciadelamo.aztarna.core.data.VersionGateState
import es.igarciadelamo.aztarna.core.update.AppUpdateLauncher
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * The version gate's screen side: checks on every foreground start, shows the force screen or the
 * suggestion, and hands the update flow to Play (PRODUCT.md §5).
 */
@HiltViewModel
class AppUpdateViewModel @Inject constructor(
    private val gate: VersionGate,
    private val launcher: AppUpdateLauncher,
) : ViewModel() {

    val state: StateFlow<VersionGateState> = gate.state
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), VersionGateState())

    /** Called on every `ON_START`, which is "app start" and "back to the foreground". */
    fun check() {
        viewModelScope.launch { gate.check() }
    }

    fun dismissSuggestion() {
        viewModelScope.launch { gate.dismissSuggestion() }
    }

    fun startUpdate(activity: Activity, immediate: Boolean) {
        viewModelScope.launch { launcher.start(activity, immediate) }
    }

    /**
     * Starts the immediate flow once per process. The Play dialog pauses the activity, so launching
     * it from every recomposition of the force screen would reopen it as soon as the user came back.
     */
    fun startImmediateOnce(activity: Activity) {
        if (immediateStarted) return
        immediateStarted = true
        startUpdate(activity, immediate = true)
    }

    private var immediateStarted = false
}

/**
 * The FORCE_UPDATE screen: there is no way around it, because the server already said this version
 * cannot talk to the API. It starts the immediate update on its own and keeps a button for retries.
 */
@Composable
fun UpdateRequiredScreen(
    onStartUpdate: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LaunchedEffect(Unit) { onStartUpdate() }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_brand_badge),
            contentDescription = null,
            modifier = Modifier.size(72.dp),
            // The mark keeps its own two colours instead of inheriting the content tint.
            tint = Color.Unspecified,
        )
        Text(
            text = stringResource(R.string.update_required_title),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = stringResource(R.string.update_required_body),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Button(onClick = onStartUpdate) {
            Text(stringResource(R.string.update_action))
        }
    }
}

/** The SUGGEST_UPDATE notice: dismissible, and gone for good once the server names a newer code. */
@Composable
fun SuggestUpdateNotice(
    onStartUpdate: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Row(
            modifier = Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.update_suggest_title),
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = stringResource(R.string.update_suggest_body),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            TextButton(onClick = onStartUpdate) {
                Text(stringResource(R.string.update_action))
            }
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.update_later))
            }
        }
    }
}
