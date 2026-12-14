package dev.autom8.wear

import android.content.Context
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.Wearable
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * The line to Autom8 on the phone. Small JSON messages each way (the watch's own link carries them: Bluetooth when the
 * phone is near, Wi-Fi or the cloud when it isn't). Not for the main thread.
 */
object Link {
    private const val PHONE = "autom8_phone"
    private val waiting = ConcurrentHashMap<String, CompletableFuture<JSONObject>>()

    /** The phone (the nearest one with Autom8), or null when it can't be reached. */
    fun phone(context: Context): String? = runCatching {
        val nodes = Tasks.await(Wearable.getCapabilityClient(context).getCapability(PHONE, CapabilityClient.FILTER_REACHABLE), 6, TimeUnit.SECONDS).nodes
        (nodes.firstOrNull { it.isNearby } ?: nodes.firstOrNull())?.id
    }.getOrNull()

    fun send(context: Context, path: String, data: JSONObject = JSONObject()): Boolean {
        val node = phone(context) ?: return false
        return runCatching { Tasks.await(Wearable.getMessageClient(context).sendMessage(node, "/a8/$path", data.toString().toByteArray()), 8, TimeUnit.SECONDS); true }.getOrDefault(false)
    }

    /** Sends and waits for the phone's answer (it comes back as /a8/reply with the same id). */
    fun ask(context: Context, path: String, data: JSONObject, seconds: Long): JSONObject? {
        val id = java.util.UUID.randomUUID().toString().take(12)
        val f = CompletableFuture<JSONObject>(); waiting[id] = f
        return try { if (!send(context, path, data.put("id", id))) null else f.get(seconds, TimeUnit.SECONDS) } catch (e: Exception) { null } finally { waiting.remove(id) }
    }
    private val pieces = ConcurrentHashMap<String, Array<String?>>()
    /** One piece of a long answer; returns the whole answer once the last piece is in. */
    fun piece(o: JSONObject): JSONObject? {
        val id = o.optString("id"); val n = o.optInt("of"); if (n <= 0) return null
        val parts = pieces.getOrPut(id) { arrayOfNulls(n) }
        synchronized(parts) { parts[o.optInt("i").coerceIn(0, n - 1)] = o.optString("data"); if (parts.any { it == null }) return null }
        pieces.remove(id)
        return runCatching { JSONObject(parts.joinToString("")) }.getOrNull()
    }
    fun answered(o: JSONObject) { waiting[o.optString("id")]?.complete(o) }

    // ------------------------------------------------------------ What the phone last told the watch (kept across restarts)

    /** Reads what the phone has already put there (a change made before this app was installed or running isn't announced). */
    fun pull(c: Context) = runCatching {
        val items = com.google.android.gms.tasks.Tasks.await(com.google.android.gms.wearable.Wearable.getDataClient(c).dataItems, 8, TimeUnit.SECONDS)
        try { for (item in items) { val map = runCatching { com.google.android.gms.wearable.DataMapItem.fromDataItem(item).dataMap }.getOrNull() ?: continue
            when (item.uri.path) { "/a8/automations" -> saveAutomations(c, map.getString("json", "[]")); "/a8/config" -> saveConfig(c, map.getString("json", "{}")) } } } finally { items.release() }
    }
    fun watchChanges(c: Context, onChange: () -> Unit): android.content.SharedPreferences.OnSharedPreferenceChangeListener =
        android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> onChange() }.also { prefs(c).registerOnSharedPreferenceChangeListener(it) }
    fun unwatch(c: Context, l: android.content.SharedPreferences.OnSharedPreferenceChangeListener) = prefs(c).unregisterOnSharedPreferenceChangeListener(l)

    data class Automation(val id: String, val name: String, val group: String, val enabled: Boolean, val last: String = "", val lastAt: Long = 0)
    private fun prefs(c: Context) = c.getSharedPreferences("autom8", Context.MODE_PRIVATE)
    /** The automations list without "when it last ran": what the tile and the buttons are drawn from. */
    fun automationsShape(json: String?): String = runCatching { val a = JSONArray(json ?: "[]"); (0 until a.length()).joinToString("|") { i -> a.getJSONObject(i).let { "${it.optString("id")}:${it.optString("name")}:${it.optString("group")}:${it.optBoolean("enabled")}" } } }.getOrDefault(json.orEmpty())
    fun saveAutomations(c: Context, json: String) = prefs(c).edit().putString("automations", json).apply()
    fun automations(c: Context): List<Automation> = runCatching {
        val a = JSONArray(prefs(c).getString("automations", "[]"))
        (0 until a.length()).map { a.getJSONObject(it) }.map { Automation(it.getString("id"), it.getString("name"), it.optString("group"), it.optBoolean("enabled"), it.optString("last"), it.optLong("lastAt")) }
    }.getOrDefault(emptyList())
    fun saveConfig(c: Context, json: String) { prefs(c).edit().putString("config", json).apply() }
    fun config(c: Context): JSONObject = runCatching { JSONObject(prefs(c).getString("config", "{}")!!) }.getOrDefault(JSONObject())
    /** Buttons the person named on the phone ("Lights", "Leaving"): pressing one runs "Watch button" automations. */
    fun buttons(c: Context): List<String> = config(c).optJSONArray("buttons")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
}
