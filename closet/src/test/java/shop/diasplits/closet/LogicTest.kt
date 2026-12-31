package shop.diasplits.closet

import org.junit.Assert.*
import org.junit.Test

class LogicTest {
    @Test fun money() {
        assertEquals(123450L, Money.parse("US $1,234.50")); assertEquals(1234L, Money.parse("12,34 €")); assertEquals(198000L, Money.parse("¥1,980"))
        assertEquals(-250L, Money.parse("-$2.50")); assertEquals(1000L, Money.parse("10")); assertNull(Money.parse("free")); assertEquals("$1,234.50", Money.usd(123450))
        for (t in listOf(100L, 101L, -7L, 0L)) assertEquals(t, Money.split(t, listOf(333, 333, 1)).sum())
        assertEquals(listOf(50L, 50L), Money.split(100, listOf(0, 0)))
    }

    private val reply = """```json
      {"orders":[{"store":"AliExpress","order_no":"81234","date":"2026-03-04","currency":"USD","status":"shipped","tracking":"LP1","total":61.37,"shipping":4.99,
       "items":[{"name":"Sailor Moon dress","variant":"M","qty":1,"line_total":45.00,"link":1,"image":2,"kind":"OUTFIT"},{"name":"Blonde wig","qty":1,"line_total":18.38,"link":9,"image":null,"kind":"WIG"}]},
       {"store":"Superbuy","order_no":"PN5","date":"2026-03-20","currency":"CNY","status":"arrived","total":200,"shipping":200,"items":[]}]}
      ```"""

    @Test fun ordersAddUpToWhatWasCharged() {
        val d = Orders.parse(reply, listOf("https://a/1"), listOf("x", "https://a/2.jpg"))
        assertEquals(3, d.size)
        assertEquals(6137L, d.take(2).sumOf { it.purchase.total })
        assertEquals("https://a/1", d[0].purchase.url); assertEquals("", d[1].purchase.url); assertEquals("https://a/2.jpg", d[0].imageUrl)
        assertEquals(Kind.SHIPPING, d[2].purchase.kind); assertEquals(20000L, d[2].purchase.total); assertEquals(How.AGENT, d[2].purchase.how)
    }

    @Test fun missingPrices() {
        fun items(second: String) = Orders.parse("""{"orders":[{"store":"S","currency":"USD","total":30,"shipping":5,"items":[{"name":"a","line_total":10},{"name":"b","line_total":null}$second]}]}""")
        val one = items(""); assertEquals(1500L, one[1].purchase.price); assertTrue(one[1].purchase.flag.isNotBlank())
        val two = items(""",{"name":"c","line_total":null}"""); assertEquals(0L, two[1].purchase.price); assertTrue(two[2].purchase.flag.contains("wasn't shown"))
    }

    @Test fun readingTwiceAddsNothing() {
        val d = Orders.parse(reply)
        val a = Orders.merge(Closet(), d); assertEquals(3, a.added.size)
        val edited = a.closet.put(a.closet.purchases.first { it.name.contains("wig") }.copy(price = 999, costumeId = "c"))
        val b = Orders.merge(edited, Orders.parse(reply.replace("shipped", "arrived")))
        assertEquals(0, b.added.size); assertEquals(2, b.updated)
        val wig = b.closet.purchases.first { it.name.contains("wig") }; assertEquals(999L, wig.price); assertEquals(Stage.ARRIVED, wig.stage); assertEquals("c", wig.costumeId)
        // An older email must not move it backwards.
        assertEquals(Stage.ARRIVED, Orders.merge(b.closet, d).closet.purchases.first { it.name.contains("wig") }.stage)
        val other = Orders.merge(a.closet, Orders.parse(reply.replace("Blonde wig", "Usagi hair").replace("18.38", "17.00"))); assertEquals(1, other.added.size); assertTrue(other.added[0].purchase.flag.contains("81234"))
        val gone = Orders.merge(Closet(dismissed = d.map { Orders.key(it.purchase) }), d); assertEquals(0, gone.added.size)
    }

