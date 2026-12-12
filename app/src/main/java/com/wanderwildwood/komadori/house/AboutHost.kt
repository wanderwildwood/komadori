package com.wanderwildwood.komadori.house

import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalCursorBlinkEnabled
import com.mudita.mmd.ThemeMMD

/*
 * Stop Motion is always dark: a black ground, because pale surfaces beside the viewfinder skew
 * how an exposure reads. The shared About and Licenses are drawn in MMD's black-on-white scheme
 * and turned by DarkMode's inverting filter when dark mode is on; this app has no DarkMode (it
 * is excepted from that round, and DarkModeInit is not in the manifest, so DarkMode.on stays
 * false and the filter never touches the viewfinder). So the About gets its dark here instead:
 * the same two colours, swapped, as the colour scheme itself.
 *
 * This is the one place the Views app and the Compose About meet besides AboutActivity.
 */

/** White on black: MMD's two colours in the other order. Every role set, none left unspecified. */
val komadoriDark = darkColorScheme(
    primary = Color.White,
    onPrimary = Color.Black,
    primaryContainer = Color.White,
    onPrimaryContainer = Color.Black,
    inversePrimary = Color.Black,
    secondary = Color.Black,
    onSecondary = Color.White,
    secondaryContainer = Color.White,
    onSecondaryContainer = Color.Black,
    tertiary = Color.Black,
    onTertiary = Color.White,
    tertiaryContainer = Color.White,
    onTertiaryContainer = Color.Black,
    background = Color.Black,
    onBackground = Color.White,
    surface = Color.Black,
    onSurface = Color.White,
    surfaceVariant = Color.Black,
    onSurfaceVariant = Color.White,
    surfaceTint = Color.Black,
    inverseSurface = Color.Black,
    inverseOnSurface = Color.White,
    error = Color.White,
    onError = Color.Black,
    errorContainer = Color.Black,
    onErrorContainer = Color.White,
    outline = Color.White,
    outlineVariant = Color.White,
    scrim = Color.Black,
    surfaceBright = Color.Black,
    surfaceDim = Color.Black,
    surfaceContainer = Color.Black,
    surfaceContainerHigh = Color.Black,
    surfaceContainerHighest = Color.Black,
    surfaceContainerLow = Color.Black,
    surfaceContainerLowest = Color.Black,
)

/** The theme of the About screens: MMD, the house type scale, white on black, a steady cursor. */
@Composable
fun AboutTheme(content: @Composable () -> Unit) {
    ThemeMMD(colorScheme = komadoriDark, typography = houseTypography) {
        CompositionLocalProvider(LocalCursorBlinkEnabled provides false) { content() }
    }
}
