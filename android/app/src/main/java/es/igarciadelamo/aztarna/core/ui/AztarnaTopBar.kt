package es.igarciadelamo.aztarna.core.ui

import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import es.igarciadelamo.aztarna.R

/**
 * The app's face: the trails mark, the wordmark, and exactly one way out of Home (About). On the
 * About screen the same bar carries a back arrow instead, so navigation stays one place.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AztarnaTopBar(
    modifier: Modifier = Modifier,
    onAbout: (() -> Unit)? = null,
    onBack: (() -> Unit)? = null,
) {
    val onAboutScreen = onBack != null

    TopAppBar(
        modifier = modifier,
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background,
            titleContentColor = MaterialTheme.colorScheme.onBackground,
            navigationIconContentColor = MaterialTheme.colorScheme.onBackground,
            actionIconContentColor = MaterialTheme.colorScheme.onBackground,
        ),
        navigationIcon = {
            if (onAboutScreen) {
                IconButton(onClick = { onBack?.invoke() }) {
                    Icon(
                        painter = painterResource(R.drawable.ic_back),
                        contentDescription = stringResource(R.string.action_back),
                        tint = MaterialTheme.colorScheme.onBackground,
                    )
                }
            } else {
                Icon(
                    painter = painterResource(R.drawable.ic_brand_badge),
                    contentDescription = null,
                    modifier = Modifier.size(32.dp),
                    // The mark keeps its own two colours instead of inheriting the bar's tint.
                    tint = androidx.compose.ui.graphics.Color.Unspecified,
                )
            }
        },
        title = {
            if (onAboutScreen) {
                Text(
                    text = stringResource(R.string.about_title),
                    style = MaterialTheme.typography.titleMedium,
                )
            } else {
                Text(
                    text = stringResource(R.string.app_name),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 3.sp,
                )
            }
        },
        actions = {
            if (!onAboutScreen) {
                TextButton(onClick = { onAbout?.invoke() }) {
                    Text(stringResource(R.string.about_title))
                }
            }
        },
    )
}
