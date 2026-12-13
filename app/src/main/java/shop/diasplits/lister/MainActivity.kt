package shop.diasplits.lister

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.webkit.CookieManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import shop.diasplits.lister.ui.EditScreen
import shop.diasplits.lister.ui.InventoryScreen
import shop.diasplits.lister.ui.SettingsScreen
import shop.diasplits.lister.ui.WebScreen

enum class WebMode { LOGIN, POST, VIEW }

sealed interface Screen {
    data object Inventory : Screen
    data object Settings : Screen
    data class Edit(val itemId: String?) : Screen
    data class Web(val mode: WebMode, val platform: Platform?, val url: String, val itemId: String? = null) : Screen
}

class MainActivity : ComponentActivity() {
    private val deepLink = mutableStateOf<Pair<String?, String?>?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handle(intent)
        setContent { DiaTheme { AppRoot(deepLink) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(i: Intent?) {
        val url = i?.getStringExtra("open_url")
        val item = i?.getStringExtra("item_id")
        if (url != null || item != null) deepLink.value = url to item
    }

    override fun onPause() {
        super.onPause()
        CookieManager.getInstance().flush()
    }
}

// DiaSplits colors: strawberry red, sakura pink and white.
private val DiaLight = lightColorScheme(
    primary = Color(0xFFD7385E),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFD9E0),
    onPrimaryContainer = Color(0xFF5E0B22),
    secondary = Color(0xFFEF8A95),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFFFE6EA),
    onSecondaryContainer = Color(0xFF6B1A2A),
    tertiary = Color(0xFFB8243F),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFDADF),
    onTertiaryContainer = Color(0xFF4A0614),
    background = Color(0xFFFFF7F8),
    onBackground = Color(0xFF2B1A1D),
    surface = Color(0xFFFFFBFB),
    onSurface = Color(0xFF2B1A1D),
    surfaceVariant = Color(0xFFFCE4E8),
    onSurfaceVariant = Color(0xFF6E4A51),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFFFF3F5),
    surfaceContainer = Color(0xFFFFEDF0),
    surfaceContainerHigh = Color(0xFFFFE6EA),
    surfaceContainerHighest = Color(0xFFFCDDE3),
    outline = Color(0xFFE59AA6),
    outlineVariant = Color(0xFFF6CDD4),
    error = Color(0xFFB3261E),
)

private val DiaDark = darkColorScheme(
    primary = Color(0xFFFF8FA6),
    onPrimary = Color(0xFF5E0B22),
    primaryContainer = Color(0xFF8C1D3A),
    onPrimaryContainer = Color(0xFFFFD9E0),
    secondary = Color(0xFFF6B3BC),
    onSecondary = Color(0xFF4B1520),
    secondaryContainer = Color(0xFF6B2A36),
    onSecondaryContainer = Color(0xFFFFE6EA),
    tertiary = Color(0xFFFF6F86),
    background = Color(0xFF1F1416),
    onBackground = Color(0xFFF7DDE1),
    surface = Color(0xFF1F1416),
    onSurface = Color(0xFFF7DDE1),
    surfaceVariant = Color(0xFF4A3237),
    onSurfaceVariant = Color(0xFFE3BFC5),
    outline = Color(0xFFA9818A),
)

@Composable
fun DiaTheme(content: @Composable () -> Unit) {
    val scheme = if (isSystemInDarkTheme()) DiaDark else DiaLight
    MaterialTheme(colorScheme = scheme, content = content)
}

fun platformForUrl(url: String): Platform? = when {
    url.contains("mercari.com") -> Platform.MERCARI
    url.contains("depop.com") -> Platform.DEPOP
    url.contains("vinted.") -> Platform.VINTED
    url.contains("diasplits.shop") -> Platform.WIX
    else -> null
}

@Composable
fun AppRoot(deepLink: MutableState<Pair<String?, String?>?>) {
    val ctx = LocalContext.current
    val store = remember { Store.get(ctx) }
    val stack = remember { mutableStateListOf<Screen>(Screen.Inventory) }
    val postQueue = remember { mutableStateListOf<Platform>() }
    val scope = rememberCoroutineScope()

    fun push(s: Screen) { stack.add(s) }
    fun pop() { if (stack.size > 1) stack.removeAt(stack.lastIndex) }

    LaunchedEffect(deepLink.value) {
        val link = deepLink.value ?: return@LaunchedEffect
        val (url, itemId) = link
        if (itemId != null && store.get(itemId) != null) push(Screen.Edit(itemId))
        if (!url.isNullOrBlank()) push(Screen.Web(WebMode.VIEW, platformForUrl(url), url, itemId))
        deepLink.value = null
    }

    BackHandler(enabled = stack.size > 1) { pop() }

    when (val s = stack.last()) {
        Screen.Inventory -> InventoryScreen(
            store = store,
            onNew = { push(Screen.Edit(null)) },
            onOpen = { push(Screen.Edit(it)) },
            onSettings = { push(Screen.Settings) },
        )
        Screen.Settings -> SettingsScreen(
            store = store,
            onBack = { pop() },
            onLogin = { p -> push(Screen.Web(WebMode.LOGIN, p, p.loginUrl)) },
        )
        is Screen.Edit -> EditScreen(
            store = store,
            itemIdArg = s.itemId,
            onBack = { pop() },
            onOpenWeb = { p, url, itemId -> push(Screen.Web(WebMode.VIEW, p, url, itemId)) },
            onPost = { itemId, platforms ->
                if (Platform.WIX in platforms) {
                    scope.launch {
                        store.update(itemId) { it.withListing(Platform.WIX, PlatformListing(ListingState.POSTING)) }
                        val item = store.get(itemId) ?: return@launch
                        val res = withContext(Dispatchers.IO) {
                            try { Wix.post(store, item) } catch (e: Exception) {
                                PlatformListing(ListingState.ERROR, message = e.message ?: "Failed")
                            }
                        }
                        store.update(itemId) { it.withListing(Platform.WIX, res) }
                    }
                }
                val markets = platforms.filter { it.isMarketplace }
                postQueue.clear()
                if (markets.isNotEmpty()) {
                    postQueue.addAll(markets.drop(1))
                    push(Screen.Web(WebMode.POST, markets[0], markets[0].sellUrl, itemId))
                }
            },
        )
        is Screen.Web -> WebScreen(
            store = store,
            screen = s,
            onClose = {
                pop()
                if (s.mode == WebMode.POST && postQueue.isNotEmpty()) {
                    val next = postQueue.removeAt(0)
                    push(Screen.Web(WebMode.POST, next, next.sellUrl, s.itemId))
                }
            },
        )
    }
}
