package shop.diasplits.lister.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.TopAppBarColors
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.res.painterResource
import shop.diasplits.lister.R

/** Which wallpaper sits behind a screen. */
enum class Backdrop { HEARTS, SOFT, DOTS, PLAIN }

@Composable
fun DiaBackdrop(kind: Backdrop, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().background(Color(0xFFFDE4EE))) {
        when (kind) {
            Backdrop.HEARTS -> {
                Image(painterResource(R.drawable.bg_hearts_aura), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                Box(Modifier.fillMaxSize().background(Color.White.copy(alpha = 0.18f)))
            }
            Backdrop.SOFT -> Image(painterResource(R.drawable.bg_soft_hearts), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            Backdrop.DOTS -> {
                val tile = ImageBitmap.imageResource(R.drawable.bg_dots_tile)
                val brush = remember(tile) { ShaderBrush(ImageShader(tile, TileMode.Repeated, TileMode.Repeated)) }
                Box(Modifier.fillMaxSize().background(brush))
                Box(Modifier.fillMaxSize().background(Color.White.copy(alpha = 0.2f)))
            }
            Backdrop.PLAIN -> {}
        }
        if (shop.diasplits.lister.DiaLook.night) Box(Modifier.fillMaxSize().background(Color(0xFF1E0B15).copy(alpha = if (kind == Backdrop.PLAIN) 1f else 0.74f)))
        content()
    }
}

/** See-through top bars so the wallpaper shows; frosted white once you scroll. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun diaBarColors(): TopAppBarColors = TopAppBarDefaults.topAppBarColors(
    containerColor = Color.Transparent,
    scrolledContainerColor = if (shop.diasplits.lister.DiaLook.night) Color(0xF0241019) else Color.White.copy(alpha = 0.92f),
)
