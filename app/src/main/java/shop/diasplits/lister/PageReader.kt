package shop.diasplits.lister

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONTokener
import kotlin.coroutines.resume

/**
 * Opens a page in an invisible browser (with your marketplace logins) and returns the finished page.
 * Used when a site blocks plain web requests, which Mercari and Depop do.
 */
object PageReader {
    suspend fun html(ctx: Context, url: String, settleMs: Long = 3500, timeoutMs: Long = 25_000): String? =
        eval(ctx, url, "document.documentElement.outerHTML", settleMs, timeoutMs)

    /**
     * Loads [url], then runs [asyncFn] (a JS async function, as text) inside the page and waits for the string it returns.
     * Lets the app use a site's own data with your login, like the site itself does.
     */
    suspend fun evalAsync(ctx: Context, url: String, asyncFn: String, timeoutMs: Long = 45_000): String? {
        val start = "window.__dlr = null; ($asyncFn)().then(function(v){ window.__dlr = String(v); }, function(e){ window.__dlr = JSON.stringify({err: String(e)}); }); 'ok'"
        return withTimeoutOrNull(timeoutMs) {
            withContext(Dispatchers.Main) {
                suspendCancellableCoroutine { cont ->
                    val wv = WebView(ctx.applicationContext)
                    var done = false
                    val main = Handler(Looper.getMainLooper())
                    fun finish(v: String?) {
                        if (done) return
                        done = true
                        runCatching { wv.stopLoading(); wv.destroy() }
                        if (cont.isActive) cont.resume(v)
                    }
                    fun poll() {
                        if (done) return
                        wv.evaluateJavascript("window.__dlr") { raw ->
                            val v = runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull()
                            if (v != null) finish(v) else main.postDelayed({ poll() }, 700)
                        }
                    }
                    var started = false
                    wv.settings.javaScriptEnabled = true
                    wv.settings.domStorageEnabled = true
                    wv.settings.blockNetworkImage = true
                    wv.webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView, u: String) {
                            if (started) return
                            started = true
                            main.postDelayed({ if (!done) view.evaluateJavascript(start) { main.postDelayed({ poll() }, 700) } }, 1500)
                        }
                    }
                    cont.invokeOnCancellation { main.post { finish(null) } }
                    wv.loadUrl(url)
                }
            }
        }
    }

    /** Loads [url], waits for it to settle, runs [js] and returns its string result (null on failure/timeout). */
    @SuppressLint("SetJavaScriptEnabled")
    suspend fun eval(ctx: Context, url: String, js: String, settleMs: Long = 2500, timeoutMs: Long = 30_000): String? =
        withTimeoutOrNull(timeoutMs) {
            withContext(Dispatchers.Main) {
                suspendCancellableCoroutine { cont ->
                    val wv = WebView(ctx.applicationContext)
                    var done = false
                    val main = Handler(Looper.getMainLooper())
                    fun finish(v: String?) {
                        if (done) return
                        done = true
                        runCatching { wv.stopLoading(); wv.destroy() }
                        if (cont.isActive) cont.resume(v)
                    }
                    wv.settings.javaScriptEnabled = true
                    wv.settings.domStorageEnabled = true
                    wv.settings.blockNetworkImage = true // faster; we only need the text
                    wv.webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView, u: String) {
                            // Let the page's own scripts fill in the listing first.
                            main.postDelayed({
                                if (done) return@postDelayed
                                view.evaluateJavascript(js) { raw ->
                                    finish(runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull())
                                }
                            }, settleMs)
                        }
                    }
                    cont.invokeOnCancellation { main.post { finish(null) } }
                    wv.loadUrl(url)
                }
            }
        }
}
