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
