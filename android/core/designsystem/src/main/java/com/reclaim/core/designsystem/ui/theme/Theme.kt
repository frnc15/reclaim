package com.reclaim.core.designsystem.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

private val DarkColors = darkColorScheme(
    primary = Indigo300,
    onPrimary = Indigo900,
    primaryContainer = Indigo600,
    onPrimaryContainer = Color.White,
    secondary = Emerald400,
    onSecondary = Emerald950,
    secondaryContainer = Emerald600,
    onSecondaryContainer = Color.White,
    tertiary = Amber300,
    onTertiary = Color(0xFF3A2606),
    tertiaryContainer = Amber700,
    onTertiaryContainer = Color.White,
    background = Ink900,
    onBackground = InkText,
    surface = Ink800,
    onSurface = InkText,
    surfaceVariant = Ink700,
    onSurfaceVariant = InkMuted,
    outline = InkOutline,
    error = Red400,
    onError = Color(0xFF3B070A),
)

private val LightColors = lightColorScheme(
    primary = Indigo600,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE0E7FF),
    onPrimaryContainer = Indigo900,
    secondary = Emerald600,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFCCFBF1),
    onSecondaryContainer = Emerald950,
    tertiary = Amber700,
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFEF3C7),
    onTertiaryContainer = Color(0xFF451A03),
    background = Paper900,
    onBackground = PaperText,
    surface = PaperSurface,
    onSurface = PaperText,
    surfaceVariant = PaperVariant,
    onSurfaceVariant = PaperMuted,
    outline = PaperOutline,
    error = Red800,
    onError = Color.White,
)

/**
 * Semantics that Material 3 has no slot for. [timeEarned] is always emerald: minutes gained
 * from a completed challenge. [limitReached] is always amber: a budget that is spent or close.
 */
@Immutable
data class ReclaimExtraColors(
    val timeEarned: Color,
    val limitReached: Color,
    val productiveUsage: Color,
    val entertainmentUsage: Color,
)

val LocalReclaimExtraColors = staticCompositionLocalOf {
    ReclaimExtraColors(
        timeEarned = Emerald600,
        limitReached = Amber700,
        productiveUsage = Indigo600,
        entertainmentUsage = Color(0xFF9333EA),
    )
}

private val DarkExtraColors = ReclaimExtraColors(
    timeEarned = Emerald400,
    limitReached = Amber300,
    productiveUsage = Indigo300,
    entertainmentUsage = Color(0xFFC084FC),
)

private val LightExtraColors = ReclaimExtraColors(
    timeEarned = Emerald600,
    limitReached = Amber700,
    productiveUsage = Indigo600,
    entertainmentUsage = Color(0xFF9333EA),
)

@Composable
fun ReclaimTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    // Dynamic colour is deliberately off: a screen-time app communicates through colour
    // constancy, and wallpaper-derived palettes would break what green means.
    val colorScheme = if (darkTheme) DarkColors else LightColors
    val extraColors = if (darkTheme) DarkExtraColors else LightExtraColors

    androidx.compose.runtime.CompositionLocalProvider(
        LocalReclaimExtraColors provides extraColors,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = ReclaimTypography,
            content = content,
        )
    }
}
