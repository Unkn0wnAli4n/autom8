package dev.autom8.system

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import dev.autom8.R
import dev.autom8.autom8
import dev.autom8.data.Json

/**
 * Values automations keep, pinned from the Data tab: shown together at the top of that tab and in a home-screen
 * widget (up to four). A pin is the shared value's name, or an automation's id and key.
 */
class ValuesWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = ids.forEach { manager.updateAppWidget(it, views(context)) }

    /** [scope] is "shared" or an automation id. */
    data class Pin(val scope: String, val key: String)
    class Shown(val pin: Pin, val label: String, val value: String)

    companion object {
        private const val KEY = "values.pinned"
        const val MAX = 8
        fun pins(c: Context): List<Pin> = (c.autom8.db.get("settings", KEY) as? List<*>).orEmpty().mapNotNull { (it as? Map<*, *>)?.let { m -> Pin(m["scope"].toString(), m["key"].toString()) } }
        fun pinned(c: Context, p: Pin) = p in pins(c)
        fun toggle(c: Context, p: Pin): Boolean {
            val now = pins(c).let { if (p in it) it - p else (it + p).takeLast(MAX) }
            c.autom8.db.set("settings", KEY, now.map { mapOf("scope" to it.scope, "key" to it.key) }); refresh(c); return p in now
        }
        private fun text(v: Any?): String = when (v) { null -> "–"; is String -> v; is Number -> v.toDouble().let { d -> if (d % 1.0 == 0.0 && kotlin.math.abs(d) < 1e15) d.toLong().toString() else "%.2f".format(d).trimEnd('0').trimEnd('.') }
            is Boolean -> if (v) "Yes" else "No"; else -> Json.encode(v) }
        /** What each pin shows now; pins whose value or automation is gone are left out. */
        fun shown(c: Context): List<Shown> {
            val db = c.autom8.db; val pins = pins(c); if (pins.isEmpty()) return emptyList()
            val shared = db.sharedData().associateBy { it.name }; val autos = db.automations().associateBy { it.id }
            return pins.mapNotNull { p ->
                if (p.scope == "shared") shared[p.key]?.let { Shown(p, p.key, text(it.value)) }
                else autos[p.scope]?.let { a -> db.values(a.id).takeIf { p.key in it }?.let { v -> Shown(p, p.key, text(v[p.key])) } }
            }
        }
        private val rows = listOf(Triple(R.id.r1, R.id.n1, R.id.v1), Triple(R.id.r2, R.id.n2, R.id.v2), Triple(R.id.r3, R.id.n3, R.id.v3), Triple(R.id.r4, R.id.n4, R.id.v4))
        private fun views(c: Context): RemoteViews {
            val list = runCatching { shown(c) }.getOrDefault(emptyList()).take(4)
            return RemoteViews(c.packageName, R.layout.widget_values).apply {
                rows.forEachIndexed { i, (row, name, value) -> val s = list.getOrNull(i)
                    setViewVisibility(row, if (s == null) View.GONE else View.VISIBLE)
                    if (s != null) { setTextViewText(name, s.label); setTextViewText(value, s.value) } }
                setTextViewText(R.id.title, if (list.isEmpty()) "Pin values from the Data tab in Autom8" else "Autom8")
                setOnClickPendingIntent(R.id.root, PendingIntent.getActivity(c, 790, Intent(c, dev.autom8.MainActivity::class.java).putExtra("tab", "data").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            }
        }
        fun placed(c: Context) = runCatching { AppWidgetManager.getInstance(c).getAppWidgetIds(ComponentName(c, ValuesWidget::class.java)).isNotEmpty() }.getOrDefault(false)
        /** Asks the launcher to add the widget (Android 8 and later, when the launcher allows it). */
        fun place(c: Context): Boolean = runCatching { val m = AppWidgetManager.getInstance(c); m.isRequestPinAppWidgetSupported && m.requestPinAppWidget(ComponentName(c, ValuesWidget::class.java), null, null) }.getOrDefault(false)
        @Volatile private var last = ""
        /** Redraws placed widgets when what they show changed. Cheap; does nothing when none is placed. */
        fun refresh(c: Context) = runCatching {
            val m = AppWidgetManager.getInstance(c); val ids = m.getAppWidgetIds(ComponentName(c, ValuesWidget::class.java)); if (ids.isEmpty()) return@runCatching
            val sig = shown(c).take(4).joinToString("\u0000") { it.label + "=" + it.value }; if (sig == last) return@runCatching
            last = sig; m.updateAppWidget(ids, views(c))
        }
        fun redraw(c: Context) { last = ""; refresh(c) }
    }
}
