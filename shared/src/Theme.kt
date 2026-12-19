@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package dev.mote.client

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** The mote and the ground of the mark in brand/mote.svg. */
private val MoteAmber = Color(0xFFFFB347)
private val MoteNavy = Color(0xFF101826)

private val Dark = darkColorScheme(
    primary = MoteAmber,
    onPrimary = Color(0xFF432C00),
    primaryContainer = Color(0xFF604000),
    onPrimaryContainer = Color(0xFFFFDDB0),
    secondary = Color(0xFFB9C6EA),
    onSecondary = Color(0xFF233052),
    secondaryContainer = Color(0xFF3A4669),
    onSecondaryContainer = Color(0xFFD9E2FF),
    tertiary = Color(0xFF8FD5C4),
    onTertiary = Color(0xFF00382F),
    tertiaryContainer = Color(0xFF005045),
    onTertiaryContainer = Color(0xFFABF2E0),
    background = MoteNavy,
    onBackground = Color(0xFFE1E2EB),
    surface = MoteNavy,
    onSurface = Color(0xFFE1E2EB),
    surfaceVariant = Color(0xFF434750),
    onSurfaceVariant = Color(0xFFC4C6D1),
    outline = Color(0xFF8D909A),
    outlineVariant = Color(0xFF434750),
    surfaceDim = MoteNavy,
    surfaceBright = Color(0xFF353942),
    surfaceContainerLowest = Color(0xFF0A0E15),
    surfaceContainerLow = Color(0xFF171B23),
    surfaceContainer = Color(0xFF1B1F28),
    surfaceContainerHigh = Color(0xFF262A32),
    surfaceContainerHighest = Color(0xFF30353D),
)

private val Light = lightColorScheme(
    primary = Color(0xFF7E5700),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFDDB0),
    onPrimaryContainer = Color(0xFF281900),
    secondary = Color(0xFF525E84),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD9E2FF),
    onSecondaryContainer = Color(0xFF0D1B3D),
    tertiary = Color(0xFF006B5C),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFABF2E0),
    onTertiaryContainer = Color(0xFF00201B),
    background = Color(0xFFF9F9FF),
    onBackground = Color(0xFF191C22),
    surface = Color(0xFFF9F9FF),
    onSurface = Color(0xFF191C22),
    surfaceVariant = Color(0xFFE0E2ED),
    onSurfaceVariant = Color(0xFF434750),
    outline = Color(0xFF747780),
    outlineVariant = Color(0xFFC4C6D1),
    surfaceDim = Color(0xFFD9D9E1),
    surfaceBright = Color(0xFFF9F9FF),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF3F3FB),
    surfaceContainer = Color(0xFFEDEDF5),
    surfaceContainerHigh = Color(0xFFE7E8F0),
    surfaceContainerHighest = Color(0xFFE1E2EA),
)

/** Material 3 Expressive with Mote's own colors. [dark] is forced over a host's desktop, where it reads best. */
@Composable
fun MoteTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    MaterialExpressiveTheme(
        colorScheme = if (dark) Dark else Light,
        motionScheme = MotionScheme.expressive(),
        content = content,
    )
}
