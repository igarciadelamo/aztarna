package es.igarciadelamo.aztarna.feature.home.presentation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.intl.Locale as ComposeLocale
import es.igarciadelamo.aztarna.R
import kotlinx.coroutines.delay
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.ceil

/**
 * A clock that ticks while the countdown is on screen. One second, because the last minute of the
 * countdown is the one that matters; Compose only recomposes the text that reads it.
 */
@Composable
internal fun rememberNowMs(): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
    }
    return now
}

/** "8 min", "2 h 14 min". Minutes are rounded up, so 40 s never reads as "0 min". */
@Composable
internal fun durationText(millis: Long): String {
    val minutes = ceil(millis.coerceAtLeast(0) / 60_000.0).toLong()
    val hours = TimeUnit.MINUTES.toHours(minutes)
    return if (hours <= 0) {
        stringResource(R.string.duration_minutes, minutes)
    } else {
        stringResource(R.string.duration_hours_minutes, hours, minutes - TimeUnit.HOURS.toMinutes(hours))
    }
}

/**
 * Device-local short time, e.g. "21:39" or "9:39 PM". The locale comes from Compose, not
 * `Locale.getDefault()`: it has to change the format when the user changes the language.
 */
@Composable
internal fun rememberTimeText(epochMs: Long): String {
    val locale = ComposeLocale.current.platformLocale
    return remember(epochMs, locale) { ForecastFormat.time(epochMs, java.time.ZoneId.systemDefault(), locale) }
}
