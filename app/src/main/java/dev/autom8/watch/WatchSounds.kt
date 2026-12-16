package dev.autom8.watch

import android.content.Context
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.Asset
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import dev.autom8.autom8
import dev.autom8.data.resolve
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Buzzes and sounds played on the watch, described entirely by the automation or add-on that asks (see the watch's
 * Sound for the format): a line of symbols and what each symbol is. The watch only plays what it is given, so a new
 * rhythm, code or sound never needs a new watch app.
 *
 * A sound can be a sound file, written {clip = assets.Name}. Before anything goes to the watch such a reference is
 * swapped for the file's SHA-256, and the file joins the "/a8/sounds" data item, which carries it across once and keeps
 * it there for as long as something still uses it.
 */
object WatchSounds {
    private const val CLIP_MAX = 2L * 1024 * 1024
    private const val ALL_MAX = 8L * 1024 * 1024
    private const val KEEP_MS = 30L * 24 * 3600 * 1000
    private const val KEY = "watch.clips"
    private val HASH = Regex("[0-9a-f]{64}")

    private fun dir(context: Context) = File(context.filesDir, "watch-sounds").apply { mkdirs() }
    /** Where a prepared sound file is kept (by its hash), for playing it on the phone too. */
    fun file(context: Context, hash: String) = File(dir(context), hash)

    /** A copy of [value] with every {clip = asset} turned into {clip = hash}; the files are made ready to cross. */
    fun prepare(context: Context, registry: dev.autom8.core.Registry, value: Any?): Any? {
        val used = LinkedHashSet<String>()
        fun walk(v: Any?): Any? = when (v) {
            is Map<*, *> -> v.entries.associate { (k, x) ->
                k.toString() to (if (k == "clip" && !(x is String && HASH.matches(x))) clip(context, registry, x).also { used += it } else walk(x)).also { if (k == "clip" && x is String && HASH.matches(x)) used += x }
            }
            is List<*> -> v.map { walk(it) }
            else -> v
        }
        val out = walk(value)
        if (used.isNotEmpty()) remember(context, used)
        return out
    }

    /** watch.tapTime's arguments, with any sound files in its settings made ready. */
    fun prepareTapTime(context: Context, registry: dev.autom8.core.Registry, args: Map<*, *>): Map<*, *> =
        if (args["settings"] is Map<*, *>) args + mapOf("settings" to prepare(context, registry, args["settings"])) else args

    private fun clip(context: Context, registry: dev.autom8.core.Registry, ref: Any?): String {
        val store = context.autom8.assets; val a = store.resolve(registry, ref)
        require(a.kind == "audio" || a.mime.startsWith("audio/")) { "${a.name} isn't a sound" }
        val f = store.file(a)
        require(f.length() in 1..CLIP_MAX) { "${a.name} is too big for the watch: a sound for it can be 2 MB at most" }
        val bytes = f.readBytes()
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val keep = File(dir(context), hash); if (!keep.isFile) keep.writeBytes(bytes)
        return hash
    }

    /** Marks clips as used now and, if the set the watch should hold changed, sends it the new set. */
    private fun remember(context: Context, used: Set<String>) {
        val db = context.autom8.db; val now = System.currentTimeMillis()
        val was = (db.get("settings", KEY) as? Map<*, *>).orEmpty().entries.associate { it.key.toString() to ((it.value as? Number)?.toLong() ?: 0L) }
        val next = was + used.associateWith { now }
        db.set("settings", KEY, next)
        if (used.any { it !in was }) { push(context); pushedAt = now }
    }
    @Volatile private var pushedAt = 0L

    /**
     * Sends the watch every clip still in use: those in the time-on-the-wrist settings, and others used in the last 30
     * days, newest first, up to 8 MB together.
     */
    fun push(context: Context) = runCatching {
        val db = context.autom8.db; val now = System.currentTimeMillis()
        val inSettings = HASH.findAll((db.get("settings", "watch.tapTime") as? Map<*, *>)?.toString().orEmpty()).map { it.value }.toSet()
        val all = (db.get("settings", KEY) as? Map<*, *>).orEmpty().entries.associate { it.key.toString() to ((it.value as? Number)?.toLong() ?: 0L) }
        var total = 0L
        val keep = all.entries.filter { (h, at) -> File(dir(context), h).isFile && (h in inSettings || now - at < KEEP_MS) }
            .sortedWith(compareByDescending<Map.Entry<String, Long>> { it.key in inSettings }.thenByDescending { it.value })
            .filter { (h) -> val n = File(dir(context), h).length(); (total + n <= ALL_MAX).also { if (it) total += n } }
            .associate { it.key to it.value }
        db.set("settings", KEY, keep)
        dir(context).listFiles()?.forEach { if (it.name !in keep) it.delete() }
        val req = PutDataMapRequest.create("/a8/sounds").apply {
            keep.keys.forEach { h -> dataMap.putAsset("c_$h", Asset.createFromBytes(File(dir(context), h).readBytes())) }
        }.asPutDataRequest().setUrgent()
        Tasks.await(Wearable.getDataClient(context).putDataItem(req), 30, TimeUnit.SECONDS)
    }

    /** watch.play(): buzzes and sounds a score on the watch now. */
    fun play(context: Context, registry: dev.autom8.core.Registry, args: Map<*, *>): Map<String, Any?> {
        val code = args["code"]?.toString().orEmpty()
        require(code.isNotEmpty()) { "Give code: a line of symbols, such as \"0a1b1\"" }
        val symbols = args["symbols"] as? Map<*, *> ?: error("Give symbols: what each symbol in the code is, such as {[\"0\"] = {ms = 60, buzz = 45}}")
        var version = ((context.autom8.db.get("engine", "watch.status") as? Map<*, *>)?.get("play") as? Number)?.toInt() ?: 0
        if (version < 1) { val st = Watch.status(context)
            check(st["connected"] == true) { "The watch isn't reachable (is it on and nearby, with Autom8 installed on it?)" }
            version = (st["play"] as? Number)?.toInt() ?: 0 }
        check(version >= 1) { "Autom8 on the watch is too old to play this. Update it under Settings, Updates." }
        val o = JSONObject().put("code", code).put("symbols", dev.autom8.data.Json.wrap(prepare(context, registry, symbols)))
            .put("strength", (args["strength"] as? Number)?.toInt() ?: 100).put("volume", (args["volume"] as? Number)?.toInt() ?: 60)
            .put("sound", args["sound"] != false).put("stopWhenLowered", args["stopWhenLowered"] == true)
        check(o.toString().length < 90_000) { "That's too much to send to the watch at once" }
        // A sound file sent a moment ago may still be crossing: a little time for it to land first.
        (pushedAt + 2_000 - System.currentTimeMillis()).takeIf { it > 0 }?.let { Thread.sleep(it) }
        check(Watch.send(context, "play", o)) { "The watch isn't reachable (is it on and nearby, with Autom8 installed on it?)" }
        return mapOf("played" to true)
    }
}
