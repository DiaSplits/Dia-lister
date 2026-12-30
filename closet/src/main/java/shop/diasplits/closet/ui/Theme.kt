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

val Brass = Color(0xFFC79A3B)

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

private val Day = lightColorScheme(
    primary = Color(0xFF0E6B5C), onPrimary = Color.White, primaryContainer = Color(0xFFCDE8DF), onPrimaryContainer = Color(0xFF07382F),
    secondary = Color(0xFFB5452C), onSecondary = Color.White, secondaryContainer = Color(0xFFD9EBE4), onSecondaryContainer = Color(0xFF14302B),
    tertiaryContainer = Color(0xFFFBE7C2), onTertiaryContainer = Color(0xFF553C06),
    background = Color(0xFFE6EFEB), onBackground = Color(0xFF14302B), surface = Color(0xFFE6EFEB), onSurface = Color(0xFF14302B),
    surfaceVariant = Color(0xFFD5E3DD), onSurfaceVariant = Color(0xFF45605A), outline = Color(0xFF7C958E), outlineVariant = Color(0xFFBCCFC8),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF7FAF9), surfaceContainer = Color(0xFFF1F6F4), surfaceContainerHigh = Color(0xFFF7FAF9), surfaceContainerHighest = Color.White,
    error = Color(0xFFA8261B),
)
private val Night = darkColorScheme(
    primary = Color(0xFF7FD3BF), onPrimary = Color(0xFF00382E), primaryContainer = Color(0xFF14574B), onPrimaryContainer = Color(0xFFCDE8DF),
    secondary = Color(0xFFFFB4A0), onSecondary = Color(0xFF5A1908), secondaryContainer = Color(0xFF264A42), onSecondaryContainer = Color(0xFFD9EBE4),
    tertiaryContainer = Color(0xFF5B430E), onTertiaryContainer = Color(0xFFFBE7C2),
    background = Color(0xFF0C1F1B), onBackground = Color(0xFFE0EDE8), surface = Color(0xFF0C1F1B), onSurface = Color(0xFFE0EDE8),
    surfaceVariant = Color(0xFF26403A), onSurfaceVariant = Color(0xFFABC4BC), outline = Color(0xFF76918A), outlineVariant = Color(0xFF34504A),
    surfaceContainerLowest = Color(0xFF14302B), surfaceContainerLow = Color(0xFF14302B), surfaceContainer = Color(0xFF112925), surfaceContainerHigh = Color(0xFF1A3934), surfaceContainerHighest = Color(0xFF1E403A),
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
