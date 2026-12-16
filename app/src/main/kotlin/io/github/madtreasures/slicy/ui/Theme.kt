package io.github.madtreasures.slicy.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import io.github.madtreasures.slicy.R

/** The colours of the app: a dark screen that is lit in cyan, blue and purple. There is no light variant. */
object SlicyColors {
    val Background = Color(0xFF05070D)
    val BackgroundRaised = Color(0xFF0A0F1C)
    val Surface = Color(0xFF0E1422)
    val SurfaceHigh = Color(0xFF151C2E)
    val SurfaceHighest = Color(0xFF1B2439)
    val Hairline = Color(0xFF1E2A44)
    val Outline = Color(0xFF34436A)

    val Cyan = Color(0xFF1FE5F0)
    val Blue = Color(0xFF3D7BFF)
    val Purple = Color(0xFF9B4DFF)
    val Green = Color(0xFF22E57A)
    val Amber = Color(0xFFFFB547)
    val Red = Color(0xFFFF5A5F)

    val Text = Color(0xFFF2F6FF)
    val TextSecondary = Color(0xFF9AA6BF)
    val TextDisabled = Color(0xFF5B6680)

    /** Text and icons on a cyan button. */
    val OnCyan = Color(0xFF031418)

    /** The colours of progress and light, from the start to the leading edge. */
    val Glow = listOf(Purple, Blue, Cyan)

    fun glowBrush(): Brush = Brush.horizontalGradient(Glow)

    /** The colour at [position] (0 to 1) of the way from purple over blue to cyan. */
    fun glowAt(position: Float): Color {
        val t = position.coerceIn(0f, 1f) * (Glow.size - 1)
        val index = t.toInt().coerceAtMost(Glow.size - 2)
        return androidx.compose.ui.graphics.lerp(Glow[index], Glow[index + 1], t - index)
    }
}

private val ColorScheme = darkColorScheme(
    primary = SlicyColors.Cyan,
    onPrimary = SlicyColors.OnCyan,
    primaryContainer = Color(0xFF0B3A46),
    onPrimaryContainer = Color(0xFFB5F8FC),
    inversePrimary = Color(0xFF007A83),
    secondary = SlicyColors.Blue,
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFF152A5C),
    onSecondaryContainer = Color(0xFFD5E2FF),
    tertiary = SlicyColors.Purple,
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFF34185E),
    onTertiaryContainer = Color(0xFFE6D5FF),
    error = SlicyColors.Red,
    onError = Color(0xFF2B0507),
    errorContainer = Color(0xFF3A1216),
    onErrorContainer = Color(0xFFFFC9CB),
    background = SlicyColors.Background,
    onBackground = SlicyColors.Text,
    surface = SlicyColors.Background,
    onSurface = SlicyColors.Text,
    surfaceVariant = SlicyColors.SurfaceHigh,
    onSurfaceVariant = SlicyColors.TextSecondary,
    surfaceTint = Color.Transparent,
    inverseSurface = SlicyColors.SurfaceHighest,
    inverseOnSurface = SlicyColors.Text,
    outline = SlicyColors.Outline,
    outlineVariant = SlicyColors.Hairline,
    scrim = Color(0xFF000000),
    surfaceBright = SlicyColors.SurfaceHighest,
    surfaceDim = SlicyColors.Background,
    surfaceContainerLowest = SlicyColors.Background,
    surfaceContainerLow = SlicyColors.BackgroundRaised,
    surfaceContainer = SlicyColors.Surface,
    surfaceContainerHigh = SlicyColors.SurfaceHigh,
    surfaceContainerHighest = SlicyColors.SurfaceHighest,
)

/** The wide, bold face of names, titles and numbers. It comes with the app; nothing is loaded from a network. */
val DisplayFont = FontFamily(
    Font(R.font.montserrat_semibold, FontWeight.SemiBold),
    Font(R.font.montserrat_bold, FontWeight.Bold),
)

private fun display(size: Int, weight: FontWeight, lineHeight: Int) =
    TextStyle(fontFamily = DisplayFont, fontWeight = weight, fontSize = size.sp, lineHeight = lineHeight.sp, letterSpacing = 0.sp)

private fun body(size: Int, weight: FontWeight, lineHeight: Int, spacing: Double = 0.0) =
    TextStyle(fontWeight = weight, fontSize = size.sp, lineHeight = lineHeight.sp, letterSpacing = spacing.sp)

private val Type = Typography(
    displayLarge = display(64, FontWeight.Bold, 68),
    displayMedium = display(44, FontWeight.Bold, 50),
    displaySmall = display(34, FontWeight.Bold, 40),
    headlineLarge = display(30, FontWeight.Bold, 36),
    headlineMedium = display(26, FontWeight.Bold, 32),
    headlineSmall = display(23, FontWeight.Bold, 28),
    titleLarge = display(20, FontWeight.SemiBold, 26),
    titleMedium = display(16, FontWeight.SemiBold, 22),
    titleSmall = display(14, FontWeight.SemiBold, 20),
    bodyLarge = body(16, FontWeight.Normal, 23),
    bodyMedium = body(14, FontWeight.Normal, 20, 0.1),
    bodySmall = body(12, FontWeight.Normal, 17, 0.2),
    labelLarge = display(15, FontWeight.SemiBold, 20),
    labelMedium = body(13, FontWeight.Medium, 17, 0.2),
    labelSmall = body(11, FontWeight.Medium, 15, 0.3),
)

/** Numbers that do not jump sideways while they count: all digits are equally wide. */
const val TABULAR_NUMBERS = "tnum"

/** The light around large text. */
fun glowShadow(color: Color, radius: Float = 28f): Shadow = Shadow(color = color.copy(alpha = 0.55f), blurRadius = radius)

/** The app's own dark look. It does not follow the light or dark mode of the system: it is the same everywhere. */
@Composable
fun SlicyTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = ColorScheme, typography = Type, content = content)
}
