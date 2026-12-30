package shop.diasplits.closet.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.GenericShape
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
import shop.diasplits.closet.R

/** The closet rail, in the rust of his eyebrows. */
val Rail = Color(0xFFC9702B)

@OptIn(ExperimentalTextApi::class)
private fun face(res: Int, w: Int) = Font(res, FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w)))
private val Display = FontFamily(face(R.font.bricolage, 600), face(R.font.bricolage, 700))
private val Body = FontFamily(face(R.font.figtree, 400), face(R.font.figtree, 500), face(R.font.figtree, 600), face(R.font.figtree, 700))

private val b = Typography()
private fun TextStyle.d(size: Int) = copy(fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = size.sp, lineHeight = (size * 1.15f).sp, letterSpacing = (-0.2).sp)
private fun TextStyle.t(w: FontWeight) = copy(fontFamily = Body, fontWeight = w)
private val Type = Typography(
    displaySmall = b.displaySmall.d(40), headlineMedium = b.headlineMedium.d(28), headlineSmall = b.headlineSmall.d(24), titleLarge = b.titleLarge.d(21),
    titleMedium = b.titleMedium.t(FontWeight.SemiBold), titleSmall = b.titleSmall.t(FontWeight.SemiBold),
    bodyLarge = b.bodyLarge.t(FontWeight.Normal), bodyMedium = b.bodyMedium.t(FontWeight.Normal), bodySmall = b.bodySmall.t(FontWeight.Medium).copy(fontSize = 13.sp),
    labelLarge = b.labelLarge.t(FontWeight.SemiBold).copy(fontSize = 15.sp), labelMedium = b.labelMedium.t(FontWeight.SemiBold), labelSmall = b.labelSmall.t(FontWeight.SemiBold),
)

// Pastel yellow and white, with a rottweiler's colours for the ink: near-black coat, rust markings, and his red heart.
private val Day = lightColorScheme(
    primary = Color(0xFF7E4215), onPrimary = Color.White, primaryContainer = Color(0xFFFFE485), onPrimaryContainer = Color(0xFF2B1B10),
    secondary = Color(0xFFB3263A), onSecondary = Color.White, secondaryContainer = Color(0xFFFFE07A), onSecondaryContainer = Color(0xFF2B1B10),
    tertiaryContainer = Color(0xFFFFDCD9), onTertiaryContainer = Color(0xFF5C101C),
    background = Color(0xFFFFF6CC), onBackground = Color(0xFF2B1B10), surface = Color(0xFFFFF6CC), onSurface = Color(0xFF2B1B10),
    surfaceVariant = Color(0xFFFBEDB4), onSurfaceVariant = Color(0xFF69543F), outline = Color(0xFF9C825F), outlineVariant = Color(0xFFE9D594),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFFFFDF4), surfaceContainer = Color(0xFFFFFBE8), surfaceContainerHigh = Color(0xFFFFFDF4), surfaceContainerHighest = Color.White,
    error = Color(0xFFA8261B),
)
private val Night = darkColorScheme(
    primary = Color(0xFFFFDF7A), onPrimary = Color(0xFF33210F), primaryContainer = Color(0xFF5C4212), onPrimaryContainer = Color(0xFFFFF0BF),
    secondary = Color(0xFFFFB0B4), onSecondary = Color(0xFF5C101C), secondaryContainer = Color(0xFF66491A), onSecondaryContainer = Color(0xFFFFF0BF),
    tertiaryContainer = Color(0xFF6B2430), onTertiaryContainer = Color(0xFFFFDCD9),
    background = Color(0xFF1C130C), onBackground = Color(0xFFF7ECD6), surface = Color(0xFF1C130C), onSurface = Color(0xFFF7ECD6),
    surfaceVariant = Color(0xFF42321F), onSurfaceVariant = Color(0xFFD3BFA0), outline = Color(0xFF9C8562), outlineVariant = Color(0xFF55422B),
    surfaceContainerLowest = Color(0xFF2B1F14), surfaceContainerLow = Color(0xFF2B1F14), surfaceContainer = Color(0xFF261B11), surfaceContainerHigh = Color(0xFF34271A), surfaceContainerHighest = Color(0xFF3B2D1E),
    error = Color(0xFFFFB4AB),
)

/** The outline of a garment bag: a narrow neck, sloping shoulders, straight sides. */
val BagShape = GenericShape { s, _ ->
    val neck = s.width * 0.09f; val slope = s.width * 0.17f; val r = s.width * 0.05f
    moveTo(s.width / 2 - neck, 0f); lineTo(s.width / 2 + neck, 0f)
    lineTo(s.width - r, slope - r * 0.35f); quadraticTo(s.width, slope, s.width, slope + r)
    lineTo(s.width, s.height - r); quadraticTo(s.width, s.height, s.width - r, s.height)
    lineTo(r, s.height); quadraticTo(0f, s.height, 0f, s.height - r)
    lineTo(0f, slope + r); quadraticTo(0f, slope, r, slope - r * 0.35f); close()
}

@Composable
fun ClosetTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = if (isSystemInDarkTheme()) Night else Day, typography = Type,
    shapes = Shapes(extraSmall = RoundedCornerShape(8.dp), small = RoundedCornerShape(10.dp), medium = RoundedCornerShape(12.dp), large = RoundedCornerShape(16.dp), extraLarge = RoundedCornerShape(22.dp)),
    content = content,
)
