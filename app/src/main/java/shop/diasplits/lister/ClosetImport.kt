package shop.diasplits.lister

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import org.json.JSONObject

/** Takes a costume sent from Cesaille's Closet and saves it as an unposted listing, photos and cost included. */
object ClosetImport {
    const val ACTION = "shop.diasplits.lister.action.ADD_LISTING"
    private val SITES = listOf(Platform.VINTED, Platform.DEPOP, Platform.MERCARI)
    private fun key(id: String) = "from_closet_$id"

    fun isFromCloset(s: Store, id: String) = s.bool(key(id), false)

    /** Where a costume goes by default: the clothes sites, not the figure shop. Null for ordinary listings. */
    fun sites(s: Store, id: String): List<Platform>? = if (isFromCloset(s, id)) SITES else null

    /** [open] is called on the screen thread with the listing's id. */
    fun receive(a: Activity, i: Intent, open: (String) -> Unit) {
        val o = runCatching { JSONObject(i.getStringExtra("listing").orEmpty()) }.getOrNull()
        val id = o?.optString("id").orEmpty()
        if (o == null || !Regex("[0-9a-fA-F-]{36}").matches(id) || o.optString("title").isBlank()) {
            Toast.makeText(a, "That costume couldn't be read. Try sending it again.", Toast.LENGTH_LONG).show()
            return
        }
        val s = Store.get(a)
        if (s.get(id) != null) {
            Toast.makeText(a, "This costume is already in DiaLister.", Toast.LENGTH_LONG).show()
            open(id)
            return
        }
        @Suppress("DEPRECATION")
        val uris = i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty().filter { it.scheme == "content" }.take(12)
        Thread {
            val photos = uris.mapNotNull { u -> runCatching { Images.importUri(a, u) }.getOrNull() }
            s.setBool(key(id), true)
            s.upsert(Item(
                id = id, photos = photos, title = o.optString("title").take(200), description = o.optString("description").take(5000),
                price = o.optString("price"), cost = o.optString("cost"), condition = o.optString("condition"), category = o.optString("category"),
                searchQuery = o.optString("searchQuery"), tagName = o.optString("tagName").take(60),
            ))
            ActivityLog.add("closet", "Added \"${o.optString("title").take(80)}\" from Cesaille's Closet with ${photos.size} photo(s)")
            a.runOnUiThread {
                if (photos.size < uris.size) Toast.makeText(a, "${uris.size - photos.size} photo(s) didn't come across.", Toast.LENGTH_LONG).show()
                open(id)
            }
        }.start()
    }
}
