package shop.diasplits.lister.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.material3.AlertDialog
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import shop.diasplits.lister.K
import shop.diasplits.lister.Learning
import shop.diasplits.lister.Platform
import shop.diasplits.lister.Store
import shop.diasplits.lister.SyncEngine

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(store: Store, onBack: () -> Unit, onLogin: (Platform) -> Unit, onUnityLogin: () -> Unit = {}, onLog: () -> Unit = {}) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var gemini by remember { mutableStateOf(store.str(K.GEMINI_KEY)) }
    var model by remember { mutableStateOf(store.str(K.GEMINI_MODEL, K.DEFAULT_MODEL)) }
    var backupModel by remember { mutableStateOf(store.str(K.GEMINI_BACKUP_MODEL, K.DEFAULT_BACKUPS)) }
    var wixKey by remember { mutableStateOf(store.str(K.WIX_KEY)) }
    var wixSite by remember { mutableStateOf(store.str(K.WIX_SITE)) }
    var stripeKey by remember { mutableStateOf(store.str(K.STRIPE_KEY)) }
    var stripeMsg by remember { mutableStateOf<String?>(null) }
    var stripeBusy by remember { mutableStateOf(false) }
    var updateMsg by remember { mutableStateOf<String?>(null) }
    var dToken by remember { mutableStateOf(store.str(K.DISCORD_TOKEN)) }
    var dGuild by remember { mutableStateOf(store.str(K.DISCORD_GUILD)) }
    var dLive by remember { mutableStateOf(store.bool(K.DISCORD_LIVE, true)) }
    var dOnline by remember { mutableStateOf(store.bool(K.DISCORD_ONLINE, true)) }
    var dRecap by remember { mutableStateOf(store.bool(K.DISCORD_RECAP, true)) }
    var dReport by remember { mutableStateOf(store.bool(K.DISCORD_REPORT, true)) }
    var dWeekly by remember { mutableStateOf(store.bool(K.DISCORD_WEEKLY, true)) }
    var dMsg by remember { mutableStateOf<String?>(null) }
    var foundUpdate by remember { mutableStateOf<shop.diasplits.lister.Updater.Update?>(null) }
    var reader by remember { mutableStateOf(store.str(K.READER)) }
    var salesTax by remember { mutableStateOf(store.str(K.SALES_TAX)) }
    var ebayId by remember { mutableStateOf(store.str(K.EBAY_ID)) }
    var ebaySecret by remember { mutableStateOf(store.str(K.EBAY_SECRET)) }
    var insights by remember { mutableStateOf(store.bool(K.EBAY_INSIGHTS, false)) }
    var autoDelist by remember { mutableStateOf(store.bool(K.AUTO_DELIST, true)) }
    var smartOff by remember { mutableStateOf(store.bool(K.MERCARI_SMART_OFF, true)) }
    var samples by remember { mutableStateOf(store.samplesText()) }
    var styleNotes by remember { mutableStateOf(store.str(K.STYLE_NOTES)) }
    var msg by remember { mutableStateOf<String?>(null) }
    var syncMsg by remember { mutableStateOf(store.str(K.LAST_SYNC_MSG)) }
    val defaults = remember {
        mutableStateMapOf<Platform, Boolean>().apply { Platform.values().forEach { put(it, store.defaultOn(it)) } }
    }
    val notifPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    var backupAuto by remember { mutableStateOf(store.bool(K.BACKUP_AUTO, true)) }
    var backupMsg by remember { mutableStateOf<String?>(null) }
    var restoreUris by remember { mutableStateOf<List<android.net.Uri>>(emptyList()) }
    val restorePick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> if (uris.isNotEmpty()) restoreUris = uris }
    var boxesText by remember { mutableStateOf(store.str(K.BOXES).ifBlank { shop.diasplits.lister.Shipping.DEFAULT_BOXES }) }
    var staleDays by remember { mutableStateOf(store.str(K.STALE_DAYS).ifBlank { "30" }) }
    var night by remember { mutableStateOf(store.bool(K.NIGHT_MODE, false)) }
    var celebrate by remember { mutableStateOf(store.bool(K.CELEBRATE, true)) }

    fun saveAll() {
        store.setBool(K.BACKUP_AUTO, backupAuto)
        store.setStr(K.BOXES, boxesText.trim())
        store.setStr(K.STALE_DAYS, staleDays.filter { it.isDigit() }.ifBlank { "30" })
        store.setBool(K.CELEBRATE, celebrate)
        store.setStr(K.GEMINI_KEY, gemini.trim())
        store.setStr(K.GEMINI_MODEL, model.trim().ifBlank { K.DEFAULT_MODEL })
        store.setStr(K.GEMINI_BACKUP_MODEL, backupModel.trim())
        // Saving gives every model a fresh try (e.g. after fixing a model name).
        store.setStr(K.GEMINI_USED_UP, "")
        store.setStr(K.GEMINI_THINK_REFUSERS, "")
        store.setStr(K.WIX_KEY, wixKey.trim())
        store.setStr(K.WIX_SITE, wixSite.trim())
        store.setStr(K.STRIPE_KEY, stripeKey.trim())
        if (dGuild.trim() != store.str(K.DISCORD_GUILD)) { store.setStr(K.DISCORD_GENERAL, ""); store.setStr(K.DISCORD_SHOWS_CAT, "") }
        store.setStr(K.DISCORD_TOKEN, dToken.trim())
        store.setStr(K.DISCORD_GUILD, dGuild.trim())
        store.setBool(K.DISCORD_LIVE, dLive); store.setBool(K.DISCORD_ONLINE, dOnline)
        store.setBool(K.DISCORD_RECAP, dRecap); store.setBool(K.DISCORD_REPORT, dReport); store.setBool(K.DISCORD_WEEKLY, dWeekly)
        store.setStr(K.READER, reader.trim())
        store.setStr(K.SALES_TAX, salesTax.trim())
        store.setStr(K.EBAY_ID, ebayId.trim())
        store.setStr(K.EBAY_SECRET, ebaySecret.trim())
        store.setBool(K.EBAY_INSIGHTS, insights)
        store.setBool(K.AUTO_DELIST, autoDelist)
        store.setBool(K.MERCARI_SMART_OFF, smartOff)
        defaults.forEach { (p, v) -> store.setBool(K.default(p), v) }
        if (samples.trim() != store.samplesText().trim()) {
            store.replaceSamples(samples.split(Regex("\\n\\s*---+\\s*\\n")).filter { it.isNotBlank() })
            scope.launch {
                val r = withContext(Dispatchers.IO) { runCatching { Learning.maybeRefreshNotes(ctx, force = true) } }
                styleNotes = store.str(K.STYLE_NOTES)
                if (r.isFailure) msg = "Saved. Couldn't learn style yet: ${r.exceptionOrNull()?.message}"
            }
        }
        msg = "Saved."
    }

    Scaffold(
        containerColor = androidx.compose.ui.graphics.Color.Transparent,
        topBar = {
            TopAppBar(
                colors = diaBarColors(),
                title = { Text("Settings") },
                navigationIcon = { IconButton(onClick = { saveAll(); onBack() }) { Icon(Icons.Filled.ArrowBack, "Back") } },
                actions = { TextButton(onClick = { saveAll() }) { Text("Save") } },
            )
        },
    ) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            msg?.let { Text(it, color = MaterialTheme.colorScheme.primary) }

            Section("Marketplace logins")
            Text(
                "Log in once inside the app. It keeps you signed in on this phone to post, check for sales and delist.",
                style = MaterialTheme.typography.bodySmall,
            )
            Platform.values().filter { it.isMarketplace }.forEach { p ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(p.label, fontWeight = FontWeight.SemiBold)
                        Text(
                            if (store.bool(K.connected(p), false)) "Logged in" else "Not logged in yet",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    OutlinedButton(onClick = { saveAll(); onLogin(p) }) { Text("Log in") }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("UNiTY B2B (wholesale)", fontWeight = FontWeight.SemiBold)
                    Text(
                        if (store.bool(K.UNITY_CONNECTED, false)) "Logged in · tracks your orders in On the way" else "Not logged in yet",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                OutlinedButton(onClick = { saveAll(); onUnityLogin() }) { Text("Log in") }
            }

            Section("UNiTY invoice emails (Gmail)")
            run {
                var gAddr by remember { mutableStateOf(shop.diasplits.lister.InvoiceMail.address(store)) }
                var gPass by remember { mutableStateOf(store.str(shop.diasplits.lister.InvoiceMail.K_PASSWORD)) }
                var gMsg by remember { mutableStateOf<String?>(null) }
                var gBusy by remember { mutableStateOf(false) }
                Text(
                    "Reads UNiTY invoice emails on its own a few times a day and fills in what each item cost you (shipping split evenly, tariff by price). " +
                        "Uses a Gmail app password, read-only, kept on this phone and never backed up. " +
                        "Make one at myaccount.google.com → Security → 2-Step Verification → App passwords.",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(gAddr, { gAddr = it.trim() }, label = { Text("Gmail address") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Secret("Gmail app password (16 letters)", gPass) { gPass = it }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(enabled = !gBusy, onClick = {
                        store.setStr(shop.diasplits.lister.InvoiceMail.K_ADDRESS, gAddr)
                        store.setStr(shop.diasplits.lister.InvoiceMail.K_PASSWORD, gPass.trim())
                        gBusy = true; gMsg = "Checking Gmail…"
                        scope.launch {
                            gMsg = withContext(Dispatchers.IO) { runCatching { shop.diasplits.lister.InvoiceMail.check(ctx) }.getOrElse { it.message } }
                            gBusy = false
                        }
                    }) { Text("Save & check now") }
                    TextButton(enabled = !gBusy && gPass.isNotBlank(), onClick = {
                        gBusy = true; gMsg = "Reading the last year of invoices…"
                        scope.launch {
                            gMsg = withContext(Dispatchers.IO) { runCatching { shop.diasplits.lister.InvoiceMail.check(ctx, days = 400) }.getOrElse { it.message } }
                            gBusy = false
                        }
                    }) { Text("Read older ones") }
                }
                Text("Second Gmail (where your Vinted emails go) — used to show who each Vinted sale ships to.", style = MaterialTheme.typography.bodySmall)
                var g2Addr by remember { mutableStateOf(store.str(shop.diasplits.lister.InvoiceMail.K_ADDRESS2)) }
                var g2Pass by remember { mutableStateOf(store.str(shop.diasplits.lister.InvoiceMail.K_PASSWORD2)) }
                OutlinedTextField(g2Addr, { g2Addr = it.trim() }, label = { Text("Second Gmail address") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Secret("App password for that Gmail", g2Pass) { g2Pass = it }
                OutlinedButton(enabled = !gBusy, onClick = {
                    store.setStr(shop.diasplits.lister.InvoiceMail.K_ADDRESS2, g2Addr)
                    store.setStr(shop.diasplits.lister.InvoiceMail.K_PASSWORD2, g2Pass.trim())
                    gBusy = true; gMsg = "Checking sale emails…"
                    scope.launch {
                        gMsg = withContext(Dispatchers.IO) {
                            runCatching { "Matched ${shop.diasplits.lister.InvoiceMail.matchSaleEmails(ctx)} sale email(s) to To ship." }.getOrElse { it.message }
                        }
                        gBusy = false
                    }
                }) { Text("Save & match sale emails") }
                gMsg?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
            }

            Section("Your website (Wix)")
            Secret("Wix API key", wixKey) { wixKey = it }
            OutlinedTextField(wixSite, { wixSite = it }, label = { Text("Wix site ID") }, singleLine = true, modifier = Modifier.fillMaxWidth())

            Section("In-person sales (Stripe)")
            Text(
                "Copies your products into your Stripe catalog so they show up in your POS app (Payment for Stripe). " +
                    "New items you post are added too, and sold-out items are hidden there.",
                style = MaterialTheme.typography.bodySmall,
            )
            Secret("Stripe restricted key (rk_live_…)", stripeKey) { stripeKey = it }
            Button(
                onClick = {
                    saveAll()
                    if (stripeKey.isBlank()) { stripeMsg = "Add your Stripe key first."; return@Button }
                    if (wixKey.isBlank() || wixSite.isBlank()) { stripeMsg = "Add your Wix key and site ID first."; return@Button }
                    stripeBusy = true
                    stripeMsg = "Reading your shop…"
                    scope.launch {
                        stripeMsg = withContext(Dispatchers.IO) {
                            try {
                                shop.diasplits.lister.StripeSync.copyWholeShop(store) { i, n ->
                                    scope.launch(Dispatchers.Main) { stripeMsg = "Copying $i of $n…" }
                                }
                            } catch (e: Exception) { "Couldn't copy: ${e.message}" }
                        }
                        stripeBusy = false
                    }
                },
                enabled = !stripeBusy,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Copy my Wix shop to Stripe") }
            stripeMsg?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
            OutlinedButton(
                onClick = {
                    saveAll()
                    stripeBusy = true
                    scope.launch {
                        stripeMsg = withContext(Dispatchers.IO) {
                            try { shop.diasplits.lister.StripeSync.describeLatest(store) } catch (e: Exception) { "Couldn't check: ${e.message}" }
                        }
                        stripeBusy = false
                    }
                },
                enabled = !stripeBusy,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Check my last in-person sale") }

            Section("Market checkout (card reader)")
            Text(
                "Tap the cart on the home screen to scan items and charge them on your card reader. Stock updates everywhere when it's paid.",
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedTextField(reader, { reader = it }, label = { Text("Reader serial number or name") },
                placeholder = { Text("e.g. WSC513142080908 or Main Reader") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(salesTax, { v -> salesTax = v.filter { it.isDigit() || it == '.' } },
                label = { Text("Sales tax % added at checkout (0 for none)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedButton(
                onClick = {
                    saveAll()
                    stripeBusy = true
                    scope.launch {
                        stripeMsg = withContext(Dispatchers.IO) {
                            try {
                                val all = shop.diasplits.lister.StripeTerminal.readers(store)
                                if (all.isEmpty()) "No readers found in your Stripe account."
                                else "Readers: " + all.joinToString("; ") { "${it.label.ifBlank { "(no name)" }} · ${it.serial} · ${if (it.online) "online" else "offline"}" } +
                                    "\nUsing: " + shop.diasplits.lister.StripeTerminal.findReader(store).label
                            } catch (e: Exception) { "Couldn't reach your readers: ${e.message}" }
                        }
                        stripeBusy = false
                    }
                },
                enabled = !stripeBusy, modifier = Modifier.fillMaxWidth(),
            ) { Text("Test reader connection") }

            Section("Barcode labels")
            Text(
                "Each item gets a barcode. Print labels, stick them on, then tap the cart button on the home screen at markets to scan and mark items sold everywhere.",
                style = MaterialTheme.typography.bodySmall,
            )
            listOf(
                shop.diasplits.lister.Barcodes.Kind.BOTH to "Print price tags + barcodes for everything in stock",
                shop.diasplits.lister.Barcodes.Kind.PRICE to "Print price tags only",
                shop.diasplits.lister.Barcodes.Kind.BARCODE to "Print barcodes only",
                shop.diasplits.lister.Barcodes.Kind.MINI to "Print mini tags (keychains)",
            ).forEach { (kind, label) ->
                OutlinedButton(
                    onClick = {
                        val inStock = store.items.value.filter { !it.sold }
                        if (inStock.isEmpty()) msg = "No items in stock to label."
                        else scope.launch {
                            msg = "Preparing labels…"
                            val ready = withContext(Dispatchers.IO) { shop.diasplits.lister.Barcodes.ensureTagNames(store, inStock) }
                            msg = null
                            shop.diasplits.lister.Barcodes.share(ctx, ready, kind)
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(label) }
            }

            Section("Discord")
            Text(
                "Posts to your Discord server: a channel per show with live sales, daily recaps and a show report, " +
                    "plus #dialister for online sales, alerts and packing lists.",
                style = MaterialTheme.typography.bodySmall,
            )
            Secret("Bot token", dToken) { dToken = it }
            OutlinedTextField(dGuild, { v -> dGuild = v.filter { it.isDigit() } }, label = { Text("Server ID") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Toggle("Live sales and sold-out alerts in show channels", dLive) { dLive = it }
            Toggle("Online sales and alerts in #dialister", dOnline) { dOnline = it }
            Toggle("Daily recap after each show day", dRecap) { dRecap = it }
            Toggle("Show report when a show ends", dReport) { dReport = it }
            Toggle("Weekly summary every Friday", dWeekly) { dWeekly = it }
            OutlinedButton(
                onClick = {
                    saveAll()
                    dMsg = "Connecting…"
                    scope.launch {
                        dMsg = withContext(Dispatchers.IO) {
                            try {
                                val ch = shop.diasplits.lister.Discord.generalChannel(store)
                                shop.diasplits.lister.Discord.post(store, ch, "👋 DiaLister is connected! Online sales and alerts will show up here.")
                                "Connected ✓ Check #dialister in your server."
                            } catch (e: Exception) { "Couldn't connect: ${e.message}" }
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Connect & test") }
            dMsg?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }

            Section("Backups")
            Text(
                if (shop.diasplits.lister.Discord.configured(store))
                    "Backs up your listings, photos, shows and sales to a #dialister-backups channel in your Discord. API keys are never included." +
                        shop.diasplits.lister.Backup.lastBackup(store).takeIf { it > 0 }?.let { "\nLast backup: ${java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(it))}" }.orEmpty()
                else "Connect Discord above to turn on backups.",
                style = MaterialTheme.typography.bodySmall,
            )
            Toggle("Back up automatically every week", backupAuto) { backupAuto = it }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        saveAll(); backupMsg = "Backing up…"
                        scope.launch {
                            backupMsg = withContext(Dispatchers.IO) {
                                runCatching { shop.diasplits.lister.Backup.run(ctx, full = false) }.getOrElse { "Backup failed: ${it.message}" }
                            }
                        }
                    },
                    enabled = shop.diasplits.lister.Discord.configured(store), modifier = Modifier.weight(1f),
                ) { Text("Back up now") }
                OutlinedButton(
                    onClick = {
                        saveAll(); backupMsg = "Backing up everything…"
                        scope.launch {
                            backupMsg = withContext(Dispatchers.IO) {
                                runCatching { shop.diasplits.lister.Backup.run(ctx, full = true) }.getOrElse { "Backup failed: ${it.message}" }
                            }
                        }
                    },
                    enabled = shop.diasplits.lister.Discord.configured(store), modifier = Modifier.weight(1f),
                ) { Text("Full backup") }
            }
            OutlinedButton(onClick = { restorePick.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) }, modifier = Modifier.fillMaxWidth()) {
                Text("Restore from backup files…")
            }
            backupMsg?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
            if (restoreUris.isNotEmpty()) AlertDialog(
                onDismissRequest = { restoreUris = emptyList() },
                title = { Text("Restore ${restoreUris.size} file(s)?") },
                text = { Text("This replaces the listings, shows and sales on this phone with the ones in the backup, then restarts the app. You'll need to paste your API keys again afterwards.") },
                confirmButton = {
                    TextButton(onClick = {
                        val picked = restoreUris; restoreUris = emptyList(); backupMsg = "Restoring…"
                        scope.launch {
                            val r = withContext(Dispatchers.IO) { runCatching { shop.diasplits.lister.Backup.restore(ctx, picked) } }
                            r.onSuccess { backupMsg = "$it Restarting…"; kotlinx.coroutines.delay(1500); shop.diasplits.lister.Backup.restartApp(ctx) }
                                .onFailure { backupMsg = "Restore failed: ${it.message}" }
                        }
                    }) { Text("Restore") }
                },
                dismissButton = { TextButton(onClick = { restoreUris = emptyList() }) { Text("Cancel") } },
            )

            Section("Shipping")
            run {
                var labelApp by remember { mutableStateOf(store.str(shop.diasplits.lister.Labels.K_APP)) }
                val shown = when (labelApp) { "" -> "Ask each time"; "print" -> "Android print screen"
                    else -> shop.diasplits.lister.Labels.apps(ctx).firstOrNull { it.pkg == labelApp }?.name ?: labelApp }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Print labels with", fontWeight = FontWeight.SemiBold)
                        Text(shown, style = MaterialTheme.typography.bodySmall)
                    }
                    if (labelApp.isNotBlank()) OutlinedButton(onClick = { store.setStr(shop.diasplits.lister.Labels.K_APP, ""); labelApp = "" }) { Text("Ask next time") }
                }
            }
            OutlinedTextField(
                boxesText, { boxesText = it }, label = { Text("Your box sizes (comma separated)") },
                supportingText = { Text("Each listing suggests one of these. Change it on the listing if needed.") },
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                staleDays, { v -> staleDays = v.filter { it.isDigit() }.take(3) }, label = { Text("Nudge me about listings older than (days)") },
                supportingText = { Text("0 turns the nudges off.") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            )

            Section("Look & feel")
            Toggle("Night mode", night) { night = it; store.setBool(K.NIGHT_MODE, it); shop.diasplits.lister.DiaLook.night = it }
            Toggle("Celebrate sales with hearts and sparkles", celebrate) { celebrate = it }

            Section("App updates")
            val ver = remember { shop.diasplits.lister.Updater.currentVersion(ctx) }
            Text("You have version ${ver.second} (build ${ver.first}).", style = MaterialTheme.typography.bodySmall)
            OutlinedButton(
                onClick = {
                    updateMsg = "Checking…"
                    scope.launch {
                        val r = withContext(Dispatchers.IO) { runCatching { shop.diasplits.lister.Updater.check(ctx) } }
                        r.onSuccess { u -> if (u == null) updateMsg = "You're up to date ✓" else { updateMsg = null; foundUpdate = u } }
                            .onFailure { updateMsg = it.message }
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Check for updates") }
            updateMsg?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
            foundUpdate?.let { UpdateDialog(it) { foundUpdate = null } }

            Section("AI (Google Gemini)")
            Secret("Gemini API key", gemini) { gemini = it }
            OutlinedTextField(model, { model = it }, label = { Text("Model") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(
                backupModel, { backupModel = it }, label = { Text("Backup models, in order (comma between)") },
                placeholder = { Text(K.DEFAULT_BACKUPS) }, modifier = Modifier.fillMaxWidth(),
            )
            val until = store.long(K.GEMINI_BACKUP_UNTIL, 0)
            val nowModel = shop.diasplits.lister.Gemini.currentModel(store)
            Text(
                if (System.currentTimeMillis() < until && !nowModel.equals(model.trim(), true))
                    "Using $nowModel now (daily limit reached on the others). Back to your main model at " +
                        java.text.SimpleDateFormat("h:mm a", java.util.Locale.US).format(java.util.Date(until)) + "."
                else "When the main model hits its daily limit, the app moves down this list. Limits reset at midnight Pacific (3 AM Eastern) and it switches back on its own." +
                    (shop.diasplits.lister.Gemini.lastRefusal.takeIf { it.isNotBlank() }?.let { "\nLast skipped: $it" } ?: ""),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Section("eBay pricing (official API)")
            Secret("eBay App ID (Client ID)", ebayId) { ebayId = it }
            Secret("eBay Cert ID (Client Secret)", ebaySecret) { ebaySecret = it }
            Toggle("I have eBay Marketplace Insights access (sold prices)", insights) { insights = it }

            Section("Posting defaults")
            Platform.values().forEach { p -> Toggle("Turn on ${p.label} for new listings", defaults[p] == true) { defaults[p] = it } }
            Toggle("Try to remove listings automatically when sold elsewhere", autoDelist) { autoDelist = it }
            Toggle("Turn off Mercari Smart Pricing when posting", smartOff) { smartOff = it }

            Section("Your writing style")
            Text(
                "Paste a few descriptions you've written (separate them with a line of ---). The app also learns every time you edit an AI draft.",
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedTextField(samples, { samples = it }, label = { Text("Sample descriptions") }, minLines = 4, modifier = Modifier.fillMaxWidth())
            if (styleNotes.isNotBlank()) {
                Text("What it's learned so far:", style = MaterialTheme.typography.labelLarge)
                Text(styleNotes, style = MaterialTheme.typography.bodySmall)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    saveAll()
                    scope.launch {
                        msg = "Re-learning your style…"
                        val r = withContext(Dispatchers.IO) { runCatching { Learning.maybeRefreshNotes(ctx, force = true) } }
                        styleNotes = store.str(K.STYLE_NOTES)
                        msg = if (r.isSuccess) "Updated." else "Couldn't update: ${r.exceptionOrNull()?.message}"
                    }
                }) { Text("Re-learn now") }
                TextButton(onClick = { store.clearStyle(); styleNotes = ""; samples = ""; msg = "Style memory cleared." }) {
                    Text("Clear")
                }
            }

            Section("Sale checks")
            Text("The app checks for sales every 2 hours (not overnight), and right away when you tap refresh or a marketplace app says something sold.", style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = onLog, modifier = Modifier.fillMaxWidth()) { Text("📋 Activity log (what the app did)") }
            val listening = remember { shop.diasplits.lister.SaleListener.enabled(ctx) }
            Text(
                if (listening) "✓ Instant checks are on: when the Mercari, Depop or Vinted app says something sold, DiaLister checks right away."
                else "Turn on instant checks: allow DiaLister to see notifications, and it checks for a sale the moment the Mercari, Depop or Vinted app says something sold. It also spots UNiTY invoice emails in Gmail. It only looks at those apps.",
                style = MaterialTheme.typography.bodySmall,
            )
            if (!listening) OutlinedButton(onClick = {
                ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            }) { Text("Turn on instant sale checks") }
            // Vinted relist reminders can be paused, e.g. while Vinted has selling restricted.
            val pace = shop.diasplits.lister.Marketplaces.VintedPace
            var vintedUntil by remember { mutableStateOf(pace.pausedUntil(ctx)) }
            val vintedPaused = System.currentTimeMillis() < vintedUntil
            Text(
                if (vintedPaused) "⏸ Vinted relist reminders are paused. They start again ${java.text.SimpleDateFormat("EEE, MMM d, yyyy", java.util.Locale.US).format(java.util.Date(vintedUntil))}."
                else "Vinted relist reminders are on.",
                style = MaterialTheme.typography.bodySmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    val c = java.util.Calendar.getInstance()
                    if (vintedPaused) c.timeInMillis = vintedUntil else c.add(java.util.Calendar.DAY_OF_YEAR, 7)
                    android.app.DatePickerDialog(ctx, { _, y, m, d ->
                        c.clear(); c.set(y, m, d)
                        pace.pause(ctx, c.timeInMillis); vintedUntil = c.timeInMillis
                    }, c.get(java.util.Calendar.YEAR), c.get(java.util.Calendar.MONTH), c.get(java.util.Calendar.DAY_OF_MONTH)).show()
                }) { Text(if (vintedPaused) "Change date" else "Pause Vinted relist reminders") }
                if (vintedPaused) TextButton(onClick = { pace.pause(ctx, 0L); vintedUntil = 0L }) { Text("Turn back on") }
            }
            if (syncMsg.isNotBlank()) Text(syncMsg, style = MaterialTheme.typography.bodySmall)
            Button(onClick = {
                saveAll()
                scope.launch { syncMsg = "Checking…"; syncMsg = try { SyncEngine.run(ctx, quick = true) } catch (e: Exception) { "Failed: ${e.message}" } }
            }) { Text("Check now") }
            if (Build.VERSION.SDK_INT >= 33) {
                OutlinedButton(onClick = { notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS) }) {
                    Text("Allow sale notifications")
                }
            }
            OutlinedButton(onClick = {
                runCatching {
                    ctx.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }
            }) { Text("Battery: set to Unrestricted (so hourly checks run)") }
            Spacer(Modifier.height(40.dp))
        }
    }
}

@Composable
private fun Section(t: String) {
    CuteTitle(t, Modifier.padding(top = 8.dp))
}

@Composable
private fun Secret(label: String, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value, onValueChange = onChange, label = { Text(label) }, singleLine = true,
        visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun Toggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(label, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
