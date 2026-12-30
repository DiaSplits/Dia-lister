package shop.diasplits.closet

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.webkit.CookieManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import shop.diasplits.closet.ui.*

sealed interface Screen {
    data object Home : Screen
    data object Settings : Screen
    data object Ask : Screen
    data object Log : Screen
    data class CostumeView(val id: String) : Screen
    data class CostumeEdit(val id: String) : Screen
    data class PurchaseEdit(val id: String, val draft: Purchase? = null) : Screen
    data class Sell(val id: String) : Screen
    data class Label(val id: String) : Screen
    data class Shop(val name: String, val url: String) : Screen
    data class Shared(val files: List<Uri>) : Screen
}

class MainActivity : ComponentActivity() {
    private val incoming = mutableStateOf<Screen?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) handle(intent)
        val store = Store.get(this)
        val fresh = savedInstanceState == null
        Thread { if (fresh) runCatching { Updater.cleanup(this) }; runCatching { store.sweep() } }.start()
        setContent {
            // The app stays open when the phone goes dark or light, so the status bar icons have to follow.
            val dark = androidx.compose.foundation.isSystemInDarkTheme()
            LaunchedEffect(dark) { enableEdgeToEdge() }
            ClosetTheme {
                val paws = if (dark) androidx.compose.ui.graphics.Color(0xFF2A1E13) else androidx.compose.ui.graphics.Color.White
                Surface { androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.pawTracks(paws)) { Root(store, incoming) } }
            }
        }
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); handle(intent) }

    private fun handle(i: Intent?) {
        if (i == null || i.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        @Suppress("DEPRECATION")
        val files: List<Uri> = when (i.action) {
            Intent.ACTION_SEND -> listOfNotNull(i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
            Intent.ACTION_SEND_MULTIPLE -> i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
            else -> return
        }.filter { it.scheme == "content" && it.authority != "$packageName.files" }
        if (files.isNotEmpty()) { incoming.value = Screen.Shared(files); return }
        val text = i.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        val url = Regex("https?://\\S+").find(text)?.value ?: return
        val name = text.replace(url, " ").replace(Regex("\\s+"), " ").trim().ifBlank { i.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty() }.take(160)
        val p = Purchase(name = name, url = url, store = shopFor(url), date = System.currentTimeMillis(), stage = Stage.TO_BUY)
        incoming.value = Screen.PurchaseEdit(p.id, p)
    }

    override fun onPause() { super.onPause(); CookieManager.getInstance().flush() }
}

data class ShopSite(val name: String, val url: String, val host: Regex)

/** Shops with a shortcut. Any other site can be opened by typing its address. */
val SHOPS = listOf(
    ShopSite("AliExpress", "https://www.aliexpress.com/p/order/index.html", Regex("aliexpress\\.|s\\.click\\.ali")),
    ShopSite("Superbuy", "https://www.superbuy.com/en/", Regex("superbuy\\.")),
    ShopSite("Buyee", "https://buyee.jp/mypage", Regex("buyee\\.")),
    ShopSite("Taobao", "https://buyertrade.taobao.com/trade/itemlist/list_bought_items.htm", Regex("taobao\\.|tmall\\.|tb\\.cn")),
    ShopSite("Etsy", "https://www.etsy.com/your/purchases", Regex("etsy\\.")),
    ShopSite("eBay", "https://www.ebay.com/mye/myebay/purchase", Regex("ebay\\.")),
    ShopSite("Amazon", "https://www.amazon.com/gp/css/order-history", Regex("amazon\\.|amzn\\.|a\\.co/")),
    ShopSite("SHEIN", "https://us.shein.com/user/orders/list", Regex("shein\\.")),
)
fun shopFor(url: String): String = SHOPS.firstOrNull { it.host.containsMatchIn(url) }?.name
    ?: runCatching { Uri.parse(url).host.orEmpty().removePrefix("www.").removePrefix("m.") }.getOrDefault("")

@Composable
fun Root(store: Store, incoming: MutableState<Screen?>) {
    val closet by store.closet.collectAsState()
    val stack = remember { mutableStateListOf<Screen>(Screen.Home) }
    var tab by remember { mutableStateOf(0) }
    val keep = rememberSaveableStateHolder()
    fun push(s: Screen) { stack.add(s) }
    fun keyOf(depth: Int, s: Screen) = "$depth-${s::class.simpleName}"
    // A closed screen forgets what was typed in it, so the next one of its kind starts clean.
    fun pop() { if (stack.size > 1) { val k = keyOf(stack.size, stack.last()); stack.removeAt(stack.lastIndex); keep.removeState(k) } }
    LaunchedEffect(incoming.value) { incoming.value?.let { push(it); incoming.value = null } }
    // Looks for a new version each time the app is opened. No connection, no problem: it tries again next time.
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var update by remember { mutableStateOf<Updater.Update?>(null) }
    LaunchedEffect(Unit) { update = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { Updater.check(ctx) }.getOrNull() } }
    BackHandler(stack.size > 1) { pop() }

    val top = stack.last()
    keep.SaveableStateProvider(keyOf(stack.size, top)) {
        when (top) {
            Screen.Home -> Home(store, closet, update, tab, { tab = it }, ::push)
            Screen.Ask -> AskScreen(store, closet, ::pop)
            Screen.Settings -> SettingsScreen(store, closet, { push(Screen.Log) }, ::pop)
            Screen.Log -> LogScreen(::pop)
            is Screen.CostumeView -> closet.costume(top.id)?.let { CostumeScreen(store, closet, it, ::pop, ::push) } ?: LaunchedEffect(top) { pop() }
            is Screen.CostumeEdit -> CostumeEditScreen(store, closet, top.id, onBack = ::pop, onSaved = { new ->
                pop(); if (new) push(Screen.CostumeView(top.id))
            }, onDeleted = { stack.clear(); stack.add(Screen.Home) })
            is Screen.PurchaseEdit -> PurchaseScreen(store, closet, top.id, top.draft, ::pop)
            is Screen.Sell -> closet.costume(top.id)?.let { SellScreen(store, closet, it, ::pop) } ?: LaunchedEffect(top) { pop() }
            is Screen.Label -> closet.costume(top.id)?.let { LabelScreen(store, closet, it, ::pop) } ?: LaunchedEffect(top) { pop() }
            is Screen.Shop -> ShopScreen(store, top.name, top.url, onClose = ::pop, onDone = { pop(); tab = 1 })
            is Screen.Shared -> SharedScreen(store, closet, top.files, ::pop, onRead = { pop(); tab = 1 })
        }
    }
}
