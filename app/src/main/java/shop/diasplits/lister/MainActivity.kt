package shop.diasplits.lister

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.webkit.CookieManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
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
    data object Checkout : Screen
    data object Events : Screen
    data object Incoming : Screen
    data object Log : Screen
    data object Revenue : Screen
    data object Insights : Screen
    data class EventDetail(val id: String) : Screen
    data class Edit(val itemId: String?) : Screen
    data class Web(val mode: WebMode, val platform: Platform?, val url: String, val itemId: String? = null) : Screen
}

class MainActivity : ComponentActivity() {
    private val deepLink = mutableStateOf<Pair<String?, String?>?>(null)
    private val openIncoming = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Updater.cleanup(this) // delete the downloaded update file once it's installed
        runCatching { Labels.cleanup(this) }
        Offline.watch(this)
        DiaLook.night = Store.get(this).bool(K.NIGHT_MODE, false)
        // Once per new version, off the main thread: forget AI "used up" marks and fill in hand-worked costs.
        runCatching {
            val st = Store.get(this)
            @Suppress("DEPRECATION") val v = packageManager.getPackageInfo(packageName, 0).versionCode.toLong()
            val newVersion = st.long("last_version", 0) != v
            if (newVersion) st.setLong("last_version", v)
            val app = applicationContext
            Thread {
                runCatching { KnownCosts.apply(app) } // costs for listings that don't have one yet
                if (newVersion) {
                    runCatching { Gemini.clearUsedUp(st) }
                    runCatching { Suppliers.applyKnown(app) }
                }
            }.start()
        }
        // Coming back to an old closet hand-off (rotation, recent apps) must not add it again.
        if (intent?.action != ClosetImport.ACTION ||
            (savedInstanceState == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0)) handle(intent)
        setContent {
            DiaTheme {
                androidx.compose.foundation.layout.Box {
                    AppRoot(deepLink, openIncoming)
                    shop.diasplits.lister.ui.CelebrationOverlay()
                    shop.diasplits.lister.ui.DeliveredPopup()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(i: Intent?) {
        if (i?.action == Intent.ACTION_SEND && i.type == "application/pdf") {
            @Suppress("DEPRECATION")
            val u = i.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM)
            if (u != null) { shop.diasplits.lister.ui.IncomingShare.pendingInvoice = u; openIncoming.value = true }
            return
        }
        if (i?.action == ClosetImport.ACTION) {
            ClosetImport.receive(this, i) { id -> deepLink.value = null to id }
            return
        }
        val url = i?.getStringExtra("open_url")
        val item = i?.getStringExtra("item_id")
        if (url != null || item != null) deepLink.value = url to item
    }

    override fun onPause() {
        super.onPause()
        CookieManager.getInstance().flush()
    }
}



fun platformForUrl(url: String): Platform? = when {
    url.contains("mercari.com") -> Platform.MERCARI
    url.contains("depop.com") -> Platform.DEPOP
    url.contains("vinted.") -> Platform.VINTED
    url.contains("diasplits.shop") -> Platform.WIX
    else -> null
}

@Composable
fun AppRoot(deepLink: MutableState<Pair<String?, String?>?>, openIncoming: MutableState<Boolean> = mutableStateOf(false)) {
    val ctx = LocalContext.current
    val store = remember { Store.get(ctx) }
    val stack = remember { mutableStateListOf<Screen>(Screen.Inventory) }
    val postQueue = remember { mutableStateListOf<Platform>() }
    val scope = rememberCoroutineScope()

    fun push(s: Screen) { stack.add(s) }
    fun pop() { if (stack.size > 1) stack.removeAt(stack.lastIndex) }

    LaunchedEffect(openIncoming.value) {
        if (openIncoming.value) { openIncoming.value = false; if (stack.last() != Screen.Incoming) stack.add(Screen.Incoming) }
    }

    LaunchedEffect(deepLink.value) {
        val link = deepLink.value ?: return@LaunchedEffect
        val (url, itemId) = link
        if (itemId != null && store.get(itemId) != null) push(Screen.Edit(itemId))
        if (!url.isNullOrBlank()) push(Screen.Web(WebMode.VIEW, platformForUrl(url), url, itemId))
        deepLink.value = null
    }

    BackHandler(enabled = stack.size > 1) { pop() }

    val top = stack.last()
    // A fresh screen for every step (so Depop opens in a new browser after Mercari).
    // Edit screens keep their state when a new item gets its ID.
    val backdrop = when (top) {
        Screen.Inventory -> shop.diasplits.lister.ui.Backdrop.HEARTS
        Screen.Checkout -> shop.diasplits.lister.ui.Backdrop.DOTS
        is Screen.Web -> shop.diasplits.lister.ui.Backdrop.PLAIN
        else -> shop.diasplits.lister.ui.Backdrop.SOFT
    }
    shop.diasplits.lister.ui.DiaBackdrop(backdrop) {
    key(stack.size, if (top is Screen.Edit) Screen.Edit::class else top) {
    when (val s = top) {
        Screen.Inventory -> InventoryScreen(
            store = store,
            onNew = { push(Screen.Edit(null)) },
            onOpen = { push(Screen.Edit(it)) },
            onSettings = { push(Screen.Settings) },
            onCheckout = { push(Screen.Checkout) },
            onEvents = { push(Screen.Events) },
            onIncoming = { push(Screen.Incoming) },
            onRevenue = { push(Screen.Revenue) },
            onInsights = { push(Screen.Insights) },
        )
        Screen.Log -> shop.diasplits.lister.ui.LogScreen(onBack = { pop() })
        Screen.Revenue -> shop.diasplits.lister.ui.RevenueScreen(onBack = { pop() })
        Screen.Insights -> shop.diasplits.lister.ui.InsightsScreen(store = store, onBack = { pop() })
        Screen.Incoming -> shop.diasplits.lister.ui.IncomingScreen(
            store = store,
            onBack = { pop() },
            onLogin = { push(Screen.Web(WebMode.LOGIN, null, Unity.LOGIN_URL)) },
            onOpenItem = { push(Screen.Edit(it)) },
            onBuyeeLogin = { push(Screen.Web(WebMode.LOGIN, null, Suppliers.BUYEE_LOGIN)) },
        )
        Screen.Checkout -> shop.diasplits.lister.ui.CheckoutScreen(store = store, onBack = { pop() })
        Screen.Events -> shop.diasplits.lister.ui.EventsScreen(onBack = { pop() }, onOpen = { push(Screen.EventDetail(it)) })
        is Screen.EventDetail -> shop.diasplits.lister.ui.EventDetailScreen(store = store, eventId = s.id, onBack = { pop() })
        Screen.Settings -> SettingsScreen(
            store = store,
            onBack = { pop() },
            onLogin = { p -> push(Screen.Web(WebMode.LOGIN, p, p.loginUrl)) },
            onUnityLogin = { push(Screen.Web(WebMode.LOGIN, null, Unity.LOGIN_URL)) },
            onLog = { push(Screen.Log) },
        )
        is Screen.Edit -> EditScreen(
            store = store,
            itemIdArg = s.itemId,
            onBack = { pop() },
            onSaved = { id ->
                // A new listing was saved: remember its ID so coming back reopens it instead of a blank one.
                val i = stack.lastIndex
                if ((stack[i] as? Screen.Edit)?.itemId == null) stack[i] = Screen.Edit(id)
            },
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
                        // Also put it in the Stripe catalog for the in-person POS.
                        store.get(itemId)?.let { posted ->
                            if (StripeSync.configured(store)) withContext(Dispatchers.IO) { runCatching { StripeSync.syncItem(store, posted) } }
                        }
                    }
                } else if (StripeSync.configured(store)) {
                    scope.launch(Dispatchers.IO) { store.get(itemId)?.let { runCatching { StripeSync.syncItem(store, it) } } }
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
    }
}
