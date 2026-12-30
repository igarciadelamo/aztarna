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

@Composable
fun AztarnaTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkColors,
        typography = Typography,
        content = content,
    )
}
