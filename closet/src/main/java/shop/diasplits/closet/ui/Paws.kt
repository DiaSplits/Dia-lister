package shop.diasplits.closet.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import shop.diasplits.closet.R
import shop.diasplits.closet.Store
import shop.diasplits.closet.pawPath

private val PAW = pawPath().asComposePath()

/** One paw print, [size] pixels across, with its corner at ([x], [y]). */
fun DrawScope.paw(x: Float, y: Float, size: Float, turn: Float, color: Color) = withTransform({
    translate(x, y); rotate(turn, androidx.compose.ui.geometry.Offset(size / 2, size / 2)); scale(size, size, androidx.compose.ui.geometry.Offset.Zero)
}) { drawPath(PAW, color) }

/** Puppy tracks wandering up the page behind everything. */
fun Modifier.pawTracks(color: Color) = drawBehind {
    val step = 76.dp.toPx(); val s = 30.dp.toPx(); val gap = 230.dp.toPx()
    var lane = -size.height * 0.45f
    while (lane < size.width + gap) {
        var i = 0; var y = size.height
        while (y > -s) {
            val side = if (i % 2 == 0) -1 else 1
            paw(lane + (size.height - y) * 0.45f + side * 15.dp.toPx(), y, s, 24f + side * 6f, color)
            y -= step * 0.72f; i++
        }
        lane += gap
    }
}

/** The mascot on a sunny circle: the person's own pictures (the first one big, the last one small), or the puppy that comes with the app. */
@Composable
fun Puppy(size: Dp, modifier: Modifier = Modifier) = Box(modifier.size(size).clip(CircleShape).background(Color(0xFFFFE99A)), contentAlignment = Alignment.Center) {
    val own by Store.get(LocalContext.current).mascots.collectAsState()
    if (own.isEmpty()) Image(painterResource(R.drawable.puppy), null, Modifier.fillMaxSize(0.84f).align(Alignment.BottomCenter))
    else AsyncImage(if (size >= 100.dp) own.first() else own.last(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
}

/** For lists with nothing in them. */
@Composable
fun PuppySays(title: String, text: String, modifier: Modifier = Modifier) = Column(modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    Puppy(168.dp); Spacer(Modifier.height(18.dp))
    Text(title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
    Text(text, Modifier.padding(top = 8.dp).widthIn(max = 320.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
}

/** Two big prints in the top right corner of a card, clear of the text on the left. */
fun Modifier.pawCorner(color: Color) = drawBehind {
    val s = 58.dp.toPx()
    paw(size.width - s * 1.15f, s * 0.1f, s, 20f, color); paw(size.width - s * 2.05f, s * 0.42f, s * 0.8f, 8f, color)
}
