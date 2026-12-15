package shop.diasplits.lister

import android.content.Context
import android.util.Log
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Posts to your Discord server through your own bot. Creates a channel per show
 * (under a "Shows" category) and a #dialister channel for everything else. All calls are blocking.
 */
object Discord {
    private const val API = "https://discord.com/api/v10"

    fun configured(s: Store) = s.str(K.DISCORD_TOKEN).isNotBlank() && s.str(K.DISCORD_GUILD).isNotBlank()

    private fun req(s: Store, path: String) = Request.Builder().url(API + path)
        .header("Authorization", "Bot " + s.str(K.DISCORD_TOKEN).trim())
        .header("User-Agent", "DiscordBot (https://diasplits.shop, 1.0)")

    private fun send(s: Store, b: Request.Builder, method: String, body: RequestBody?): String {
        repeat(3) {
            val r = b.method(method, body).build()
            val (code, text) = Http.call(r)
            if (code == 429) { // Discord rate limit: wait as asked, then retry
                val wait = runCatching { JSONObject(text).optDouble("retry_after", 1.0) }.getOrDefault(1.0)
                Thread.sleep(((wait + 0.2) * 1000).toLong()); return@repeat
            }
            if (code !in 200..299) {
                val msg = runCatching { JSONObject(text).optString("message") }.getOrNull()?.ifBlank { null } ?: text.take(200)
                throw ApiException(
                    when (code) {
                        401 -> "Discord didn't accept the bot token. Copy it again from the Developer Portal."
                        403 -> "The bot is missing a permission (needs Manage Channels, View Channels, Send Messages, Attach Files)."
                        404 -> "Discord couldn't find that server or channel. Check the Server ID."
                        else -> "Discord $code: $msg"
                    },
                )
            }
            return text
        }
        throw ApiException("Discord is busy. Try again in a minute.")
    }

    private fun json(o: Any) = o.toString().toRequestBody(Http.JSON)

    private fun guild(s: Store) = s.str(K.DISCORD_GUILD).trim()

    fun channels(s: Store): JSONArray = JSONArray(send(s, req(s, "/guilds/${guild(s)}/channels"), "GET", null))

    /** Discord channel names: lowercase, dashes, no spaces. */
    fun slug(name: String) = name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(90).ifBlank { "show" }

    /** Finds a channel by name (optionally inside a category), or creates it. type 0 = text, 4 = category. */
    fun ensureChannel(s: Store, name: String, type: Int = 0, parentId: String? = null, topic: String? = null): String {
        val all = channels(s)
        for (i in 0 until all.length()) {
            val c = all.getJSONObject(i)
            if (c.optInt("type") == type && c.optString("name").equals(name, true) &&
                (parentId == null || c.optString("parent_id") == parentId)
            ) return c.getString("id")
        }
        val body = JSONObject().put("name", name).put("type", type)
        if (parentId != null) body.put("parent_id", parentId)
        if (topic != null) body.put("topic", topic)
        return JSONObject(send(s, req(s, "/guilds/${guild(s)}/channels"), "POST", json(body))).getString("id")
    }

    /** #dialister: online sales, alerts, packing lists. */
    fun generalChannel(s: Store): String {
        s.str(K.DISCORD_GENERAL).takeIf { it.isNotBlank() }?.let { return it }
        val id = ensureChannel(s, "dialister", topic = "DiaLister: online sales, alerts and packing lists")
        s.setStr(K.DISCORD_GENERAL, id)
        return id
    }

    /** The show's own channel, created the first time it's needed. */
    fun eventChannel(ctx: Context, e: ShowEvent): String {
        val s = Store.get(ctx)
        val es = EventStore.get(ctx)
        es.event(e.id)?.discordChannelId?.takeIf { it.isNotBlank() }?.let { return it }
        val cat = s.str(K.DISCORD_SHOWS_CAT).ifBlank { ensureChannel(s, "Shows", type = 4).also { s.setStr(K.DISCORD_SHOWS_CAT, it) } }
        val id = try {
            ensureChannel(s, slug(e.name), parentId = cat, topic = listOf(e.name, e.location).filter { it.isNotBlank() }.joinToString(" · "))
        } catch (ex: ApiException) {
            // The saved category may have been deleted: make a new one and retry once.
            s.setStr(K.DISCORD_SHOWS_CAT, "")
            val c2 = ensureChannel(s, "Shows", type = 4).also { s.setStr(K.DISCORD_SHOWS_CAT, it) }
            ensureChannel(s, slug(e.name), parentId = c2)
        }
        es.upsertEvent((es.event(e.id) ?: e).copy(discordChannelId = id))
        return id
    }

    /** Posts text, split into Discord-sized pieces. */
    fun post(s: Store, channelId: String, text: String) {
        chunks(text).forEach { part ->
            try {
                send(s, req(s, "/channels/$channelId/messages"), "POST", json(JSONObject().put("content", part)))
            } catch (e: java.io.IOException) {
                // No internet (e.g. at a con): send it later.
                val c = Offline.app ?: throw e
                Offline.queueDiscord(c, channelId, part)
            }
        }
    }

    /** Posts a message with a file attached (e.g. the show spreadsheet). */
    fun postFile(s: Store, channelId: String, text: String, file: File, name: String, mime: String = "text/csv") {
        val parts = chunks(text)
        parts.dropLast(1).forEach { post(s, channelId, it) }
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("payload_json", JSONObject().put("content", parts.lastOrNull() ?: "").toString())
            .addFormDataPart("files[0]", name, file.asRequestBody(mime.toMediaType()))
            .build()
        send(s, req(s, "/channels/$channelId/messages"), "POST", body)
    }

    private fun chunks(text: String): List<String> {
        if (text.length <= 1900) return listOf(text)
        val out = mutableListOf<String>(); val sb = StringBuilder()
        text.lines().forEach { line ->
            if (sb.length + line.length + 1 > 1900) { out += sb.toString(); sb.clear() }
            sb.append(line.take(1900)).append('\n')
        }
        if (sb.isNotBlank()) out += sb.toString()
        return out
    }

    /** Runs a Discord post in the background; never blocks or crashes the app. */
    fun later(ctx: Context, what: String, block: (Store) -> Unit) {
        val s = Store.get(ctx)
        if (!configured(s)) return
        Thread {
            try { block(s) } catch (e: Exception) { Log.w("DiaLister", "Discord $what failed: ${e.message}"); ActivityLog.add("error", "Discord $what failed: ${e.message}") }
        }.start()
    }
}
