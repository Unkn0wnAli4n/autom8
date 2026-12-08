package dev.autom8.system

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import dev.autom8.R
import dev.autom8.autom8
import dev.autom8.runtime.Scheduler

/**
 * Quick Settings tiles: five slots that each run (or switch on/off) an automation you pick in its settings.
 * Android needs every tile declared up front, hence the fixed slots.
 */
object QuickTiles {
    const val SLOTS = 5
    data class Slot(val index: Int, val automationId: String?, val mode: String)   // mode: run | toggle

    fun slot(context: Context, i: Int): Slot {
        val m = context.autom8.db.get("settings", "qsTile.$i") as? Map<*, *>
        return Slot(i, m?.get("automation")?.toString()?.takeIf { it.isNotBlank() && context.autom8.db.automation(it) != null }, if (m?.get("mode") == "toggle") "toggle" else "run")
    }
    fun slots(context: Context) = (1..SLOTS).map { slot(context, it) }
    fun slotOf(context: Context, automationId: String) = slots(context).firstOrNull { it.automationId == automationId }

    /** Puts [automationId] on tile [index] (removing it from any other), or clears the tile with null. */
    fun assign(context: Context, index: Int, automationId: String?, mode: String = "run") {
        if (automationId != null) slots(context).filter { it.automationId == automationId && it.index != index }.forEach { context.autom8.db.set("settings", "qsTile.${it.index}", null) }
        context.autom8.db.set("settings", "qsTile.$index", automationId?.let { mapOf("automation" to it, "mode" to mode) })
        refresh(context)
    }

    fun component(context: Context, index: Int) = ComponentName(context, "dev.autom8.system.AutomationTile$index")

    fun refresh(context: Context) = (1..SLOTS).forEach { runCatching { TileService.requestListeningState(context, component(context, it)) } }

    /** Asks Android to add the tile to Quick Settings (Android 13+; shows the system prompt). */
    fun requestAdd(context: android.app.Activity, index: Int, label: String) {
        if (Build.VERSION.SDK_INT < 33) return
        runCatching {
            context.getSystemService(android.app.StatusBarManager::class.java).requestAddTileService(component(context, index), label.take(40),
                Icon.createWithResource(context, R.drawable.ic_autom8), context.mainExecutor) { }
        }
    }
}

/** One automation tile slot. */
open class AutomationTile(private val index: Int) : TileService() {
    override fun onStartListening() = update()

    private fun update() {
        val t = qsTile ?: return
        val s = QuickTiles.slot(this, index)
        val a = s.automationId?.let { autom8.db.automation(it) }
        t.icon = Icon.createWithResource(this, R.drawable.ic_autom8)
        if (a == null) {
            t.label = "Autom8 tile $index"; t.state = Tile.STATE_INACTIVE
            if (Build.VERSION.SDK_INT >= 29) t.subtitle = "Tap to choose"
        } else {
            t.label = a.name.take(40)
            val running = autom8.db.runs().any { it.automationId == a.id && it.state == "running" && System.currentTimeMillis() - it.started < 30 * 60_000 }
            t.state = when (s.mode) { "toggle" -> if (a.enabled) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE; else -> if (running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE }
            if (Build.VERSION.SDK_INT >= 29) t.subtitle = when { s.mode == "toggle" -> if (a.enabled) "On" else "Off"; running -> "Running…"; else -> "Tap to run" }
        }
        t.updateTile()
    }

    override fun onClick() {
        val s = QuickTiles.slot(this, index)
        val a = s.automationId?.let { autom8.db.automation(it) }
        if (a == null) { openApp(); return }
        if (s.mode == "toggle") {
            val next = a.copy(enabled = !a.enabled); autom8.db.save(next); Scheduler.configure(this, next); if (!next.enabled) Scheduler.cancel(this, a.id)
        } else {
            Scheduler.enqueue(this, a)
            android.widget.Toast.makeText(this, "Running ${a.name}", android.widget.Toast.LENGTH_SHORT).show()
        }
        update()
        android.os.Handler(mainLooper).postDelayed({ runCatching { update() } }, 3000)
    }

    private fun openApp() {
        val i = Intent(this, dev.autom8.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("tiles", true)
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(this, 900 + index, i, PendingIntent.FLAG_IMMUTABLE))
        else @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated") startActivityAndCollapse(i)
    }
}
class AutomationTile1 : AutomationTile(1)
class AutomationTile2 : AutomationTile(2)
class AutomationTile3 : AutomationTile(3)
class AutomationTile4 : AutomationTile(4)
class AutomationTile5 : AutomationTile(5)


/** Opens the gesture pad (a dark screen to draw a saved gesture on). */
class GestureTile : TileService() {
    override fun onStartListening() { qsTile?.apply { label = "Gesture pad"; icon = Icon.createWithResource(this@GestureTile, R.drawable.ic_autom8); state = Tile.STATE_INACTIVE; updateTile() } }
    override fun onClick() {
        val i = Intent(this, dev.autom8.runtime.GestureActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(this, 951, i, PendingIntent.FLAG_IMMUTABLE))
        else @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated") startActivityAndCollapse(i)
    }
}

/** Scans a QR code with the camera; "QR code scanned" automations get its text. */
class QrTile : TileService() {
    override fun onStartListening() { qsTile?.apply { label = "Scan QR"; icon = Icon.createWithResource(this@QrTile, R.drawable.ic_autom8); state = Tile.STATE_INACTIVE; updateTile() } }
    override fun onClick() {
        val i = Intent(this, QrActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(this, 952, i, PendingIntent.FLAG_IMMUTABLE))
        else @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated") startActivityAndCollapse(i)
    }
}