    @Test fun shippingEmailUpdatesTheOrder() {
        val c = Orders.merge(Closet(), Orders.parse(reply)).closet
        val mail = Orders.parse("""{"orders":[{"store":"AliExpress","order_no":"81234","status":"arrived","total":null,"shipping":0,"items":[{"name":"Sailor Moon dress cosplay for women","line_total":null},{"name":"Mystery thing","line_total":null}]}]}""")
        val r = Orders.merge(c, mail)
        assertEquals(0, r.added.size); assertEquals(1, r.updated); assertEquals(4500L, r.closet.purchases.first { it.name.contains("dress") }.price)
    }

    @Test fun parcelIsSharedOnceAndExactly() {
        val dress = Purchase(id = "d", costumeId = "1", price = 3000); val wig = Purchase(id = "w", costumeId = "1", price = 1000)
        val shoe = Purchase(id = "s", costumeId = "2", price = 6001); val planned = Purchase(id = "p", costumeId = "1", price = 9999, stage = Stage.TO_BUY)
        val parcel = Purchase(id = "x", kind = Kind.SHIPPING, shipping = 20000, currency = "CNY", rate = 0.1391, splitTo = listOf("d", "w", "s", "p", "gone"))
        val c = Closet(listOf(Costume(id = "1"), Costume(id = "2")), listOf(dress, wig, shoe, planned, parcel))
        assertEquals(10001L + 2782, Costs.of(c, "1").cents + Costs.of(c, "2").cents)
        assertEquals(Costs.of(c, "1").cents, Costs.byKind(c, "1").sumOf { it.second })
        val noRate = c.put(parcel.copy(rate = 0.0)); assertTrue(Costs.of(noRate, "1").missing); assertEquals(4000L, Costs.of(noRate, "1").cents)
        // Nothing left to share it with: the parcel's cost comes back instead of vanishing.
        assertEquals(2782L, Costs.landed(Closet(purchases = listOf(parcel)))["x"]!!.cents)
        assertEquals(c, Closet.fromJson(org.json.JSONObject(c.toJson().toString())))
    }

    @Test fun sizeCharts() {
        assertEquals("94-98 cm (37-38.6 in)", SizeChart.both("94-98", "cm")); assertEquals("94-98 cm (37-38.6 in)", SizeChart.both("94 – 98", "cm"))
        assertEquals("10 in (25.4 cm)", SizeChart.both("10", "in")); assertEquals("free size", SizeChart.both("free size", "cm"))
        val m = SizeChart.format("""{"unit":"cm","measurements":[{"name":"Bust","value":"94-98"},{"name":"Length","value":45},{"name":"Hips","value":null}]}""")
        assertEquals("Bust: 94-98 cm (37-38.6 in)\nLength: 45 cm (17.7 in)", m)
        assertEquals("M", Orders.sizeIn("Blue, M")); assertEquals("XL", Orders.sizeIn("Size:XL")); assertEquals("", Orders.sizeIn("S-M")); assertEquals("", Orders.sizeIn("Men's 100cm")); assertEquals("2XL", Orders.sizeIn("Black/2XL"))
        val p = Purchase(name = "Coat", kind = Kind.OUTFIT, size = "M", measures = m, charts = listOf("c.jpg"))
        val d = Resale.description(Costume(name = "Moon"), listOf(p), emptyList(), true)
        assertTrue(d.contains("Coat, size M")); assertTrue(d.contains("• Bust: 94-98 cm (37-38.6 in)"))
        assertEquals(p, Purchase.fromJson(p.toJson())); assertTrue("c.jpg" in Closet(purchases = listOf(p)).files)
    }

