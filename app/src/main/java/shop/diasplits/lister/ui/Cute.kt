package shop.diasplits.lister.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import shop.diasplits.lister.R

/** Little pink flower from the DiaSplits logo. */
@Composable
fun FlowerMark(size: Int = 18, modifier: Modifier = Modifier) {
    Image(
        painter = painterResource(R.drawable.flower_mark), contentDescription = null,
        colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.secondary),
        modifier = modifier.size(size.dp),
    )
}

/** Section title with the flower. */
@Composable
fun CuteTitle(text: String, modifier: Modifier = Modifier, small: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier.padding(top = if (small) 4.dp else 10.dp)) {
        FlowerMark(if (small) 14 else 18)
        Text(
            text,
            style = if (small) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 6.dp),
        )
    }
}

/** Friendly empty state. */
@Composable
fun CuteEmpty(title: String, body: String) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FlowerMark(56)
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}
