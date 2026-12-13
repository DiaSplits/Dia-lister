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
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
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

@Composable
fun DiaTheme(content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val dark = isSystemInDarkTheme()
    val scheme = if (Build.VERSION.SDK_INT >= 31) {
        if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
    } else {
        if (dark) darkColorScheme() else lightColorScheme(primary = Color(0xFFB0306A))
    }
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
