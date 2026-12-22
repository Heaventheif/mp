package app.player.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.material3.Typography
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp

val GreenPrimary = Color(0xFF00E676)
val GreenDim = Color(0xFF00B25D)

val GreenSoft = Color(0xFF8AF5B5)
val ScreenBackground = Color(0xFF000000)
val Surface1 = Color(0xFF0D0D0D)
val Surface2 = Color(0xFF161616)
val Surface3 = Color(0xFF1E1E1E)
val TextPrimary = Color(0xFFEDEDED)
val TextSecondary = Color(0xFF9B9B9B)
val OutlineDark = Color(0xFF2A2A2A)

val OverlayScrim = Color(0xB3000000)
val OverlayChip = Color(0x99000000)
val OverlayPanel = Color(0xF20A0A0A)
val OverlayPanelTranslucent = Color(0x8C0A0A0A)
val OverlayHairline = Color(0x33FFFFFF)
val OverlayIconMuted = Color(0xCCFFFFFF)
val OverlayTextMuted = Color(0x99FFFFFF)
val OverlayTrackInactive = Color(0x4DFFFFFF)

private val DarkColors = darkColorScheme(
    primary = GreenPrimary,
    onPrimary = Color(0xFF00290F),
    secondary = GreenDim,
    onSecondary = Color(0xFF00290F),
    secondaryContainer = Color(0xFF0B3B20),
    onSecondaryContainer = GreenSoft,
    background = ScreenBackground,
    onBackground = TextPrimary,
    surface = ScreenBackground,
    onSurface = TextPrimary,
    surfaceVariant = Surface2,
    onSurfaceVariant = TextSecondary,
    surfaceContainerLowest = Color(0xFF000000),
    surfaceContainerLow = Color(0xFF0A0A0A),
    surfaceContainer = Surface1,
    surfaceContainerHigh = Surface2,
    surfaceContainerHighest = Surface3,
    outline = OutlineDark,
    outlineVariant = OutlineDark,
    surfaceTint = GreenPrimary,
    error = Color(0xFFCF6679),
    onError = Color(0xFF000000)
)

private val AppTypography = Typography(
    titleLarge = TextStyle(fontSize = 22.sp, lineHeight = 30.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 17.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.Normal),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 22.sp, fontWeight = FontWeight.Normal),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 18.sp, fontWeight = FontWeight.Normal),
    labelLarge = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontSize = 11.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium)
)

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(Corner.medium),
    large = RoundedCornerShape(Corner.large),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun PlayerTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkColors,
        shapes = AppShapes,
        typography = AppTypography,
        content = content
    )
}
