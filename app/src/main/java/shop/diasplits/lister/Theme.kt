package shop.diasplits.lister

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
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

/** Night mode: plum and rose instead of blush. */
private val DiaNight = darkColorScheme(
    primary = Color(0xFFF48FB1),
    onPrimary = Color(0xFF3A0A1F),
    primaryContainer = Color(0xFF6B2A4A),
    onPrimaryContainer = Color(0xFFFFD9E6),
    secondary = Color(0xFFF7A8C0),
    onSecondary = Color(0xFF3A0A1F),
    secondaryContainer = Color(0xFF5A2540),
    onSecondaryContainer = Color(0xFFFFE3EC),
    tertiary = Color(0xFFFFE38A),
    tertiaryContainer = Color(0xFF5A2540),
    onTertiaryContainer = Color(0xFFFFE3EC),
    background = Color(0xFF241019),
    onBackground = Color(0xFFFBE3EB),
    surface = Color(0xFF2E1622),
    onSurface = Color(0xFFFBE3EB),
    surfaceVariant = Color(0xFF4A2638),
    onSurfaceVariant = Color(0xFFE5C1CF),
    surfaceContainerLowest = Color(0xFF241019),
    surfaceContainerLow = Color(0xFF2E1622),
    surfaceContainer = Color(0xFF381B2B),
    surfaceContainerHigh = Color(0xFF3F2031),
    surfaceContainerHighest = Color(0xFF452338),
    outline = Color(0xFFC77A99),
    outlineVariant = Color(0xFF5E3449),
    error = Color(0xFFFFB4AB),
)

/** Look settings the whole app reacts to. */
object DiaLook {
    var night by androidx.compose.runtime.mutableStateOf(false)
}

@Composable
fun DiaTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (DiaLook.night) DiaNight else DiaLight,
        typography = DiaType,
        shapes = DiaShapes,
        content = content,
    )
}
