package dev.autom8.runtime

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import androidx.core.content.ContextCompat
import dev.autom8.system.AndroidBridge

/**
 * The general triggers: any Android or app broadcast (android.broadcast), any setting changing (setting.changed) and any
 * shared data changing (content.changed). Each listens only while an enabled automation uses it, and only for what those
 * automations asked for. All three need the automation's "android" access.
 */
object BridgeMonitors {
    const val BROADCAST = "android.broadcast"; const val SETTING = "setting.changed"; const val CONTENT = "content.changed"
    private val receivers = HashMap<String, BroadcastReceiver>()
    private val observers = HashMap<String, ContentObserver>()
    private val values = HashMap<String, String?>()
    private val lastFired = HashMap<String, Long>()
    private val handler by lazy { Handler(HandlerThread("bridge-monitors").apply { start() }.looper) }

    fun actions(o: Map<String, Any?>) = TriggerOptions.text(o, "action").split(',').map { it.trim() }.filter { it.isNotEmpty() }
    private fun schemes(action: String, o: Map<String, Any?>) = TriggerOptions.text(o, "scheme").split(',').map { it.trim() }.filter { it.isNotEmpty() }
        .ifEmpty { if (action.startsWith("android.intent.action.PACKAGE_")) listOf("package") else emptyList() }

    @Synchronized fun sync(context: Context) {
        val c = context.applicationContext
        // Broadcasts: one receiver per action (and data scheme, which some broadcasts need in the filter).
        val wantB = TriggerOptions.using(c, BROADCAST).flatMap { a -> val o = TriggerOptions.get(c, a.optionsId); actions(o).map { act -> act + "|" + schemes(act, o).joinToString(",") } }.toSet()
        (receivers.keys - wantB).forEach { k -> receivers.remove(k)?.let { runCatching { c.unregisterReceiver(it) } } }
        (wantB - receivers.keys).forEach { k ->
            val (action, sch) = k.split('|', limit = 2)
            val r = object : BroadcastReceiver() { override fun onReceive(x: Context, i: Intent) { onBroadcast(c, i) } }
            val filter = IntentFilter(action).apply { sch.split(',').filter { it.isNotEmpty() }.forEach { addDataScheme(it) } }
            runCatching { ContextCompat.registerReceiver(c, r, filter, null, handler, ContextCompat.RECEIVER_EXPORTED); receivers[k] = r }
        }
        // Settings and shared data: one observer per address.
        val wantS = TriggerOptions.using(c, SETTING).mapNotNull { a -> val o = TriggerOptions.get(c, a.optionsId); TriggerOptions.text(o, "name").ifEmpty { null }?.let { "s:" + AndroidBridge.tableOf(TriggerOptions.text(o, "table")) + ":" + it } }
        val wantC = TriggerOptions.using(c, CONTENT).mapNotNull { a -> TriggerOptions.text(TriggerOptions.get(c, a.optionsId), "uri").ifEmpty { null }?.let { "c:$it" } }
        val wantO = (wantS + wantC).toSet()
        (observers.keys - wantO).forEach { k -> observers.remove(k)?.let { c.contentResolver.unregisterContentObserver(it) }; values.remove(k) }
        (wantO - observers.keys).forEach { k ->
            val setting = k.startsWith("s:")
            val uri = if (setting) k.split(':', limit = 3).let { AndroidBridge.settingUri(it[1], it[2]) } else Uri.parse(k.removePrefix("c:"))
            if (setting) values[k] = k.split(':', limit = 3).let { runCatching { AndroidBridge.setting(c, it[1], it[2]) }.getOrNull() }
            val o = object : ContentObserver(handler) { override fun onChange(self: Boolean, changed: Uri?) { if (setting) onSetting(c, k) else onContent(c, k, changed) } }
            runCatching { c.contentResolver.registerContentObserver(uri, true, o); observers[k] = o }
        }
    }

    @Synchronized fun stop(context: Context) {
        val c = context.applicationContext
        receivers.values.forEach { runCatching { c.unregisterReceiver(it) } }; receivers.clear()
        observers.values.forEach { runCatching { c.contentResolver.unregisterContentObserver(it) } }; observers.clear(); values.clear()
    }

    private fun allowed(a: dev.autom8.data.Automation) = "android" in a.grants

    private fun onBroadcast(c: Context, i: Intent) {
        val action = i.action ?: return
        val payload = runCatching { AndroidBridge.describe(i) }.getOrElse { mapOf("action" to action, "data" to i.dataString) }
        for (a in TriggerOptions.using(c, BROADCAST)) {
            val o = TriggerOptions.get(c, a.optionsId)
            if (action !in actions(o) || !allowed(a) || runCatching { AndroidBridge.checkBroadcast(action, a.grants) }.isFailure) continue
            val data = TriggerOptions.text(o, "data"); if (data.isNotEmpty() && i.dataString?.contains(data, true) != true) continue
            TriggerOptions.fire(c, a, BROADCAST, payload)
        }
    }

    private fun onSetting(c: Context, key: String) {
        val (_, table, name) = key.split(':', limit = 3)
        val now = runCatching { AndroidBridge.setting(c, table, name) }.getOrNull()
        val before = synchronized(this) { values[key].also { values[key] = now } }
        if (now == before) return
        for (a in TriggerOptions.using(c, SETTING)) {
            val o = TriggerOptions.get(c, a.optionsId)
            if (TriggerOptions.text(o, "name") != name || AndroidBridge.tableOf(TriggerOptions.text(o, "table")) != table || !allowed(a)) continue
            val want = TriggerOptions.text(o, "value"); if (want.isNotEmpty() && now != want) continue
            TriggerOptions.fire(c, a, SETTING, mapOf("table" to table, "name" to name, "value" to now, "before" to before))
        }
    }

    private fun onContent(c: Context, key: String, changed: Uri?) {
        val base = key.removePrefix("c:")
        val now = System.currentTimeMillis()
        // Providers can report the same change many times in a burst (a media scan, a sync): once a second is plenty.
        synchronized(this) { if (now - (lastFired[key] ?: 0) < 1000) return; lastFired[key] = now }
        for (a in TriggerOptions.using(c, CONTENT)) {
            if (TriggerOptions.text(TriggerOptions.get(c, a.optionsId), "uri") != base || !allowed(a)) continue
            if (runCatching { AndroidBridge.checkUri(c, Uri.parse(base), a.grants, false) }.isFailure) continue
            TriggerOptions.fire(c, a, CONTENT, mapOf("uri" to (changed?.toString() ?: base), "watching" to base))
        }
    }
}
