package dev.autom8.runtime

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import dev.autom8.autom8
import java.util.concurrent.ConcurrentHashMap

/**
 * Undo for what an automation changed on the phone (volume, sound mode, Do not disturb, the torch, system settings such
 * as brightness). Each change notes the value it replaced, the first one per setting in a run. After an automatic run
 * of your own automation that changed something, a quiet notification offers Undo for two minutes, with "Don't offer for
 * this one". Undo puts back every noted value.
 */
object Undo {
    class Change(val label: String, val restore: () -> Unit)
    private val journal = ThreadLocal<LinkedHashMap<String, Change>?>()
    /** Changes waiting for an answer, by automation id. */
    private val waiting = ConcurrentHashMap<String, List<Change>>()

    private val staged = ThreadLocal<LinkedHashMap<String, Change>?>()

    fun begin() = journal.set(LinkedHashMap())
    /** Notes a change about to be made: [key] says which setting, [restore] puts the value back. Kept once the call succeeds ([commit]). */
    fun note(key: String, label: String, restore: () -> Unit) {
        if (journal.get()?.containsKey(key) == true) return
        (staged.get() ?: journal.get())?.let { if (key !in it) it[key] = Change(label, restore) }
    }
    /** Starts a call's own notes; returns the enclosing call's, for [commit]/[drop]. */
    fun stage(): LinkedHashMap<String, Change>? { val prev = staged.get(); if (journal.get() != null) staged.set(LinkedHashMap()); return prev }
    fun commit(prev: LinkedHashMap<String, Change>?) {
        val s = staged.get(); staged.set(prev)
        val into = prev ?: journal.get() ?: return
        s?.forEach { (k, v) -> if (k !in into) into[k] = v }
    }
    fun drop(prev: LinkedHashMap<String, Change>?) = staged.set(prev)

    fun on(c: Context) = c.autom8.db.get("settings", "undo.offer") != false
    private fun muted(c: Context): Set<String> = (c.autom8.db.get("settings", "undo.muted") as? List<*>).orEmpty().map { it.toString() }.toSet()
    fun mute(c: Context, id: String, on: Boolean) = c.autom8.db.set("settings", "undo.muted", (if (on) muted(c) + id else muted(c) - id).toList())
    fun isMuted(c: Context, id: String) = id in muted(c)

    /** End of a run: offers Undo when [offer] and something changed. */
    fun finish(c: Context, a: dev.autom8.data.Automation, offer: Boolean) {
        val changes = journal.get()?.values?.toList().orEmpty(); journal.remove(); staged.remove()
        if (!offer || changes.isEmpty() || !on(c) || isMuted(c, a.id)) return
        waiting[a.id] = changes
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("undo", "Undo changes", NotificationManager.IMPORTANCE_LOW).apply { description = "Undo what an automation just changed" })
        fun action(what: String, n: Int) = PendingIntent.getBroadcast(c, (a.id + what).hashCode(), Intent(c, UndoReceiver::class.java).setAction(what).putExtra("id", a.id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val what = changes.map { it.label }.distinct()
        nm.notify(tag(a.id), 0, NotificationCompat.Builder(c, "undo").setSmallIcon(dev.autom8.R.drawable.ic_autom8)
            .setContentTitle("${a.name} changed ${what.joinToString(", ").let { if (it.length > 60) "${what.size} settings" else it.lowercase() }}")
            .setContentText("Tap Undo to put ${if (what.size == 1) "it" else "them"} back.")
            .addAction(0, "Undo", action("undo", 0)).addAction(0, "Don't offer for this one", action("mute", 1))
            .setSilent(true).setOnlyAlertOnce(true).setTimeoutAfter(120_000).setAutoCancel(true).build())
        // The offer lapses with the notification.
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ waiting.remove(a.id, changes) }, 125_000)
    }

    private fun tag(id: String) = "undo:$id"

    fun undo(c: Context, id: String): Int {
        val changes = waiting.remove(id) ?: return 0
        var n = 0
        changes.asReversed().forEach { if (runCatching { it.restore() }.isSuccess) n++ }
        c.getSystemService(NotificationManager::class.java).cancel(tag(id), 0)
        return n
    }
    fun dismiss(c: Context, id: String) { waiting.remove(id); c.getSystemService(NotificationManager::class.java).cancel(tag(id), 0) }
}

class UndoReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra("id") ?: return
        when (intent.action) {
            "undo" -> { val n = Undo.undo(context, id)
                android.widget.Toast.makeText(context, if (n > 0) "Put back" else "Too late to undo", android.widget.Toast.LENGTH_SHORT).show() }
            "mute" -> { Undo.mute(context, id, true); Undo.dismiss(context, id)
                android.widget.Toast.makeText(context, "Undo won't be offered for this one", android.widget.Toast.LENGTH_SHORT).show() }
        }
    }
}
