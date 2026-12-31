package shop.diasplits.closet

import org.json.JSONObject

/**
 * A sorted list of costumes with their pieces, made outside the app: {"costumes":[{a Costume, "pieces":[{a Purchase, "images":["https://…"]}],"mine":["https://…"]}]}.
 * "images" are the shop's pictures of a piece, "chartImages" are pictures of its size chart, "mine" are the person's own photos of the costume.
 * Loading adds to the closet. Costumes and purchases that are already here are filled in, never doubled or overwritten.
 */
object CostumeList {
    data class Piece(val purchase: Purchase, val images: List<String>, val charts: List<String> = emptyList())
    data class Entry(val costume: Costume, val pieces: List<Piece>, val mine: List<String> = emptyList())
    /** [photos]: purchase id to picture links, for the pieces that have no picture yet. */
    data class Loaded(val closet: Closet, val costumes: Int, val pieces: Int, val known: Int, val photos: Map<String, List<String>>, /** Costume id to own photos it doesn't have yet. */ val mine: Map<String, List<String>> = emptyMap(),
        /** Purchase id to size chart links, for the pieces without a chart. */ val charts: Map<String, List<String>> = emptyMap(), /** Pieces already here that got their measurements now. */ val measured: Int = 0)

    fun parse(text: String): List<Entry> {
        val l = runCatching { JSONObject(text).getJSONArray("costumes").objects().map { o ->
            Entry(Costume.fromJson(o), o.optJSONArray("pieces").objects().map { Piece(Purchase.fromJson(it), it.optJSONArray("images").strings(), it.optJSONArray("chartImages").strings()) }, o.optJSONArray("mine").strings())
        } }.getOrNull()
        if (l.isNullOrEmpty()) throw AppError("That isn't a costume list.")
        return l
    }

    /** Mascot pictures that came with the list, as data links. */
    fun mascots(text: String): List<String> = runCatching { JSONObject(text).optJSONArray("mascots").strings() }.getOrDefault(emptyList()).filter { it.startsWith("data:image/") }.take(2)

    private fun words(s: String) = s.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length > 1 }.toSet()
    /** One says the same as the other, or less: "Mikuru" and "Mikuru Asahina". */
    private fun fits(a: String, b: String): Boolean { val x = words(a); val y = words(b); return x.isNotEmpty() && y.isNotEmpty() && (x.containsAll(y) || y.containsAll(x)) }
    private fun alike(a: Purchase, b: Purchase): Boolean {
        val x = words(a.listed.ifBlank { a.name }); val y = words(b.listed.ifBlank { b.name })
        return x.isNotEmpty() && y.isNotEmpty() && x.intersect(y).size * 2 >= minOf(x.size, y.size) + 1
    }

    private fun find(p: Purchase, free: List<Purchase>): Purchase? {
        val order = if (p.orderNo.isBlank()) emptyList() else free.filter { it.orderNo.trim() == p.orderNo.trim() }
        if (order.isNotEmpty()) return order.filter { it.total == p.total }.singleOrNull() ?: order.filter { alike(it, p) }.singleOrNull()
        val near = 5 * 86_400_000L
        return free.filter { (it.orderNo.isBlank() || p.orderNo.isBlank()) && it.store.equals(p.store, true) && it.total == p.total && it.total > 0 &&
            (it.date == 0L || p.date == 0L || kotlin.math.abs(it.date - p.date) <= near) && alike(it, p) }.singleOrNull()
    }

    fun load(c: Closet, list: List<Entry>): Loaded {
        var out = c
        val taken = list.map { it.costume.id }.toMutableSet()
        val used = list.flatMap { e -> e.pieces.map { it.purchase.id } }.toMutableSet()
        var costumes = 0; var added = 0; var known = 0
        val photos = LinkedHashMap<String, List<String>>(); val mine = LinkedHashMap<String, List<String>>(); val charts = LinkedHashMap<String, List<String>>(); var measured = 0
        for (e in list) {
            val old = e.pieces.map { x -> c.purchase(x.purchase.id) ?: find(x.purchase, c.purchases.filter { it.id !in used })?.also { used += it.id } }
            fun same(o: Costume) = fits(o.character.ifBlank { o.name }, e.costume.character) && (o.series.isBlank() || fits(o.series, e.costume.series))
            // The same costume, the one its pieces already hang on, or the only one of that character.
            val home = c.costume(e.costume.id)
                ?: old.mapNotNull { it?.costumeId?.let(c::costume) }.distinct().singleOrNull()?.takeIf { it.id !in taken }
                ?: c.costumes.filter { it.id !in taken && same(it) }.singleOrNull()?.takeIf { list.count { x -> fits(x.costume.character, e.costume.character) && fits(x.costume.series, e.costume.series) } == 1 }
            if (home == null) { out = out.copy(costumes = out.costumes + e.costume); costumes++ }
            else { taken += home.id; out = out.put(home.copy(series = home.series.ifBlank { e.costume.series }, character = home.character.ifBlank { e.costume.character }, size = home.size.ifBlank { e.costume.size })) }
            val id = home?.id ?: e.costume.id
            e.mine.filter { fileName(it) !in home?.photos.orEmpty() }.let { if (it.isNotEmpty()) mine[id] = (mine[id].orEmpty() + it).distinct() }
            e.pieces.forEachIndexed { i, x ->
                val was = old[i]
                val p = if (was == null) { added++; x.purchase.copy(costumeId = id) } else { known++; was.copy(costumeId = was.costumeId.ifBlank { id }, orderNo = was.orderNo.ifBlank { x.purchase.orderNo }, url = was.url.ifBlank { x.purchase.url }).sized(x.purchase) }
                out = if (was == null) out.copy(purchases = out.purchases + p) else out.put(p)
                if (p.photos.isEmpty() && x.images.isNotEmpty()) photos[p.id] = x.images
                if (p.charts.isEmpty() && x.charts.isNotEmpty()) charts[p.id] = x.charts
                if (was != null && was.measures.isBlank() && p.measures.isNotBlank()) measured++
            }
        }
        return Loaded(out, costumes, added, known, photos, mine, charts, measured)
    }

    /** Measurements belong to a size, so they are only taken over when the size is the same or wasn't filled in. */
    private fun Purchase.sized(o: Purchase): Purchase {
        val same = size.isBlank() || o.size.isBlank() || size.trim().equals(o.size.trim(), true)
        return if (!same) this else copy(size = size.ifBlank { o.size }, measures = measures.ifBlank { o.measures })
    }

    /** An own photo always gets the same file name, so loading a list again doesn't add it twice. */
    fun fileName(link: String) = "mine-" + java.util.UUID.nameUUIDFromBytes(link.toByteArray()) + ".jpg"

    fun pagePicture(html: String): String? = Regex("(?is)<meta\\b[^>]*og:image(?::secure_url)?[\"'][^>]*>").findAll(html).firstNotNullOfOrNull { Regex("(?i)content=[\"']([^\"']+)").find(it.value)?.groupValues?.get(1) }
        ?.replace("&amp;", "&")?.let { if (it.startsWith("//")) "https:$it" else it.replaceFirst("http://", "https://") }?.takeIf { it.startsWith("https://") }

    /** Shop lists show small copies, like photo.jpg_220x220q75.jpg_.avif. The full picture is the address without that ending. */
    fun full(url: String): String = url.replace(Regex("(?i)(\\.(?:jpe?g|png|webp))_[^/?]*(\\?.*)?$"), "$1")
}