    @Test fun findsCosplays() {
        val d = Orders.parse("""{"orders":[{"store":"AliExpress","order_no":"9","currency":"USD","status":"arrived","total":40,"items":[
            {"name":"Lucky Star school uniform","variant":"M","line_total":25,"kind":"OUTFIT","cosplay":true,"series":"Lucky Star","character":"","cast":["Konata Izumi","Kagami Hiiragi"]},
            {"name":"Long blue wig","line_total":10,"kind":"WIG","cosplay":true,"series":"Lucky star","character":"Konata Izumi","cast":[]},
            {"name":"Phone case","line_total":5,"kind":"OTHER","cosplay":false}]}]}""")
        var c = Orders.merge(Closet(), d).closet
        c = Closet.fromJson(c.toJson())
        val a = Cosplays.asks(c).single(); assertEquals(2, a.pieces.size); assertEquals("Lucky Star", a.series); assertEquals(listOf("Konata Izumi", "Kagami Hiiragi"), a.cast)
        // A second outfit is its own question, and an unknown series is never lumped in.
        val more = c.put(Purchase("u2", name = "Lucky Star summer uniform", kind = Kind.OUTFIT, look = Look.COSPLAY, series = "Lucky Star", character = "Tsukasa Hiiragi")).put(Purchase("w", name = "Red wig", kind = Kind.WIG, look = Look.COSPLAY)).put(Purchase("t", name = "Wish", look = Look.COSPLAY, stage = Stage.TO_BUY))
        assertEquals(listOf(1, 1, 2), Cosplays.asks(more).map { it.pieces.size }.sorted())
        val (made, costume) = Cosplays.create(c, a.pieces.map { it.id }.toSet(), "Lucky Star ", "Konata Izumi")
        assertEquals("Konata Izumi", costume.name); assertEquals("M", costume.size); assertEquals(Status.READY, costume.status); assertEquals(2, made.pieces(costume.id).size); assertTrue(Cosplays.asks(made).isEmpty())
        assertEquals(costume, Cosplays.match(made, "lucky star", "")); assertNull(Cosplays.match(made, "Lucky Star", "Kagami Hiiragi"))
        val no = Cosplays.notCosplay(c, a.pieces.map { it.id }.toSet()); assertEquals(1, no.purchases.size); assertEquals(1, Orders.merge(no, d).closet.purchases.size)
    }

    @Test fun olderPurchasesGetLookedAt() {
        val c = Closet(purchases = listOf(Purchase("a", name = "x"), Purchase("b", name = "y"), Purchase("d", name = "z", look = Look.OTHER)))
        val r = Cosplays.apply(c, listOf("a", "b", "d"), """```json
            {"items":[{"n":1,"cosplay":true,"series":"Frieren","cast":["Fern"]},{"n":2,"cosplay":false},{"n":3,"cosplay":true},{"n":9,"cosplay":true}]}```""")
        assertEquals(listOf(Look.COSPLAY, Look.OTHER, Look.OTHER), r.purchases.map { it.look }); assertEquals(listOf("Fern"), r.purchase("a")!!.cast)
    }

    /** Laid out like AliExpress's order emails, with made-up details. */
    private fun aliEmail(vararg items: Triple<String, String, Int>, total: String?) = "<table><img src=\"https://pic/logo.png\"><a href=\"https://www.aliexpress.com/p/order/detail.html?orderId=8200000000000001&amp;x=1\">Track order</a>" +
        items.mapIndexed { i, (n, v, q) -> """<td class="EDM-ORDER-LOGISTICS-product-image"><img src="https://pic/$i.jpg" style="x"></td><td colspan="2" class="EDM-ORDER-LOGISTICS-product-name" style="color: #000"><div>
            <span>$n</span></div></td><td class="EDM-ORDER-LOGISTICS-sku" style="a">$v</td><td width="85" class="EDM-ORDER-LOGISTICS-sku EDM-ORDER-LOGISTICS-number" align="right">x$q</td>""" }.joinToString("") +
        (total?.let { """<td class="EDM-ORDER-LOGISTICS-price-text">Order total</td><td class="EDM-ORDER-LOGISTICS-price" align="right">$it</td>""" } ?: "") + "<div>Ship to</div><p>1 Main St</p><td class=\"EDM-COLUMNS-THREE-price\">\$22.67</td>"

