package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val LightColorScheme = lightColorScheme(
    primary = OpticalNavyLight,
    onPrimary = Color.White,
    primaryContainer = OpticalIndigoSoft,
    onPrimaryContainer = OpticalNavy,
    secondary = ScannerTeal,
    onSecondary = Color.White,
    secondaryContainer = ScannerTealContainer,
    onSecondaryContainer = Color(0xFF003831),
    tertiary = AmberFocus,
    onTertiary = Color.White,
    tertiaryContainer = AmberFocusContainer,
    onTertiaryContainer = Color(0xFF452400),
    background = PaperCanvas,
    onBackground = InkPrimary,
    surface = PaperSurface,
    onSurface = InkPrimary,
    surfaceVariant = PaperSurfaceVariant,
    onSurfaceVariant = InkSecondary,
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = PaperSurfaceContainer,
    surfaceContainer = PaperSurfaceContainer,
    surfaceContainerHigh = PaperSurfaceVariant,
    outline = PaperOutline,
    outlineVariant = PaperOutlineVariant,
    error = CrimsonError,
    onError = Color.White,
    errorContainer = CrimsonErrorContainer,
    onErrorContainer = Color(0xFF5D1310),
)

private val DarkColorScheme = darkColorScheme(
    primary = DarkPrimary,
    onPrimary = DarkOnPrimary,
    primaryContainer = DarkPrimaryContainer,
    onPrimaryContainer = DarkOnPrimaryContainer,
    secondary = ScannerTealBright,
    onSecondary = Color(0xFF003731),
    secondaryContainer = DarkSecondaryContainer,
    onSecondaryContainer = DarkOnSecondaryContainer,
    tertiary = Color(0xFFFBBF24),
    onTertiary = Color(0xFF422006),
    tertiaryContainer = Color(0xFF5C3408),
    onTertiaryContainer = Color(0xFFFDE68A),
    background = ObsidianCanvas,
    onBackground = DarkInkPrimary,
    surface = ObsidianSurface,
    onSurface = DarkInkPrimary,
    surfaceVariant = ObsidianSurfaceVariant,
    onSurfaceVariant = DarkInkSecondary,
    surfaceContainerLowest = ObsidianCanvas,
    surfaceContainerLow = ObsidianSurface,
    surfaceContainer = ObsidianSurfaceContainer,
    surfaceContainerHigh = ObsidianSurfaceVariant,
    outline = ObsidianOutline,
    outlineVariant = ObsidianOutlineVariant,
    error = Color(0xFFF28B82),
    onError = Color(0xFF5B1210),
    errorContainer = Color(0xFF6B1E1B),
    onErrorContainer = Color(0xFFFAD2CF),
)

val SmartPaperShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun SmartPaperTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme,
        typography = SmartPaperTypography,
        shapes = SmartPaperShapes,
        content = content
    )
}
