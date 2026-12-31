package es.igarciadelamo.aztarna.core.ui.theme

import androidx.compose.ui.graphics.Color

// Night sky palette: near-black surfaces so the screen does not wash out the sky, a moonlight
// primary for text and actions, and amber reserved for anything that means "go outside".
val NightBackground = Color(0xFF080C15)
val NightSurface = Color(0xFF0F1522)
val NightSurfaceVariant = Color(0xFF1B2333)
val Moonlight = Color(0xFF9CC2FF)
val OnMoonlight = Color(0xFF0A1A33)
val MoonlightContainer = Color(0xFF243B5E)
val OnMoonlightContainer = Color(0xFFD7E3FF)
val Starlight = Color(0xFFE6EAF2)
val StarlightMuted = Color(0xFFB3BCCC)
val Amber = Color(0xFFFFC46B)
val OnAmber = Color(0xFF2A1A00)
val Outline = Color(0xFF54606F)

// Night vision: near-black surfaces and one desaturated red, dim enough to read in the dark without
// throwing away the eyes' adaptation. The point is low luminance, not a red version of the normal
// theme: no card painted in colour, no bright accent, nothing that glows against a black sky.
val DarkRedBackground = Color(0xFF000000)
val DarkRedSurface = Color(0xFF0A0404)
val DarkRedSurfaceVariant = Color(0xFF140707)
val EmberPrimary = Color(0xFFC05A48)
val OnEmber = Color(0xFF000000)
val EmberContainer = Color(0xFF0A0404)
val OnEmberContainer = Color(0xFFB05445)
val EmberSecondary = Color(0xFFC05A48)
val EmberOnSurface = Color(0xFFB05445)
val EmberOnSurfaceVariant = Color(0xFF7E3A2E)
val EmberOutline = Color(0xFF2A0D0A)