    @Test fun aliExpressEmails() {
        val one = AliExpress.read("Order 8200000000000001: order confirmed", aliEmail(Triple("Game Cosplay Series:Goddess o...", "Costume, XXL", 1), total = "\$123.11"), 5000)!!
        val p = one.drafts.single().purchase
        assertEquals(12311L, p.total); assertEquals("XXL", p.size); assertEquals("", p.flag); assertEquals("8200000000000001", p.orderNo); assertEquals(Kind.OUTFIT, p.kind); assertEquals(5000L, p.date); assertEquals("https://pic/0.jpg", one.drafts[0].imageUrl); assertEquals(Look.UNKNOWN, p.look)
        // The delivery emails move the same piece along, with or without its details.
        var c = Orders.merge(Closet(), one.drafts).closet
        c = Orders.merge(c, AliExpress.read("Order 8200000000000001: collected by the carrier", aliEmail(Triple("Game Cosplay Series:Goddess o...", "Costume, XXL", 1), total = null), 9000)!!.drafts).closet
        assertEquals(1, c.purchases.size); assertEquals(Stage.SHIPPED, c.purchases[0].stage); assertEquals(12311L, c.purchases[0].total)
        val done = AliExpress.read("Order 8200000000000001: delivered", "<p>Your package is here</p>", 9000)!!; assertTrue(done.drafts.isEmpty())
        c = Orders.advance(c, done.orderNo, done.stage); assertEquals(Stage.ARRIVED, c.purchases[0].stage)
        // The AI names it, and the full name on the order page still finds it.
        val named = Cosplays.apply(c, listOf(c.purchases[0].id), """{"items":[{"n":1,"cosplay":true,"series":"Goddess of Victory: Nikke","character":"Modernia","cast":[],"title":"Goddess of Victory: Nikke costume"}]}""")
        assertEquals("Goddess of Victory: Nikke costume", named.purchases[0].name)
        fun page(n: String) = Orders.parse("""{"orders":[{"store":"AliExpress","order_no":"8200000000000001","total":123.11,"items":[{"name":"$n","variant":"Costume, XXL","line_total":120},{"name":"Hair clip","line_total":3.11}]}]}""")
        val full = "Game Cosplay Series: Goddess of Victory Modernia Costume"
        val m = Orders.merge(named, page(full)); assertEquals(1, m.added.size); assertEquals("Hair clip", m.added[0].purchase.name); assertEquals(full, m.closet.purchase(p.id)!!.listed)
        assertEquals(full, Orders.merge(c, page(full)).closet.purchase(p.id)!!.name)
        val gone = Cosplays.notCosplay(c, setOf(p.id)); assertTrue(Orders.merge(gone, page(full)).added.none { it.purchase.name == full })
    }

    @Test fun aliExpressSeveralPieces() {
        val r = AliExpress.read("Order 8200000000000001: order confirmed", aliEmail(Triple("Lucky Star uniform", "Blue, M", 1), Triple("Long blue wig", "", 2), total = "US \$30.01"), 0)!!.drafts.map { it.purchase }
        assertEquals(3001L, r.sumOf { it.total }); assertEquals(listOf(1, 2), r.map { it.qty }); assertTrue(r.all { "shared evenly" in it.flag }); assertEquals(Kind.WIG, r[1].kind)
        assertNull(AliExpress.read("Order 8200000000000001: order confirmed", aliEmail(Triple("a", "", 1), total = "€12.00"), 0)); assertNull(AliExpress.read("Order 8200000000000001: refund issued", "", 0)); assertNull(AliExpress.read("Order 8200000000000001: order confirmed", "<p>new layout</p>", 0))
        for ((t, w) in listOf("order shipped" to Stage.SHIPPED, "collected by the carrier" to Stage.SHIPPED, "out for delivery" to Stage.SHIPPED, "delivered" to Stage.ARRIVED, "awaiting payment" to null)) assertEquals(t, w, AliExpress.stage("Order 82: $t"))
        assertTrue(AliExpress.isFrom("AliExpress <transaction@notice.aliexpress.com>")); assertFalse(AliExpress.isFrom("AliExpress <x@aliexpress.com.example.org>"))
        assertEquals("Order total\n\$5", AliExpress.trim("Order total\n\$5\nShip to\n1 Main St"))
    }

