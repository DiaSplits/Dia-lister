package shop.diasplits.lister

/**
 * Runs card payments on your Stripe smart reader (BBPOS WisePOS E) straight from DiaLister,
 * using Stripe's server-driven Terminal API. All calls are blocking.
 */
object StripeTerminal {
    data class Reader(val id: String, val label: String, val serial: String, val online: Boolean)
    data class Line(val description: String, val amountCents: Long, val quantity: Int)

    sealed interface ChargeStatus {
        data object Waiting : ChargeStatus
        data object Paid : ChargeStatus
        data class Failed(val message: String) : ChargeStatus
    }

    fun readers(s: Store): List<Reader> {
        val r = StripeSync.call(s, "GET", "/terminal/readers", query = mapOf("limit" to "100"))
        val data = r.optJSONArray("data") ?: return emptyList()
        return (0 until data.length()).map {
            val o = data.getJSONObject(it)
            Reader(o.getString("id"), o.optString("label"), o.optString("serial_number"), o.optString("status") == "online")
        }
    }

    /** The reader named in Settings (by serial number or name), or the only/first one. */
    fun findReader(s: Store): Reader {
        val all = readers(s)
        if (all.isEmpty()) throw ApiException("No card readers found in your Stripe account.")
        val want = s.str(K.READER).trim()
        return all.firstOrNull { want.isNotBlank() && (it.serial.equals(want, true) || it.label.equals(want, true)) }
            ?: all.firstOrNull { it.online } ?: all.first()
    }

    /** Shows the cart on the reader's screen while you scan. */
    fun showCart(s: Store, readerId: String, lines: List<Line>, taxCents: Long, totalCents: Long) {
        val f = mutableMapOf(
            "type" to "cart",
            "cart[currency]" to "usd",
            "cart[tax]" to "$taxCents",
            "cart[total]" to "$totalCents",
        )
        lines.take(30).forEachIndexed { i, l ->
            f["cart[line_items][$i][description]"] = l.description.take(100)
            f["cart[line_items][$i][amount]"] = "${l.amountCents}"
            f["cart[line_items][$i][quantity]"] = "${l.quantity}"
        }
        StripeSync.call(s, "POST", "/terminal/readers/$readerId/set_reader_display", f)
    }

    fun clearDisplay(s: Store, readerId: String) {
        runCatching { StripeSync.call(s, "POST", "/terminal/readers/$readerId/cancel_action") }
    }

    /** Creates the payment and sends it to the reader. Returns the payment ID. */
    fun startCharge(s: Store, readerId: String, amountCents: Long, description: String, items: String): String {
        if (amountCents < 50) throw ApiException("Card payments must be at least $0.50.")
        val pi = StripeSync.call(
            s, "POST", "/payment_intents",
            mapOf(
                "amount" to "$amountCents",
                "currency" to "usd",
                "payment_method_types[]" to "card_present",
                "capture_method" to "automatic",
                "description" to description.take(1000),
                "metadata[source]" to "dialister",
                "metadata[items]" to items.take(500),
            ),
        ).getString("id")
        StripeSync.call(s, "POST", "/terminal/readers/$readerId/process_payment_intent", mapOf("payment_intent" to pi))
        return pi
    }

    fun status(s: Store, readerId: String, piId: String): ChargeStatus {
        val pi = StripeSync.call(s, "GET", "/payment_intents/$piId")
        when (pi.optString("status")) {
            "succeeded" -> return ChargeStatus.Paid
            "canceled" -> return ChargeStatus.Failed("Payment was cancelled.")
        }
        val reader = StripeSync.call(s, "GET", "/terminal/readers/$readerId")
        val action = reader.optJSONObject("action")
        if (action != null && action.optString("status") == "failed") {
            return ChargeStatus.Failed(action.optString("failure_message").ifBlank { "The card was declined or the payment failed." })
        }
        return ChargeStatus.Waiting
    }

    fun cancel(s: Store, readerId: String, piId: String?) {
        clearDisplay(s, readerId)
        if (piId != null) runCatching { StripeSync.call(s, "POST", "/payment_intents/$piId/cancel") }
    }
}
