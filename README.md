# DiaLister — crosslisting for diasplits.shop

An Android app for your S26 Ultra that works the way ResaleOS does:

- **Photo → listing.** Take or pick photos. Gemini works out the exact item and writes a title and description in your style.
- **Learns your writing.** Every time you edit an AI draft, it saves what you changed. Every 5 edits it rewrites its own "style rules" (you can see them under Settings → Your writing style). You can also paste old descriptions to teach it right away.
- **Price suggestions without breaking Mercari's rules.** It uses your own past sales, eBay's official API (current asking prices for that exact item), and eBay sold prices if eBay approves you for that. It also has one-tap buttons to view eBay and Mercari sold listings yourself.
- **Per-listing toggles** for diasplits.shop, Mercari, Depop and Vinted.
- **Posting.** Your Wix site gets posted fully automatically through the official API. Mercari, Depop and Vinted open in the app already logged in, and the title, description, price and photos fill themselves in. You pick category, condition and shipping, then tap List.
- **Hourly sale check.** When something sells anywhere, the app marks it sold and takes it down everywhere else. Wix comes down automatically. Depop and Vinted try automatically. Anything it can't remove gets a notification you tap to remove it by hand.

---

## 1. Get the APK (free, about 10 minutes the first time)

1. Make a free account at github.com and click **New repository**. Name it `DiaLister` and make it **Private**.
2. On the new repo page, click **uploading an existing file**. Drag in **everything inside this folder**, including the hidden `.github` folder. (On a Mac, press Cmd+Shift+. in Finder to see hidden folders.) Click **Commit changes**.
3. Open the **Actions** tab. A build called "Build APK" starts on its own and takes about 5 minutes. When it shows a green check, click it and download **DiaLister-apk** under Artifacts.
4. On your phone: unzip it, tap the `.apk`, and allow "Install unknown apps" for your browser or Files app when asked.

Every later change works the same way: upload the changed files, wait for the build, and install over the top. Your listings stay, because the app is always signed with the same key (`app/personal.keystore`).

## 2. Get your keys (enter them in the app under Settings)

| What | Where | Cost |
|---|---|---|
| **Gemini API key** | aistudio.google.com → Get API key | Has a free tier; otherwise a fraction of a cent per listing |
| **Wix API key + site ID** | Wix → Account settings → API Keys → Generate. Give it permissions for **Wix Stores**, **Media Manager** and **eCommerce / Orders**. The site ID is the long code in your dashboard URL: `manage.wix.com/dashboard/<SITE-ID>/…` | Free |
| **eBay App ID + Cert ID** | developer.ebay.com → sign up → Application Keys → create a **Production** keyset | Free |
| eBay sold-price access (optional) | Ask eBay Developer Support for "Marketplace Insights API". It's restricted and often refused. If they approve you, turn on the switch in Settings | Free |

## 3. First run

1. Settings → **Log in** to Mercari, Depop and Vinted. Log in normally, then tap Done.
2. Settings → **Allow sale notifications**.
3. Settings → **Battery → Unrestricted**. Samsung pauses background apps aggressively, so without this the hourly check may not run.
4. Optional: paste 3–5 of your past descriptions into **Your writing style**, separated by a line of `---`.

## How sold detection works

- **diasplits.shop:** reads your Wix orders (exact).
- **Mercari / Depop:** opens each live listing's page once an hour and reads its sold status.
- **Vinted:** reads the listing status through your logged-in session.
- The app saves a listing's link automatically when you open it after posting. If it misses one, use **Paste listing link** on that item.

## Honest limits

- Mercari, Depop and Vinted have no public seller APIs. Like ResaleOS and the other crosslisters, this app works through your logged-in session, which is against those sites' terms. Keep the volume human, roughly what you'd post by hand.
- Those sites change their pages without warning. When autofill, sold checks or auto-delist stop working, the code to fix is in `Marketplaces.kt`. Send it to Claude along with what broke.
- Mercari delisting is notification-only for now: tap the notification, then Deactivate.
- If your Wix store runs on Wix's newer "Catalog V3", product creation may fail with an error that mentions V3. Send Claude that error.