    @Test fun opensOnlyWhatMatters() {
        var n = 0L; val ali = "AliExpress <transaction@notice.aliexpress.com>"; val amz = "Amazon.com <shipment-tracking@amazon.com>"
        fun h(s: String, from: String = ali) = Mailbox.Head("m${++n}", s, n, from)
        val a = "8200000000000001"; val b = "8200000000000002"; val c = "8200000000000003"; val d = "8200000000000004"
        val heads = listOf(h("Order $a: order confirmed"), h("Order $a: order shipped"), h("Order $a: delivery update"), h("Order $a: delivery update"), h("Package UUSC000000000000: left the departure region"), h("Your 2 packages have delivery updates"),
            h("Order $b: order shipped"), h("Order $b: collected by the carrier"), h("Order $c: delivery update"), h("Order $d: order confirmed"), h("Order $d: cancelled"), h("Get US \$1.00 off your order"),
            h("Your Amazon.com order of \"Long Blue Wig for...\"", amz), h("Delivered: \"Long Blue Wig for...\"", amz), h("Your Amazon.com order has shipped (#112-1234567-1234567)", amz), h("Payment Success", "x@superbuy.com"))
        val p = MailPlan.make(heads, emptySet(), setOf(c))
        assertEquals(listOf("Order $d: order confirmed", "Order $b: order shipped", "Order $a: order confirmed"), p.open.map { it.subject })
        assertEquals(listOf("Payment Success", "Your Amazon.com order of \"Long Blue Wig for...\""), p.unsure.map { it.subject }); assertTrue(p.ai.isEmpty())
        // Every email ends up somewhere exactly once.
        assertEquals(heads.map { it.id }.sorted(), (p.open.map { it.id } + p.follow.values.flatten() + p.ai.map { it.id } + p.unsure.map { it.id } + p.skip).sorted())
        val closet = Closet(purchases = listOf(Purchase("a", orderNo = a, store = "AliExpress"), Purchase("d", orderNo = d, store = "AliExpress"), Purchase("w", store = "Amazon.com", name = "Long Blue Wig for Cosplay"), Purchase("z", store = "Amazon", orderNo = "112-1234567-1234567")))
        assertEquals(listOf(Stage.SHIPPED, Stage.REFUNDED, Stage.ARRIVED, Stage.SHIPPED), MailPlan.move(closet, p.moves).purchases.map { it.stage })
        // Next time, an order that was read before isn't opened again.
        val seen = p.open.map { it.id }.toSet() + p.follow.values.flatten(); assertTrue(MailPlan.make(heads + h("Order $a: delivery update"), seen, emptySet()).open.none { a in it.subject })
        assertEquals(Stage.ARRIVED, Orders.settle(Closet(purchases = listOf(Purchase(store = "AliExpress", stage = Stage.SHIPPED, date = 1))), 90 * 86_400_000L).purchases[0].stage)
    }

    @Test fun newestVersion() {
        fun refs(vararg t: String) = org.json.JSONArray().apply { t.forEach { put(org.json.JSONObject().put("ref", "refs/tags/$it")) } }
        assertEquals(12, Updater.newest(refs("closet-v2", "closet-v12", "closet-v9", "closet-vtest"))); assertEquals(0, Updater.newest(refs()))
        fun entry(tag: String, title: String) = "<entry><link rel=\"alternate\" href=\"https://github.com/a/b/releases/tag/$tag\"/><title>$title</title></entry>"
        val u = Updater.newestInList("<feed><title>x</title>" + entry("v153", "DiaLister 1.54") + entry("closet-v9", "Cesaille's Closet 1.9") + entry("closet-v10", "Cesaille's Closet 2.0"))!!
        assertEquals(10, u.code); assertEquals("2.0", u.name); assertTrue(u.url.endsWith("/releases/download/closet-v10/CesaillesCloset.apk")); assertNull(Updater.newestInList(entry("v153", "DiaLister 1.54")))
    }

