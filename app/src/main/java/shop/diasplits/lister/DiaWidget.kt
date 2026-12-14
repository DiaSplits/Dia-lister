package shop.diasplits.lister

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews

/** Cute home screen widget: today's market sales, live listings, orders to ship. */
class DiaWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        ids.forEach { mgr.updateAppWidget(it, views(ctx)) }
    }

    companion object {
        fun refresh(ctx: Context) {
            runCatching {
                val mgr = AppWidgetManager.getInstance(ctx)
                val ids = mgr.getAppWidgetIds(ComponentName(ctx, DiaWidget::class.java))
                if (ids.isNotEmpty()) { val v = views(ctx); ids.forEach { mgr.updateAppWidget(it, v) } }
            }
        }

        private fun views(ctx: Context): RemoteViews {
            val store = Store.get(ctx)
            val es = EventStore.get(ctx)
            val today = EventStore.today()
            val sales = es.sales.value.filter { EventStore.dayKey(it.time) == today }
            val total = sales.sumOf { it.totalCents }
            val live = store.items.value.count { !it.sold }
            val ship = Shipping.open(store).size
            return RemoteViews(ctx.packageName, R.layout.widget_dia).apply {
                setTextViewText(R.id.w_today, EventStore.money(total))
                setTextViewText(
                    R.id.w_sales,
                    if (sales.isEmpty()) "No market sales yet today ♡"
                    else "${sales.sumOf { it.itemCount }} items · ${sales.size} sale${if (sales.size == 1) "" else "s"} ✨",
                )
                setTextViewText(R.id.w_live, "✿ $live live")
                setTextViewText(R.id.w_ship, if (ship == 0) "📦 all shipped" else "📦 $ship to ship")
                val open = Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                setOnClickPendingIntent(R.id.widget_root, PendingIntent.getActivity(ctx, 7, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            }
        }
    }
}
