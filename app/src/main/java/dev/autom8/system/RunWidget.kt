package dev.autom8.system

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.view.View
import android.widget.RemoteViews
import dev.autom8.R
import dev.autom8.agent.RunActivity
import dev.autom8.autom8
import dev.autom8.runtime.Modules

/**
 * A home-screen widget with up to four automations to run with a tap. Which four: the ones you've put on Quick Settings
 * tiles (the same choice, so there's one place to pick favourites), topped up with your other switched-on automations.
 */
class RunWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = ids.forEach { manager.updateAppWidget(it, views(context)) }
    companion object {
        private val slots = intArrayOf(R.id.a1, R.id.a2, R.id.a3, R.id.a4)
        private fun views(context: Context): RemoteViews {
            val db = context.autom8.db; val all = db.automations().filter { !Modules.isModule(it) }
            val picked = QuickTiles.slots(context).mapNotNull { s -> s.automationId?.let { id -> all.firstOrNull { it.id == id } } }
            val list = (picked + all.filter { it.enabled && it !in picked }.sortedByDescending { it.updated } + all.filter { !it.enabled && it !in picked }).distinctBy { it.id }.take(4)
            return RemoteViews(context.packageName, R.layout.widget_run).apply {
                slots.forEachIndexed { i, id -> val a = list.getOrNull(i)
                    setViewVisibility(id, if (a == null) View.INVISIBLE else View.VISIBLE)
                    if (a != null) { setTextViewText(id, a.name)
                        setOnClickPendingIntent(id, PendingIntent.getActivity(context, 700 + i, RunActivity.intent(context, a).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)) } }
                setTextViewText(R.id.title, if (list.isEmpty()) "Autom8: no automations yet" else "Autom8")
            }
        }
        /** Redraws every placed widget (after automations or tile choices change). Cheap; does nothing when none is placed. */
        fun refresh(context: Context) = runCatching {
            val m = AppWidgetManager.getInstance(context); val ids = m.getAppWidgetIds(ComponentName(context, RunWidget::class.java))
            if (ids.isNotEmpty()) m.updateAppWidget(ids, views(context))
        }
    }
}
