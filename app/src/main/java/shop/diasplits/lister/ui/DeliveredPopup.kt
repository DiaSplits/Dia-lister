package shop.diasplits.lister.ui

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import shop.diasplits.lister.Delivery
import shop.diasplits.lister.Store
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/** "Mercari order delivered! You made $31.50" — with a cha-ching. Shows one delivered order at a time. */
@Composable
fun DeliveredPopup() {
    val ctx = LocalContext.current
    val store = remember { Store.get(ctx) }
    var current by remember { mutableStateOf(Delivery.queue(store).firstOrNull()) }
    LaunchedEffect(Unit) { Delivery.events.collect { if (current == null) current = Delivery.queue(store).firstOrNull() } }
    val a = current ?: return
    LaunchedEffect(a) {
        withContext(Dispatchers.Default) { runCatching { ChaChing.play() } }
        Celebrate.fire(ctx, "Delivered! ✿")
    }
    fun money(c: Long) = "$" + String.format(java.util.Locale.US, "%,.2f", c / 100.0)
    AlertDialog(
        onDismissRequest = {},
        confirmButton = {
            TextButton(onClick = {
                Delivery.dismissFirst(store)
                current = Delivery.queue(store).firstOrNull()
            }) { Text("Yay!") }
        },
        title = { Text("📦 ${a.platform} order delivered!", fontWeight = FontWeight.Bold) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(top = 4.dp)) {
                Text(a.title, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center, maxLines = 3)
                Spacer(Modifier.height(14.dp))
                if (a.netCents > 0) {
                    Text("You made", style = MaterialTheme.typography.labelLarge)
                    Text((if (a.estimate) "about " else "") + money(a.netCents), fontSize = 34.sp, fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary)
                    a.profitCents?.let {
                        Text("Profit after cost: ${money(it)}", style = MaterialTheme.typography.bodyMedium)
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        when (a.platform) {
                            "Mercari" -> "After Mercari's 10% fee. It's added to your balance once the buyer rates (or after 3 days)."
                            "Depop" -> "After Depop's fee. It reaches your Depop balance about 2 days after delivery."
                            else -> "Vinted releases it to your balance once the buyer confirms (or after 2 days)."
                        },
                        style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center,
                    )
                } else Text("Your payout is on its way.", style = MaterialTheme.typography.bodyMedium)
            }
        },
    )
}

/** A short cash-register "cha-ching", made in code (no sound file needed). */
object ChaChing {
    fun play() {
        val rate = 44100
        val n = (rate * 1.25).toInt()
        val buf = ShortArray(n)
        val rnd = java.util.Random(7)
        for (i in 0 until n) {
            val t = i.toDouble() / rate
            var v = 0.0
            // "cha": a quick metallic rattle
            if (t < 0.09) v += (rnd.nextDouble() * 2 - 1) * 0.35 * exp(-t * 40) + 0.25 * sin(2 * PI * 1800 * t) * exp(-t * 30)
            // "ching": a bright bell that rings out
            val c = t - 0.13
            if (c >= 0) {
                val env = exp(-c * 3.2) * minOf(1.0, c * 400)
                v += env * (0.30 * sin(2 * PI * 2093 * c) + 0.22 * sin(2 * PI * 3136 * c) + 0.16 * sin(2 * PI * 4186 * c) + 0.08 * sin(2 * PI * 5274 * c))
            }
            // a second, softer coin ding
            val d = t - 0.30
            if (d >= 0) v += exp(-d * 5) * minOf(1.0, d * 400) * 0.18 * sin(2 * PI * 2637 * d)
            buf[i] = (v.coerceIn(-1.0, 1.0) * 30000).toInt().toShort()
        }
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(n * 2).setTransferMode(AudioTrack.MODE_STATIC).build()
        track.write(buf, 0, n)
        track.play()
        Thread.sleep(1400)
        track.release()
    }
}
