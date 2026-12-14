package shop.diasplits.lister

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Extra colors the home screen uses that Material doesn't name. */
object Dia {
    val cream = Color(0xFFFFF6EC)
    val maroon = Color(0xFFA8235A)
    val pink = Color(0xFFF9BCD1)
    val blush = Color(0xFFFFD9E6)
    val card = Color.White
}

@OptIn(ExperimentalTextApi::class)
private fun nunito(w: Int) = Font(
    R.font.nunito, FontWeight(w),
    variationSettings = FontVariation.Settings(FontVariation.weight(w)),
)

@OptIn(ExperimentalTextApi::class)
val Nunito = FontFamily(nunito(400), nunito(500), nunito(600), nunito(700), nunito(800))

private val base = Typography()
private fun TextStyle.n(weight: FontWeight? = null) = copy(fontFamily = Nunito, fontWeight = weight ?: fontWeight)

val DiaType = Typography(
    displayLarge = base.displayLarge.n(FontWeight.ExtraBold),
    displayMedium = base.displayMedium.n(FontWeight.ExtraBold),
    displaySmall = base.displaySmall.n(FontWeight.ExtraBold),
    headlineLarge = base.headlineLarge.n(FontWeight.ExtraBold),
    headlineMedium = base.headlineMedium.n(FontWeight.ExtraBold),
    headlineSmall = base.headlineSmall.n(FontWeight.Bold),
    titleLarge = base.titleLarge.n(FontWeight.ExtraBold),
    titleMedium = base.titleMedium.n(FontWeight.Bold),
    titleSmall = base.titleSmall.n(FontWeight.Bold),
    bodyLarge = base.bodyLarge.n(FontWeight.Medium),
    bodyMedium = base.bodyMedium.n(FontWeight.Medium),
    bodySmall = base.bodySmall.n(FontWeight.Medium),
    labelLarge = base.labelLarge.n(FontWeight.Bold).copy(fontSize = 15.sp),
    labelMedium = base.labelMedium.n(FontWeight.Bold),
    labelSmall = base.labelSmall.n(FontWeight.Bold),
)

val DiaShapes = Shapes(
    extraSmall = RoundedCornerShape(16.dp),
    small = RoundedCornerShape(18.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(26.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

private val DiaLight = lightColorScheme(
    primary = Dia.maroon,
    onPrimary = Color.White,
    primaryContainer = Dia.pink,
    onPrimaryContainer = Color(0xFF3A0A1A),
    secondary = Color(0xFFE0457B),
    onSecondary = Color.White,
    secondaryContainer = Dia.blush,
    onSecondaryContainer = Color(0xFF5E0B22),
    tertiary = Color(0xFFD7385E),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFDADF),
    onTertiaryContainer = Color(0xFF4A0614),
    background = Color(0xFFFDE4EE),
    onBackground = Color(0xFF241417),
    surface = Color(0xFFFFF7FA),
    onSurface = Color(0xFF241417),
    surfaceVariant = Color(0xFFFBE3EB),
    onSurfaceVariant = Color(0xFF6E4A58),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFFFF7FA),
    surfaceContainer = Color(0xFFFFF0F5),
    surfaceContainerHigh = Color.White,
    surfaceContainerHighest = Color.White,
    outline = Color(0xFFEBA3BC),
    outlineVariant = Color(0xFFF6D3DF),
    error = Color(0xFFB3261E),
)

private val DiaDark = darkColorScheme(
    primary = Color(0xFFFF9DB8),
    onPrimary = Color(0xFF5E0B22),
    primaryContainer = Color(0xFF8C2A4A),
    onPrimaryContainer = Color(0xFFFFE3EA),
    secondary = Color(0xFFF6B3BC),
    onSecondary = Color(0xFF4B1520),
    secondaryContainer = Color(0xFF5C2A36),
    onSecondaryContainer = Color(0xFFFFE6EA),
    tertiary = Color(0xFFFF6F86),
    background = Color(0xFF1E1517),
    onBackground = Color(0xFFF7E4E2),
    surface = Color(0xFF1E1517),
    onSurface = Color(0xFFF7E4E2),
    surfaceVariant = Color(0xFF3E2C30),
    onSurfaceVariant = Color(0xFFE0C4C8),
    surfaceContainerHigh = Color(0xFF2B1F22),
    surfaceContainerHighest = Color(0xFF2B1F22),
    outline = Color(0xFFFF9DB8),
    outlineVariant = Color(0xFF4F3A3F),
)

@Composable
fun DiaTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        // Always the pink look; the wallpapers are made for it.
        colorScheme = DiaLight,
        typography = DiaType,
        shapes = DiaShapes,
        content = content,
    )
}