    @Test fun listing() {
        val c = Costume(id = "abcdef12-0", name = "Moon", character = "Sailor Moon", series = "Sailor Moon", size = "M")
        val p = listOf(Purchase(id = "1", costumeId = c.id, name = "Dress", kind = Kind.OUTFIT, price = 4500), Purchase(id = "2", costumeId = c.id, name = "Post", kind = Kind.SHIPPING, shipping = 500))
        val lines = Resale.costLines(Closet(listOf(c), p), p)
        val d = Resale.description(c, Resale.included(p), lines, true)
        assertTrue(d.contains("$50.00")); assertFalse(d.contains("Post")); assertFalse(Resale.description(c, p, lines, false).contains("$"))
        assertEquals("Sailor Moon Cosplay Costume Size M", Resale.title(c, true, p)); assertEquals(Resale.listingId(c, false, p), Resale.listingId(c, false, p.reversed()))
        assertEquals("CC-ABCDEF12", c.code)
    }

    private fun piece(id: String, name: String, price: Long, order: String = "", img: String = "https://i/$id.jpg") = """{"id":"$id","name":"$name","kind":"WIG","store":"AliExpress","orderNo":"$order","price":$price,"date":1000,"images":["$img"]}"""
    private val sorted = """{"costumes":[
      {"id":"L1","name":"Mikuru Asahina","character":"Mikuru Asahina","series":"Haruhi Suzumiya","pieces":[${piece("l1", "Orange wig lace front", 1874, "811")},${piece("l2", "Haruhi school uniform", 7797, "812")}]},
      {"id":"L2","name":"Marin maid","character":"Marin","series":"My Dress-Up Darling","pieces":[${piece("l3", "Marin maid dress", 3111)}]},
      {"id":"L3","name":"Marin race queen","character":"Marin","series":"My Dress-Up Darling","pieces":[${piece("l4", "Marin race suit", 3747)}]}]}"""

    @Test fun costumeListFillsInWithoutDoubling() {
        val mine = Closet(
            listOf(Costume("m", "Mikuru", "Mikuru", "The Melancholy of Haruhi Suzumiya"), Costume("k", "Marin", "Marin Kitagawa", "My Dress-Up Darling")),
            listOf(Purchase("a", "m", "My orange wig", listed = "Orange wig l...", store = "AliExpress", orderNo = "811", price = 1874, photos = listOf("x.jpg")), Purchase("b", "", "Haruhi school uniform", store = "AliExpress", price = 7797)))
        val r = CostumeList.load(mine, CostumeList.parse(sorted))
        assertEquals(2, r.costumes); assertEquals(2, r.pieces); assertEquals(2, r.known)
        assertEquals(listOf("m", "k", "L2", "L3"), r.closet.costumes.map { it.id }) // two Marins in the list, so neither is assumed to be the one here
        assertEquals("My orange wig", r.closet.purchase("a")!!.name); assertEquals("m", r.closet.purchase("b")!!.costumeId); assertEquals("812", r.closet.purchase("b")!!.orderNo)
        assertEquals(setOf("b", "l3", "l4"), r.photos.keys)
        val again = CostumeList.load(r.closet, CostumeList.parse(sorted))
        assertEquals(r.closet, again.closet); assertEquals(0, again.costumes + again.pieces)
        val fresh = CostumeList.load(Closet(), CostumeList.parse(sorted)); assertEquals(3, fresh.costumes); assertEquals(4, fresh.pieces); assertEquals("L1", fresh.closet.purchase("l2")!!.costumeId)
        assertTrue(runCatching { CostumeList.parse("{}") }.exceptionOrNull() is AppError); assertTrue(runCatching { CostumeList.parse("nope") }.exceptionOrNull() is AppError)
    }

