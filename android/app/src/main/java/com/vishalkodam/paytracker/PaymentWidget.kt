package com.vishalkodam.paytracker

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.RemoteViews
import java.text.DateFormat
import java.util.Date

class PaymentWidget : AppWidgetProvider() {

    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        renderAll(ctx, mgr, ids, refreshing = WidgetData.code(ctx) != null)
        refreshInBackground(ctx)
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        super.onReceive(ctx, intent)
        if (intent.action == ACTION_REFRESH) {
            val mgr = AppWidgetManager.getInstance(ctx)
            renderAll(ctx, mgr, ids(ctx), refreshing = true)
            refreshInBackground(ctx)
        }
    }

    private fun refreshInBackground(ctx: Context) {
        if (WidgetData.code(ctx) == null) return
        val pending = goAsync()
        Thread {
            var error: String? = null
            try {
                WidgetData.refresh(ctx)
            } catch (e: WidgetData.BadCode) {
                error = "Code not found — open the app"
            } catch (e: Exception) {
                error = "Offline — showing saved data"
            }
            try {
                val mgr = AppWidgetManager.getInstance(ctx)
                renderAll(ctx, mgr, ids(ctx), refreshing = false, error = error)
            } finally {
                pending.finish()
            }
        }.start()
    }

    companion object {
        const val ACTION_REFRESH = "com.vishalkodam.paytracker.REFRESH"

        private val ROWS = intArrayOf(R.id.row0, R.id.row1, R.id.row2, R.id.row3)
        private val NAMES = intArrayOf(R.id.name0, R.id.name1, R.id.name2, R.id.name3)
        private val AMTS = intArrayOf(R.id.amt0, R.id.amt1, R.id.amt2, R.id.amt3)
        private val DUES = intArrayOf(R.id.due0, R.id.due1, R.id.due2, R.id.due3)

        private const val INK = 0xFF1A1817.toInt()
        private const val MUTE = 0xFF6B5F5A.toInt()
        private const val RED = 0xFF990F3D.toInt()

        fun ids(ctx: Context): IntArray =
            AppWidgetManager.getInstance(ctx).getAppWidgetIds(ComponentName(ctx, PaymentWidget::class.java))

        /** Ask every placed widget to reload (used by the app after connecting). */
        fun updateAll(ctx: Context) {
            val i = Intent(ctx, PaymentWidget::class.java).setAction(ACTION_REFRESH)
            ctx.sendBroadcast(i)
        }

        fun renderAll(ctx: Context, mgr: AppWidgetManager, ids: IntArray, refreshing: Boolean = false, error: String? = null) {
            for (id in ids) mgr.updateAppWidget(id, build(ctx, refreshing, error))
        }

        private fun build(ctx: Context, refreshing: Boolean, error: String?): RemoteViews {
            val v = RemoteViews(ctx.packageName, R.layout.widget)

            val open = PendingIntent.getActivity(
                ctx, 0, Intent(Intent.ACTION_VIEW, Uri.parse(WidgetData.TRACKER_URL)),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            v.setOnClickPendingIntent(R.id.root, open)
            val refresh = PendingIntent.getBroadcast(
                ctx, 1, Intent(ctx, PaymentWidget::class.java).setAction(ACTION_REFRESH),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            v.setOnClickPendingIntent(R.id.refresh, refresh)

            if (WidgetData.code(ctx) == null) {
                val setup = PendingIntent.getActivity(
                    ctx, 2, Intent(ctx, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                v.setOnClickPendingIntent(R.id.root, setup)
                ROWS.forEach { v.setViewVisibility(it, View.GONE) }
                v.setViewVisibility(R.id.empty, View.VISIBLE)
                v.setTextViewText(R.id.empty, "Tap to connect your account")
                v.setTextViewText(R.id.total, "")
                v.setTextViewText(R.id.status, "")
                return v
            }

            val s = WidgetData.cached(ctx)
            val items = s?.payments.orEmpty().take(ROWS.size)
            v.setTextViewText(R.id.total, if (s != null) WidgetData.money(s.monthTotal) + "/mo" else "")
            for (i in ROWS.indices) {
                val p = items.getOrNull(i)
                if (p == null) {
                    v.setViewVisibility(ROWS[i], View.GONE)
                    continue
                }
                v.setViewVisibility(ROWS[i], View.VISIBLE)
                v.setTextViewText(NAMES[i], p.name)
                v.setTextViewText(AMTS[i], WidgetData.money(p.amount))
                v.setTextViewText(DUES[i], WidgetData.shortDate(p.due) + " · " + WidgetData.whenText(p))
                v.setTextColor(DUES[i], if (p.isSoon) RED else MUTE)
                v.setTextColor(AMTS[i], if (p.isSoon) RED else INK)
            }
            val empty = s != null && items.isEmpty()
            v.setViewVisibility(R.id.empty, if (empty || s == null) View.VISIBLE else View.GONE)
            v.setTextViewText(R.id.empty, if (s == null) "Loading…" else "No upcoming payments")

            val at = WidgetData.fetchedAt(ctx)
            v.setTextViewText(
                R.id.status,
                when {
                    refreshing -> "Updating…"
                    error != null -> error
                    at > 0 -> "Updated " + DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(at))
                    else -> ""
                }
            )
            return v
        }
    }
}
