package es.igarciadelamo.aztarna.core.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

// One scheme only. The app is read after dusk, so following the system light theme or Material You
// would either flash white or repaint the brand palette with wallpaper colours.
private val DarkColors = darkColorScheme(
    primary = Moonlight,
    onPrimary = OnMoonlight,
    primaryContainer = MoonlightContainer,
    onPrimaryContainer = OnMoonlightContainer,
    secondary = Amber,
    onSecondary = OnAmber,
    tertiary = StarlightMuted,
    onTertiary = NightBackground,
    background = NightBackground,
    onBackground = Starlight,
    surface = NightSurface,
    onSurface = Starlight,
    surfaceVariant = NightSurfaceVariant,
    onSurfaceVariant = StarlightMuted,
    outline = Outline,
)

/** Red-only scheme for night vision: same layout, no blue or green light to ruin dark adaptation. */
private val NightVisionColors = darkColorScheme(
    primary = EmberPrimary,
    onPrimary = OnEmber,
    primaryContainer = EmberContainer,
    onPrimaryContainer = OnEmberContainer,
    secondary = EmberSecondary,
    onSecondary = OnEmber,
    tertiary = EmberOnSurfaceVariant,
    onTertiary = DarkRedBackground,
    background = DarkRedBackground,
    onBackground = EmberOnSurface,
    surface = DarkRedSurface,
    onSurface = EmberOnSurface,
    surfaceVariant = DarkRedSurfaceVariant,
    onSurfaceVariant = EmberOnSurfaceVariant,
    outline = EmberOutline,
)

@Composable
fun AztarnaTheme(
    nightVision: Boolean = false,
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (nightVision) NightVisionColors else DarkColors,
        typography = Typography,
        content = content,
    )
}