    @Test fun ownPhotosGoOnTheCostume() {
        val list = CostumeList.parse("""{"costumes":[{"id":"L1","name":"Mikuru Asahina","character":"Mikuru Asahina","series":"Haruhi Suzumiya","pieces":[${piece("l1", "Orange wig", 1874, "811")}],"mine":["https://i/me1.jpg","https://i/me2.jpg"]}]}""")
        // On a costume that is already here under its own id, next to the photos it has.
        val mine = Closet(listOf(Costume("m", "Mikuru", "Mikuru", "The Melancholy of Haruhi Suzumiya", photos = listOf("own.jpg", CostumeList.fileName("https://i/me1.jpg")))), listOf(Purchase("l1", "m", "Orange wig", orderNo = "811", price = 1874)))
        val r = CostumeList.load(mine, list)
        assertEquals(mapOf("m" to listOf("https://i/me2.jpg")), r.mine); assertEquals(mine, r.closet); assertEquals(0, r.costumes + r.pieces)
        assertEquals(mapOf("L1" to listOf("https://i/me1.jpg", "https://i/me2.jpg")), CostumeList.load(Closet(), list).mine)
    }

    @Test fun findsCostumesByTyping() {
        val lucy = Costume(name = "Lucy (bunny)", character = "Lucy", series = "Cyberpunk: Edgerunners", location = "Bag 4")
        for (q in listOf("", "lucy", "LUCY cyber", "bunny ", "bag 4")) assertTrue(q, lucy.matches(q))
        assertFalse(lucy.matches("lucy zenless"))
    }

    @Test fun listBringsSizes() {
        fun p(id: String, x: String) = """{"id":"$id","name":"Dress $id","orderNo":"$id","price":100,"size":"XL","measures":"Bust: 99-102 cm","chartImages":["https://i/c.jpg"]$x}"""
        val list = CostumeList.parse("""{"costumes":[{"id":"C","name":"A","character":"A","pieces":[${p("1", "")},${p("2", "")},${p("3", "")},${p("4", "")}]}]}""")
        val mine = Closet(listOf(Costume("C", "A", "A")), listOf(Purchase("1", "C", "Dress"), Purchase("2", "C", "Dress", size = "M"), Purchase("3", "C", "Dress", size = "xl", measures = "Mine", charts = listOf("c.jpg"))))
        val r = CostumeList.load(mine, list); fun of(id: String) = r.closet.purchase(id)!!.let { it.size to it.measures }
        assertEquals("XL" to "Bust: 99-102 cm", of("1")); assertEquals("M" to "", of("2")); assertEquals("xl" to "Mine", of("3")); assertEquals("XL" to "Bust: 99-102 cm", of("4"))
        assertEquals(setOf("1", "2", "4"), r.charts.keys); assertEquals(1, r.measured)
        assertEquals("Mozilla/5.0 (Linux; Android 16; X) AppleWebKit/537.36 Chrome/140.0.0.0 Mobile Safari/537.36", browserName("Mozilla/5.0 (Linux; Android 16; X; wv) AppleWebKit/537.36 Version/4.0 Chrome/140.0.0.0 Mobile Safari/537.36"))
    }

    @Test fun fullSizePictures() {
        assertEquals("https://u.com/cdn/a.jpg?v=1&w=2", CostumeList.pagePicture("""<head><meta property="og:title" content="x"><meta property="og:image" content="http://u.com/cdn/a.jpg?v=1&amp;w=2"><meta property="og:image:secure_url" content="https://b"></head>"""))
        assertEquals("https://u.com/b.png", CostumeList.pagePicture("<meta content='//u.com/b.png' property='og:image'/>")); assertNull(CostumeList.pagePicture("<p>none</p>"))
        assertEquals("https://ae01.alicdn.com/kf/S1.jpg", CostumeList.full("https://ae01.alicdn.com/kf/S1.jpg_220x220q75.jpg_.avif"))
        assertEquals("https://img.alicdn.com/i/a.png", CostumeList.full("https://img.alicdn.com/i/a.png_60x60.jpg"))
        for (u in listOf("https://x/a.jpg", "https://x/a_b.jpg?v=1", "https://x/pic")) assertEquals(u, CostumeList.full(u))
    }
}
