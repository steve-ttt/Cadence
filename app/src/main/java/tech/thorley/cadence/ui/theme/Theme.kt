package tech.thorley.cadence.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val PaperSurface = Color(0xFFFAF8F5)
val PaperOnSurface = Color(0xFF1C1B1A)
val PaperOnSurfaceVariant = Color(0xFF5B5955)
val IndigoPrimary = Color(0xFF2B3A67)
val IndigoPrimaryContainer = Color(0xFFDCE1F9)
val IndigoOnPrimaryContainer = Color(0xFF14204A)
val SecondaryContainer = Color(0xFFE4E1EC)
val OnSecondaryContainer = Color(0xFF2A2933)
val SurfaceContainerLowest = Color(0xFFFFFFFF)
val SurfaceContainerLow = Color(0xFFF4F1EC)
val SurfaceContainer = Color(0xFFEEEAE3)
val SurfaceContainerHigh = Color(0xFFE7E3DB)
val OutlineColor = Color(0xFFC9C4BB)
val OutlineVariantColor = Color(0xFFE1DCD4)
val OkGreen = Color(0xFF1F6B45)
val OkGreenContainer = Color(0xFFD5EEDD)
val WarnContainer = Color(0xFFFBE7C6)

private val CadenceColorScheme = lightColorScheme(
    primary = IndigoPrimary,
    onPrimary = Color.White,
    primaryContainer = IndigoPrimaryContainer,
    onPrimaryContainer = IndigoOnPrimaryContainer,
    secondary = IndigoPrimary,
    secondaryContainer = SecondaryContainer,
    onSecondaryContainer = OnSecondaryContainer,
    background = PaperSurface,
    onBackground = PaperOnSurface,
    surface = PaperSurface,
    onSurface = PaperOnSurface,
    onSurfaceVariant = PaperOnSurfaceVariant,
    surfaceContainerLowest = SurfaceContainerLowest,
    surfaceContainerLow = SurfaceContainerLow,
    surfaceContainer = SurfaceContainer,
    surfaceContainerHigh = SurfaceContainerHigh,
    outline = OutlineColor,
    outlineVariant = OutlineVariantColor
)

@Composable
fun CadenceTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = CadenceColorScheme,
        content = content
    )
}
