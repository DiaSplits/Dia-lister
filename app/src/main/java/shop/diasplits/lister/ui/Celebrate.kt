package shop.diasplits.lister.ui

import android.content.Context
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import shop.diasplits.lister.K
import shop.diasplits.lister.Store
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** Hearts and sparkles when something sells. */
object Celebrate {
    val events = MutableSharedFlow<String>(extraBufferCapacity = 4)
    fun fire(ctx: Context, message: String) {
        if (Store.get(ctx).bool(K.CELEBRATE, true)) events.tryEmit(message)
    }
}

private class Bit(val angle: Float, val speed: Float, val spin: Float, val size: Float, val kind: Int, val color: Color, val delay: Float)

@Composable
fun CelebrationOverlay() {
    var message by remember { mutableStateOf<String?>(null) }
    var burst by remember { mutableStateOf(0) }
    val t = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        Celebrate.events.collect { m ->
            message = m; burst++
            launch {
                t.snapTo(0f)
                t.animateTo(1f, tween(2600, easing = LinearEasing))
                message = null
            }
        }
    }
    val bits = remember(burst) {
        val r = Random(burst * 31 + 7)
        val colors = listOf(Color(0xFFF7A8C0), Color(0xFFF48FB1), Color(0xFFFFE38A), Color.White, Color(0xFFEE7FA5))
        List(34) {
            Bit(
                angle = (-90f + r.nextFloat() * 120f - 60f) * (Math.PI / 180).toFloat(),
                speed = 0.55f + r.nextFloat() * 0.6f,
                spin = r.nextFloat() * 60f - 30f,
                size = 14f + r.nextFloat() * 18f,
                kind = r.nextInt(3),
                color = colors[r.nextInt(colors.size)],
                delay = r.nextFloat() * 0.18f,
            )
        }
    }
    if (message == null) return
    val p = t.value
    Box(Modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize()) {
            val origin = Offset(size.width / 2f, size.height * 0.62f)
            val reach = size.height * 0.75f
            for (b in bits) {
                val q = ((p - b.delay) / (1f - b.delay)).coerceIn(0f, 1f)
                if (q <= 0f) continue
                val d = reach * b.speed * q
                val x = origin.x + cos(b.angle) * d
                val y = origin.y + sin(b.angle) * d + reach * 0.9f * q * q // gravity
                val fade = if (q > 0.7f) (1f - q) / 0.3f else 1f
                val s = b.size.dp.toPx() * (0.6f + 0.4f * fade)
                val c = Offset(x, y)
                when (b.kind) {
                    0 -> doodleHeart(c, s, fill = b.color.copy(alpha = fade), line = DoodleInk.line.copy(alpha = fade), tilt = b.spin * q * 4)
                    1 -> doodleSparkle(c, s, fill = b.color.copy(alpha = fade), line = DoodleInk.line.copy(alpha = fade))
                    else -> drawCircle(b.color.copy(alpha = fade), radius = s * 0.22f, center = c)
                }
            }
        }
        // Sticker message
        val pop = when { p < 0.12f -> p / 0.12f * 1.1f; p < 0.2f -> 1.1f - (p - 0.12f) / 0.08f * 0.1f; else -> 1f }
        val fade = if (p > 0.82f) (1f - p) / 0.18f else 1f
        Surface(
            shape = androidx.compose.foundation.shape.RoundedCornerShape(26.dp),
            color = Color.White,
            modifier = Modifier.align(Alignment.Center).scale(pop).alpha(fade).doodleCard(variant = 0, corner = 26.dp, seed = 51),
        ) {
            Text(
                message ?: "", fontSize = 22.sp, fontWeight = FontWeight.ExtraBold, color = Color(0xFFA8235A),
                textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 26.dp, vertical = 16.dp),
            )
        }
    }
}
