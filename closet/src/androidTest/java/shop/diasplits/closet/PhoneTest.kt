package shop.diasplits.closet

import android.content.Intent
import android.graphics.*
import android.net.Uri
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import shop.diasplits.closet.ui.READ_PAGE
import shop.diasplits.closet.ui.parsePage
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class PhoneTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val ctx = ins.targetContext
    private val dev = UiDevice.getInstance(ins)
    private val store = Store.get(ctx)

    private fun shot(n: String) { dev.waitForIdle(); Thread.sleep(900); dev.executeShellCommand("screencap -p /data/local/tmp/shot-$n.png") }
    private fun tap(t: String) {
        dev.waitForIdle(); Thread.sleep(400)
        repeat(3) { try { dev.wait(Until.findObject(By.text(t)), 5000)?.let { it.click(); return } } catch (e: StaleObjectException) { Thread.sleep(500) } }
        seen(t, 1000)
    }
    private fun seen(t: String, ms: Long = 15000) {
        if (dev.wait(Until.hasObject(By.textContains(t)), ms)) return
        shot("fail-" + t.filter { it.isLetter() }.take(12))
        val all = dev.findObjects(By.textContains("")).mapNotNull { runCatching { it.text }.getOrNull() }
        fail("Expected \"$t\" in ${dev.currentPackageName}: $all")
    }
    private fun down(t: String) { repeat(20) { if (dev.wait(Until.hasObject(By.textContains(t)), 900)) return; dev.swipe(dev.displayWidth / 2, dev.displayHeight * 3 / 4, dev.displayWidth / 2, dev.displayHeight / 2, 90); dev.waitForIdle() }; shot("fail-scroll"); fail("Never scrolled to \"$t\"") }

    private fun photo(bg: Int, fg: Int): String {
        val b = Bitmap.createBitmap(900, 1250, Bitmap.Config.ARGB_8888); val g = Canvas(b); g.drawColor(bg)
        val p = Paint(1).apply { color = fg }
        g.drawPath(Path().apply { moveTo(380f, 260f); lineTo(520f, 260f); lineTo(570f, 560f); lineTo(740f, 1100f); lineTo(160f, 1100f); lineTo(330f, 560f); close() }, p)
        g.drawCircle(450f, 170f, 80f, p)
        return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray().let { Media.addImage(store, it)!! }
    }

    private val moon = Costume(id = "a1b2c3d4-0000-4000-8000-000000000001", name = "Princess Serenity gown", character = "Princess Serenity", series = "Sailor Moon", status = Status.READY, size = "M", condition = "Like new", location = "Hall closet, bag 4", worn = "Once, Tekko 2026")

    @Before fun seed() {
        dev.wakeUp(); dev.executeShellCommand("wm dismiss-keyguard")
        val c = moon.copy(photos = listOf(photo(Color.rgb(214, 224, 244), Color.WHITE), photo(Color.rgb(60, 70, 110), Color.rgb(230, 235, 250))))
        val others = listOf(
            Costume(id = "b0000000-0000-4000-8000-000000000002", name = "Frieren travel outfit", character = "Frieren", series = "Frieren: Beyond Journey's End", photos = listOf(photo(Color.rgb(205, 220, 205), Color.rgb(250, 250, 245)))),
            Costume(id = "c0000000-0000-4000-8000-000000000003", name = "Nakano Miku school uniform", character = "Nakano Miku", series = "The Quintessential Quintuplets", status = Status.REPAIR),
        )
        fun d(s: String) = Orders.date(s)
        val ps = listOf(
            Purchase("p1", c.id, "White satin gown with gold trim", Kind.OUTFIT, How.BOUGHT, Stage.ARRIVED, "AliExpress", date = d("2026-02-03"), price = 8450, shipping = 1210, orderNo = "8123456789", size = "M", measures = "Bust: 94-98 cm (37-38.6 in)\nWaist: 76-80 cm (29.9-31.5 in)", charts = listOf(Media.addImage(store, chart())!!)),
            Purchase("p2", c.id, "Blonde wig, 100 cm with buns", Kind.WIG, How.AGENT, Stage.ARRIVED, "Superbuy", date = d("2026-02-11"), currency = "CNY", price = 18800, rate = 0.1391),
            Purchase("p3", c.id, "Crescent moon wand", Kind.PROP, How.COMMISSION, Stage.ARRIVED, "Etsy", date = d("2026-03-01"), price = 6500, fees = 520),
            Purchase("p4", c.id, "White heels", Kind.SHOES, How.BOUGHT, Stage.TO_BUY, "Amazon", price = 3200),
            Purchase("p5", others[0].id, "Frieren robe and capelet", Kind.OUTFIT, How.AGENT, Stage.SHIPPED, "Superbuy", date = d("2026-11-20"), currency = "CNY", price = 42000, rate = 0.1391),
            Purchase("p6", "", "Superbuy parcel shipping", Kind.SHIPPING, How.AGENT, Stage.ARRIVED, "Superbuy", date = d("2026-02-20"), currency = "CNY", shipping = 21000, rate = 0.1391, splitTo = listOf("p2", "p5")),
            Purchase("p7", "", "Red ribbon choker", Kind.ACCESSORY, How.BOUGHT, Stage.ORDERED, "AliExpress", date = d("2026-12-20"), price = 499, flag = "The price wasn't shown, so it was worked out from the order total."),
        )
        store.update { Closet(listOf(c) + others, ps) }
    }

    private fun open() {
        // The emulator's own launcher sometimes hangs at startup and puts a dialog over everything.
        dev.findObject(By.textContains("Close app"))?.click()
        ctx.startActivity(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)); seen("Princess Serenity gown") }

    @Test fun a_walkThroughAndSendToDiaLister() {
        open(); shot("01-closet")
        tap("Purchases"); seen("Red ribbon choker"); shot("02-purchases")
        tap("Shops"); seen("AliExpress"); shot("03-shops")
        tap("Closet"); tap("Princess Serenity gown"); seen("with shipping"); shot("04-costume")
        down("Crescent moon wand"); shot("05-pieces")
        dev.pressBack(); seen("costumes,"); tap("Princess Serenity gown"); seen("with shipping"); down("Bag label"); tap("Bag label"); seen("Print with Phomemo"); shot("06-label-small")
        tap("50 × 80 mm"); shot("07-label-large"); dev.pressBack()
        down("Sell it"); tap("Sell it"); seen("What's in the sale"); shot("08-sell")
        dev.findObject(By.clazz("android.widget.EditText")).text = "180"; seen("After Mercari")
        down("Send to DiaLister"); shot("09-sell-bottom")
        tap("Send to DiaLister")
        assertTrue("DiaLister didn't open", dev.wait(Until.hasObject(By.pkg("shop.diasplits.lister")), 20000))
        dev.wait(Until.findObject(By.res("com.android.permissioncontroller:id/permission_deny_button")), 4000)?.click()
        seen("Princess Serenity Sailor Moon", 30000); shot("10-dialister")
        assertEquals(Status.SELLING, store.now.costume(moon.id)!!.status)
        down("What I paid $"); seen("201.98"); seen("180.00"); shot("11-dialister-price")
        assertEquals(18000L, store.now.costume(moon.id)!!.askPrice)
        repeat(3) { dev.swipe(dev.displayWidth / 2, dev.displayHeight * 3 / 4, dev.displayWidth / 2, dev.displayHeight / 3, 30); shot("12-dialister-$it") }
    }

    @Test fun b_darkAndForms() {
        dev.executeShellCommand("cmd uimode night yes"); open(); shot("20-dark"); dev.executeShellCommand("cmd uimode night no"); Thread.sleep(1000)
        tap("Purchases"); tap("Red ribbon choker"); seen("What it cost"); shot("21-purchase"); dev.pressBack(); seen("Put on costume")
        tap("Closet"); (dev.wait(Until.findObject(By.desc("Add costume")), 8000) ?: throw AssertionError("No add button")).click(); seen("New costume"); shot("22-new-costume"); dev.pressBack(); seen("Princess Serenity gown")
    }

    @Test fun q_findsACostumeByTyping() {
        store.update { c -> c.copy(costumes = c.costumes + (1..60).map { Costume(id = "d%07d-0000-4000-8000-000000000004".format(it), name = "Outfit $it", character = "Someone $it", series = "Series $it") }) }
        open(); tap("Purchases"); tap("Put on costume"); seen("Which costume is this for?"); shot("23-picker")
        val box = dev.wait(Until.findObject(By.clazz("android.widget.EditText")), 8000) ?: throw AssertionError("No search box")
        box.click(); dev.waitForIdle(); box.text = "miku quint"; seen("Nakano Miku school uniform")
        assertTrue("Others should be hidden", dev.wait(Until.gone(By.textContains("Outfit 1")), 5000)); shot("24-picker-typed")
        tap("Nakano Miku school uniform"); Thread.sleep(800)
        assertEquals("c0000000-0000-4000-8000-000000000003", store.now.purchases.first { it.id == "p7" }.costumeId)
    }

    @Test fun c_labelsScan() {
        val names = listOf(moon, moon.copy(name = "月野うさぎ セーラームーン 変身コスチューム 豪華版セット", character = "セーラームーン"), moon.copy(name = "A very long costume name that keeps going well past what fits on one small label at all", series = "Some extremely long series title: the second season", location = "Bedroom closet, top rail, bag 12"), moon.copy(name = "X", character = "", series = "", size = "", location = ""))
        for ((n, c) in names.withIndex()) for (s in Labels.Size.values()) {
            val b = Labels.draw(c, store.now.pieces(moon.id), s)
            val px = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
            val t = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(b.width, b.height, px)))).text
            assertEquals(moon.id, Labels.find(store.now, t)!!.id)
            assertFalse(t.contains('\uFFFD'))
            // Contact sheet for looking at, since /data/data isn't readable from the shell.
            sheet.drawBitmap(b, if (s == Labels.Size.SMALL) 10f else 350f, 10f + n * 660, null)
        }
        val f = Media.addImage(store, ByteArrayOutputStream().also { sheetBmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray())!!
        keep(store.file(f), "sheet.jpg")
        keep(Handoff.costCard(ctx, moon.name, Resale.costLines(store.now, store.now.pieces(moon.id)), "Bought Feb 3, 2026 to Mar 1, 2026"), "card.jpg")
    }
    private val sheetBmp = Bitmap.createBitmap(770, 2660, Bitmap.Config.ARGB_8888); private val sheet = Canvas(sheetBmp).apply { drawColor(Color.GRAY) }

    private fun keep(f: File, name: String) = f.inputStream().use { i ->
        val v = android.content.ContentValues().apply { put("_display_name", name); put("mime_type", "image/jpeg"); put("relative_path", "Pictures") }
        ctx.contentResolver.openOutputStream(ctx.contentResolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v)!!)!!.use { i.copyTo(it) }
    }

    private fun chart(): ByteArray {
        val b = Bitmap.createBitmap(800, 420, Bitmap.Config.ARGB_8888); val g = Canvas(b); g.drawColor(Color.WHITE)
        val p = Paint(1).apply { textSize = 34f; color = Color.BLACK }
        listOf("Size Chart (cm)", "SIZE   LENGTH   BUST   WAIST", "S   44   90-94   72-76", "M   45   94-98   76-80", "L   46   98-102   80-84").forEachIndexed { i, t -> g.drawText(t, 40f, 70f + i * 75, p) }
        return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    /** A pretend listing: a tall blue part, the chart, then a tall red part. */
    @Test fun h_sizeChartFromListing() {
        val png = chart()
        val page = """<html><head><meta name=viewport content="width=device-width"></head><body style="margin:0"><div style="height:3000px;background:#0000ff"></div><img src="/icon.png" width=20><img src="/chart.png" style="width:100%"><div style="height:3000px;background:#ff0000"></div></body></html>""".toByteArray()
        val server = java.net.ServerSocket(0, 20, java.net.InetAddress.getByName("127.0.0.1"))
        Thread { while (!server.isClosed) runCatching { server.accept().use { s ->
            val line = s.getInputStream().bufferedReader().readLine().orEmpty(); val pic = "chart.png" in line; val body = if (pic) png else if (" / " in line) page else ByteArray(0)
            s.getOutputStream().apply { write("HTTP/1.1 200 OK\r\nContent-Type: ${if (pic) "image/png" else "text/html"}\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(body); flush() }
        } } }.start()
        store.update { it.put(it.purchase("p7")!!.copy(url = "http://127.0.0.1:${server.localPort}/")) }
        open(); tap("Purchases"); tap("Red ribbon choker"); seen("What it cost"); down("Get it from the listing"); tap("Get it from the listing")
        seen("Pick the chart"); Thread.sleep(3000); tap("Pick the chart"); seen("Which one is the size chart"); shot("40-pick-chart")
        (dev.wait(Until.findObject(By.desc("Listing picture 1")), 8000) ?: throw AssertionError("No picture offered")).click()
        seen("Save"); shot("41-chart-saved")
        down("Get it from the listing"); tap("Get it from the listing"); seen("Snap the screen"); Thread.sleep(2000)
        repeat(14) { dev.swipe(dev.displayWidth / 2, dev.displayHeight * 6 / 10, dev.displayWidth / 2, dev.displayHeight * 2 / 10, 15) }; Thread.sleep(1500); shot("42-listing-bottom")
        tap("Snap the screen"); seen("Get it from the listing"); tap("Save")
        for (i in 1..20) { if (store.now.purchase("p7")!!.charts.size == 2) break; Thread.sleep(250) }
        val got = store.now.purchase("p7")!!.charts
        assertEquals(2, got.size)
        val picked = BitmapFactory.decodeFile(store.file(got[0]).path); assertEquals(800 to 420, picked.width to picked.height)
        val snap = BitmapFactory.decodeFile(store.file(got[1]).path); val c = snap.getPixel(snap.width / 2, snap.height / 2)
        assertTrue("Snap shows ${Integer.toHexString(c)}, not the red part on screen", Color.red(c) > 200 && Color.blue(c) < 60)
        // A listing that never fills in says so, and offers the browser.
        store.update { it.put(it.purchase("p7")!!.copy(url = "http://127.0.0.1:${server.localPort}/blank")) }
        open(); tap("Purchases"); tap("Red ribbon choker"); seen("What it cost"); down("Get it from the listing"); tap("Get it from the listing")
        seen("showing here", 25000); seen("Open in my browser"); shot("43-listing-blank")
        server.close()
    }

    @Test fun i_updates() {
        assertNull(Updater.check(ctx, 9999))
        val u = Updater.check(ctx, 1)!!; assertTrue(u.code >= 2); assertTrue(u.url.contains("CesaillesCloset"))
        assertEquals(u, Updater.viaList(1)) // both ways of looking agree
        assertTrue(runCatching { Updater.download(ctx, u.copy(url = u.url.substringBefore("/releases/") + "/releases/download/v153/DiaLister.apk")) {} }.exceptionOrNull() is AppError)
        dev.executeShellCommand("appops set ${ctx.packageName} REQUEST_INSTALL_PACKAGES allow")
        Updater.pretend = 1
        try {
            open(); seen("is ready", 20000); shot("50-update-ready")
            tap("Update"); seen("update this app", 60000); shot("51-android-update"); dev.pressBack()
        } finally { Updater.pretend = null }
    }

    /** A pretend Gemini names the series; the app asks, and the answers become a costume. */
    @Test fun j_findsCosplays() {
        val server = java.net.ServerSocket(0, 20, java.net.InetAddress.getByName("127.0.0.1"))
        Thread { while (!server.isClosed) runCatching { server.accept().use { s ->
            val r = s.getInputStream().bufferedReader(); var len = 0
            while (true) { val l = r.readLine(); if (l.isNullOrEmpty()) break; if (l.startsWith("Content-Length:", true)) len = l.substringAfter(":").trim().toInt() }
            val sent = StringBuilder(); while (sent.toString().toByteArray().size < len) sent.append(r.read().toChar())
            val text = if ("main characters of the series" in sent) """{"cast":["Fern","Frieren"]}"""
                else """{"items":[{"n":1,"cosplay":true,"series":"Lucky Star","character":"","cast":["Konata Izumi","Kagami Hiiragi","Tsukasa Hiiragi"]},{"n":2,"cosplay":true,"series":"Lucky Star","character":"","cast":[]},{"n":3,"cosplay":false}]}"""
            val out = org.json.JSONObject().put("candidates", org.json.JSONArray().put(org.json.JSONObject().put("content", org.json.JSONObject().put("parts", org.json.JSONArray().put(org.json.JSONObject().put("text", text)))))).toString().toByteArray()
            s.getOutputStream().apply { write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${out.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(out); flush() }
        } } }.start()
        val d = Orders.date("2026-12-24")
        store.update { c -> c.copy(purchases = listOf(
            Purchase("s1", name = "Lucky Star school uniform", kind = Kind.OUTFIT, store = "AliExpress", date = d, price = 2899, size = "M", photos = listOf(photo(Color.rgb(250, 225, 230), Color.rgb(170, 40, 60)))),
            Purchase("s2", name = "Long blue wig, 100 cm", kind = Kind.WIG, store = "AliExpress", date = d - 1, price = 1650),
            Purchase("s3", name = "USB cable", store = "AliExpress", date = d - 2, price = 300))) }
        store.setSecret(Keys.GEMINI, "test"); Gemini.base = "http://127.0.0.1:${server.localPort}"
        try {
            open(); tap("Purchases"); tap("Find cosplays I bought"); seen("Is this a Lucky Star cosplay?", 30000); seen("Long blue wig"); shot("60-ask")
            tap("Kagami Hiiragi"); down("Yes, make a new costume"); shot("61-ask-answered"); tap("Yes, make a new costume")
            seen("Sorted: Kagami Hiiragi"); shot("62-ask-done"); tap("Done")
            val made = store.now.costumes.first { it.character == "Kagami Hiiragi" }; assertEquals("Lucky Star", made.series); assertEquals("M", made.size)
            assertEquals(setOf("s1", "s2"), store.now.pieces(made.id).map { it.id }.toSet()); assertEquals(Look.OTHER, store.now.purchase("s3")!!.look)
            tap("Closet"); seen("Kagami Hiiragi"); shot("63-new-in-closet")
            // Another find: the home screen says so, and it can wait.
            store.update { it.put(Purchase("s4", name = "Mage robe", kind = Kind.OUTFIT, date = d, price = 5000, look = Look.COSPLAY)) }
            seen("I sniffed out a cosplay"); shot("64-ask-card"); tap("Take a look"); seen("Is this for a cosplay?"); down("Ask me later"); tap("Ask me later"); seen("Nothing left to ask about")
            assertEquals("", store.now.purchase("s4")!!.costumeId)
        } finally { Gemini.base = "https://generativelanguage.googleapis.com"; store.setSecret(Keys.GEMINI, ""); server.close() }
    }

    /** A whole scan: 3 orders among 130 emails, and one cosplay from another shop. */
    @Test fun o_scansAWholeMailbox() {
        val ali = "transaction@notice.aliexpress.com"
        fun order(name: String, sku: String, total: String) = """<table style="color: red"><tr><td class="EDM-ORDER-LOGISTICS-product-name" style="a"><div><span>$name</span></div></td></tr><tr><td class="EDM-ORDER-LOGISTICS-sku">$sku</td><td class="EDM-ORDER-LOGISTICS-sku EDM-ORDER-LOGISTICS-number">x1</td></tr><tr><td class="EDM-ORDER-LOGISTICS-price">$total</td></tr></table>"""
        fun no(n: Int) = "820000000000000$n"
        val mails = listOf(
            FakeImap.Mail("Order ${no(1)}: order confirmed", ali, order("Lucky Star Cosplay Uniform Kona...", "Red, M", "$45.10")), FakeImap.Mail("Order ${no(1)}: order shipped", ali, order("Lucky Star Cosplay Uniform Kona...", "Red, M", "$45.10")),
            FakeImap.Mail("Order ${no(2)}: order confirmed", ali, order("USB cable 2m", "Black", "$3.00")), FakeImap.Mail("Order ${no(3)}: order shipped", ali, order("Long blue wig", "100cm", "$16.50")), FakeImap.Mail("Order ${no(2)}: cancelled", ali, "x"),
            FakeImap.Mail("Payment success for your order", "service@superbuy.com", "<p>Parcel PN1 paid</p>"), FakeImap.Mail("Get US \$1.00 off your order", ali, "ad"), FakeImap.Mail("Order the new sofa now", "ads@etsy.com", "ad")) +
            (1..122).map { FakeImap.Mail(if (it % 3 == 0) "Package UUSC00000000000$it: left the departure region" else "Order ${no(1 + it % 3)}: delivery update", ali, "x") }
        val box = FakeImap(mails); val asked = java.util.Collections.synchronizedList(mutableListOf<String>())
        val ai = java.net.ServerSocket(0, 20, java.net.InetAddress.getByName("127.0.0.1"))
        Thread { while (!ai.isClosed) runCatching { ai.accept().use { s ->
            val i = s.getInputStream(); val head = StringBuilder(); while (!head.endsWith("\r\n\r\n")) head.append(i.read().toChar())
            var len = Regex("Content-Length: (\\d+)", RegexOption.IGNORE_CASE).find(head)!!.groupValues[1].toInt(); val b = ByteArrayOutputStream(); while (len-- > 0) b.write(i.read()); val sent = b.toString("UTF-8")
            val text = when {
                "Pick the ones to open" in sent -> { asked += "pick"; val n = Regex("(\\d+)\\. \\[superbuy").find(sent)!!.groupValues[1]; """{"open":[$n]}""" }
                "You read shopping orders" in sent -> { asked += "read"; """{"orders":[{"store":"Superbuy","order_no":"PN1","date":"2026-12-02","currency":"CNY","status":"shipped","total":70,"shipping":70,"items":[]}]}""" }
                else -> { asked += "sort"; val l = JSONArrayOf(sent); """{"items":[${l.joinToString(",") { (n, name) -> if ("cable" in name) "{\"n\":$n,\"cosplay\":false}" else "{\"n\":$n,\"cosplay\":true,\"series\":\"Lucky Star\",\"character\":\"Konata Izumi\",\"cast\":[\"Konata Izumi\"],\"title\":\"Lucky Star school uniform\"}" }}]}""" }
            }
            val out = org.json.JSONObject().put("candidates", org.json.JSONArray().put(org.json.JSONObject().put("content", org.json.JSONObject().put("parts", org.json.JSONArray().put(org.json.JSONObject().put("text", text)))))).toString().toByteArray()
            s.getOutputStream().apply { write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${out.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(out); flush() }
        } } }.start()
        store.update { it.copy(purchases = emptyList(), dismissed = emptyList()) }; store.setStr(Keys.MAIL_SEEN, "")
        store.setStr(Keys.GMAIL, "someone@example.com"); store.setSecret(Keys.GMAIL_PW, "x"); store.setSecret(Keys.GEMINI, "test"); Gemini.base = "http://127.0.0.1:${ai.localPort}"; Mail.pretend = box.port; ActivityLog.clear()
        try {
            open(); tap("Purchases"); tap("Find cosplays I bought"); seen("Is this a Lucky Star cosplay?", 60000); shot("90-after-scan")
            assertEquals(listOf("Order ${no(1)}: order confirmed", "Order ${no(2)}: order confirmed", "Order ${no(3)}: order shipped", "Payment success for your order"), box.opened.toList().distinct().sorted())
            val p = store.now.purchases.associateBy { it.orderNo }; assertEquals(4, p.size); assertEquals(4, store.now.purchases.size)
            assertEquals(4510L, p[no(1)]!!.total); assertEquals("Lucky Star school uniform", p[no(1)]!!.name); assertEquals(Stage.SHIPPED, p[no(1)]!!.stage); assertEquals(Stage.REFUNDED, p[no(2)]!!.stage)
            assertEquals(listOf("pick", "read", "sort"), asked.toList()); assertEquals(1, Cosplays.asks(store.now).size)
            dev.pressBack(); seen("4 purchases"); shot("91-scan-note"); val before = box.opened.size
            tap("Find cosplays I bought"); seen("Is this a Lucky Star cosplay?", 30000); dev.pressBack(); seen("No new order emails"); assertEquals(before, box.opened.size)
        } finally { Mail.pretend = null; Gemini.base = "https://generativelanguage.googleapis.com"; store.setStr(Keys.GMAIL, ""); store.setSecret(Keys.GMAIL_PW, ""); store.setSecret(Keys.GEMINI, ""); box.close(); ai.close() }
    }
    /** Number and name of each item in the question sent to Gemini. */
    private fun JSONArrayOf(sent: String) = org.json.JSONObject(sent).getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(0).getString("text").substringAfter("ITEMS:").trim().let { org.json.JSONArray(it) }.objects().map { it.getInt("n") to it.getString("name") }

    @Test fun n_waitsForGemini() {
        assertEquals(35L, Gemini.pauseFor(429, """{"error":{"details":[{"retryDelay": "34.07s"}]}}""")); assertNull(Gemini.pauseFor(429, """{"quotaId":"GenerateRequestsPerDayPerProjectPerModel-FreeTier","retryDelay":"20s"}"""))
        assertEquals(8L, Gemini.pauseFor(503, "")); assertEquals(20L, Gemini.pauseFor(429, "")); assertNull(Gemini.pauseFor(404, "")); assertNull(Gemini.pauseFor(429, """"retryDelay": "2970.9s"""")) 
    }

    @Test fun m_aliExpressEmail() {
        val png = ByteArrayOutputStream().also { Bitmap.createBitmap(220, 220, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.MAGENTA) }.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val server = java.net.ServerSocket(0, 20, java.net.InetAddress.getByName("127.0.0.1"))
        Thread { while (!server.isClosed) runCatching { server.accept().use { s ->
            s.getInputStream().bufferedReader().let { r -> while (!r.readLine().isNullOrEmpty()) {} }
            s.getOutputStream().apply { write("HTTP/1.1 200 OK\r\nContent-Type: image/png\r\nContent-Length: ${png.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(png); flush() }
        } } }.start()
        fun letter(what: String) = Mailbox.Letter(what, "Order 8200000000000001: $what", java.util.Date(Orders.date("2026-12-28")), "AliExpress <transaction@notice.aliexpress.com>",
            """<img src="http://127.0.0.1:${server.localPort}/i.png"><td class="EDM-ORDER-LOGISTICS-product-name" style="a"><div><span>Lucky Star Cosplay Costume Kona...</span></div></td><td class="EDM-ORDER-LOGISTICS-sku">Red, M</td><td class="EDM-ORDER-LOGISTICS-sku EDM-ORDER-LOGISTICS-number">x1</td><table><tr><td class="EDM-ORDER-LOGISTICS-price-text">Order total</td></tr><tr><td class="EDM-ORDER-LOGISTICS-price">$45.10</td></tr><tr><td>Ship to</td></tr><tr><td>1 Main St</td></tr></table>""", "")
        for (w in listOf("order confirmed", "order shipped")) letter(w).let { Mail.keep(store, it, AliExpress.read(it.subject, it.html, it.received!!.time)!!) }
        server.close()
        val p = store.now.purchases.single { it.orderNo == "8200000000000001" }
        assertEquals(4510L, p.total); assertEquals(Stage.SHIPPED, p.stage); assertEquals("M", p.size); assertEquals(1, p.photos.size); assertTrue(Media.small(store.file(p.photos[0]))!!.size > 100)
        val text = store.file(p.receipts.single()).readText(); assertTrue(text, "45.10" in text && "Main St" !in text)
        open(); tap("Purchases"); seen("Lucky Star Cosplay Costume"); shot("83-from-email")
    }

    @Test fun l_activityLog() {
        store.setStr(Keys.GMAIL, "someone@example.com"); store.setSecret(Keys.GMAIL_PW, "not a real one"); store.setSecret(Keys.GEMINI, "test"); ActivityLog.clear()
        try {
            open(); tap("Purchases"); tap("Find cosplays I bought"); shot("80-scanning"); seen("Gmail didn't accept the sign-in", 90000); shot("81-scan-problem")
            dev.findObject(By.desc("Settings")).click(); seen("Backup"); down("If something goes wrong"); down("Exchange rates are"); tap("Activity log"); seen("Checking order emails"); tap("Problems"); seen("Gmail didn't accept"); shot("82-log")
            assertTrue(ActivityLog.entries.value.none { "not a real one" in it.text || "someone@" in it.text })
        } finally { store.setStr(Keys.GMAIL, ""); store.setSecret(Keys.GMAIL_PW, ""); store.setSecret(Keys.GEMINI, "") }
    }

    /** The shop page's own process dies: the app has to stay open. */
    @Test fun k_shopPageDies() {
        fun find(v: android.view.View): WebView? = v as? WebView ?: (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        open(); tap("Shops"); tap("Etsy"); seen("Read orders"); Thread.sleep(2000)
        ins.runOnMainSync {
            val a = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).first()
            find(a.window.decorView)!!.loadUrl("chrome://crash")
        }
        seen("opened again", 20000); shot("70-page-reopened")
        dev.findObject(By.desc("Close shop")).click(); seen("Order pages")
    }

    @Test fun p_loadsACostumeList() {
        val png = Bitmap.createBitmap(300, 400, Bitmap.Config.ARGB_8888).run { eraseColor(Color.rgb(250, 160, 190)); ByteArrayOutputStream().also { compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray() }
        // A tiny picture shop: the full size works for one picture, only the small copy for the other, and one is gone.
        val asked = java.util.Collections.synchronizedList(mutableListOf<String>()); val at = "https://pics.example"; val real = Http.client
        Http.client = real.newBuilder().addInterceptor { chain ->
            val path = chain.request().url.encodedPath; asked += path
            val ok = path == "/a.jpg" || path == "/products/glasses" || path.startsWith("/b.jpg_")
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1).code(if (ok) 200 else 404).message("-").body(okhttp3.ResponseBody.create(null, if (path == "/products/glasses") """<meta property="og:image" content="//pics.example/a.jpg">""".toByteArray() else if (ok) png else ByteArray(0))).build()
        }.build()
        fun piece(id: String, name: String, img: String) = """{"id":"$id","name":"$name","kind":"OUTFIT","stage":"ARRIVED","store":"AliExpress","currency":"USD","price":5236,"look":"COSPLAY","size":"XL","measures":"Bust: 99-102 cm","images":["$img"]${if (id == "q1") ""","chartImages":["$at/a.jpg"]""" else ""}}"""
        val text = """{"costumes":[{"id":"d0000000-0000-4000-8000-00000000000a","name":"Miyuki Takara","character":"Miyuki Takara","series":"Lucky Star","status":"READY","pieces":[${piece("q1", "Lucky Star uniform", "$at/a.jpg_220x220.jpg")},${piece("q2", "Pink wavy wig", "$at/b.jpg_220x220.jpg")},${piece("q3", "Glasses", "$at/gone.jpg")},${piece("q5", "Shoes", "page:$at/products/glasses")},${piece("q4", "Socks", "data:image/png;base64," + android.util.Base64.encodeToString(png, android.util.Base64.NO_WRAP))}],"mine":["$at/a.jpg?1","data:image/png;base64,${android.util.Base64.encodeToString(png, android.util.Base64.NO_WRAP)}"]}]}"""
        val said = Importer.list(store, text.dropLast(1) + ""","mascots":["data:image/png;base64,${android.util.Base64.encodeToString(png, android.util.Base64.NO_WRAP)}"]}""")
        assertEquals(1, store.mascots.value.size)
        assertTrue(said, said.startsWith("Added 1 costume and 5 pieces, with 4 pictures.") && said.contains("1 picture didn't load") && said.contains("Added 2 of your own photos."))
        assertEquals(2, store.now.costume("d0000000-0000-4000-8000-00000000000a")!!.photos.also { l -> assertTrue(l.all { store.file(it).length() > 0 }) }.size)
        for (q in listOf("q1", "q2", "q4", "q5")) assertEquals(q, 1, store.now.purchase(q)!!.photos.size)
        assertTrue("$asked", asked.containsAll(listOf("/a.jpg", "/b.jpg", "/b.jpg_220x220.jpg"))); assertFalse(asked.contains("/a.jpg_220x220.jpg"))
        assertEquals(1, store.now.purchase("q1")!!.charts.size); assertTrue(said, said.contains("Added 1 size chart."))
        store.update { it.put(it.purchase("q2")!!.copy(size = "", measures = "")) }; assertTrue(Importer.list(store, text).contains("Filled in measurements for 1 piece.")); assertEquals("Bust: 99-102 cm", store.now.purchase("q2")!!.measures)
        val before = store.now; assertTrue(Importer.list(store, text).startsWith("Added 0 costumes and 0 pieces, with 0 pictures. 5 already here.")); assertEquals(before, store.now); Http.client = real
        open(); down("Miyuki"); shot("36-list-loaded"); tap("Miyuki Takara"); seen("Lucky Star"); down("Pink wavy wig"); shot("37-list-costume")
        open(); dev.wait(Until.findObject(By.desc("Settings")), 5000).click(); down("Load a costume list"); down("Pick mascot pictures"); shot("38-list-settings")
        down("Use Cesaille"); tap("Use Cesaille"); assertTrue(dev.wait(Until.gone(By.text("Use Cesaille")), 5000)); assertTrue(store.mascots.value.isEmpty())
    }

    @Test fun g_emptyCloset() {
        store.update { Closet() }
        ctx.startActivity(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        seen("Your closet is ready"); shot("30-empty"); tap("Purchases"); seen("Nothing fetched yet")
    }

    @Test fun d_backupRoundTrip() {
        val before = store.now; val z = File(ctx.cacheDir, "b.zip")
        Backup.write(store, Uri.fromFile(z)); before.files.forEach { store.file(it).delete() }; store.update { Closet() }
        Backup.restore(store, Uri.fromFile(z)); assertEquals(before, store.now); assertTrue(before.files.all { store.file(it).length() > 0 })
        z.writeText("nope"); assertTrue(runCatching { Backup.restore(store, Uri.fromFile(z)) }.isFailure); assertEquals(before, store.now)
    }

    @Test fun e_readsAShopPage() {
        val html = """<body><script>var hidden='no'</script><div>Order ID: 81234<br>Mar 4, 2026</div><a href="/item/1.html"><img src="data:image/gif;base64,R0lGODlhAQABAAAAACw=" width=80 height=80><img src="https://pics.example/a.jpg" width=80 height=80>Moon dress</a><p style="display:none">secret</p><span>US ${'$'}45.00</span></body>"""
        val done = CountDownLatch(1); var raw: String? = null
        ins.runOnMainSync { WebView(ctx).apply { layout(0, 0, 800, 1200); settings.javaScriptEnabled = true
            webViewClient = object : WebViewClient() { override fun onPageFinished(v: WebView, u: String) { v.evaluateJavascript(READ_PAGE) { raw = it; done.countDown() } } }
            loadDataWithBaseURL("https://shop.example/orders?token=abc", html, "text/html", "utf-8", null) } }
        assertTrue(done.await(20, TimeUnit.SECONDS))
        val p = parsePage(raw)!!
        assertEquals(listOf("https://shop.example/item/1.html"), p.links); assertEquals(listOf("https://pics.example/a.jpg"), p.images)
        for (t in listOf("81234", "[LINK 1]", "[IMG 1]", "Moon dress", "45.00")) assertTrue(t, p.text.contains(t))
        for (t in listOf("secret", "hidden", "token")) assertFalse(t, p.text.contains(t))
        val m = Mail.mark("""<style>x</style><p>Order&nbsp;5</p><a href="https://s/i?a=1&amp;b=2"><img width=9 src='https://s/p.jpg'>Wig</a>""")
        assertEquals("https://s/i?a=1&b=2", m.links[0]); assertEquals("https://s/p.jpg", m.images[0]); assertTrue(m.text.contains("Order 5")); assertFalse(m.text.contains("x"))
    }

    @Test fun f_exchangeRate() {
        val r = Rates.usd("CNY", Orders.date("2026-02-11")); assertTrue("$r", r in 0.10..0.20)
        assertTrue(runCatching { Gemini.ask(store.also { it.setSecret(Keys.GEMINI, "wrong") }, "hi") }.exceptionOrNull()!!.message!!.contains("key")); store.setSecret(Keys.GEMINI, "")
    }
}
