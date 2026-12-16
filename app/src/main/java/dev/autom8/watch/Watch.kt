package dev.autom8.watch

import android.content.Context
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.CapabilityInfo
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import dev.autom8.autom8
import dev.autom8.runtime.Scheduler
import dev.autom8.runtime.TriggerOptions
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * The phone's side of the watch link (the Autom8 app on a Wear OS watch). Small JSON messages each way over the
 * watch's own connection:
 *   to the watch: buzz, show a message, ask a question, speak, measure heart rate, find it; plus two things it keeps:
 *     the list of automations, and which sensors the automations here need it to watch.
 *   from the watch: "run this automation", button presses, and sensor events (on / off the wrist, shake, heart rate,
 *     steps, battery), which become triggers.
 * Nothing here runs on the main thread.
 */
object Watch {
    private const val WATCH = "autom8_watch"
    private val waiting = ConcurrentHashMap<String, CompletableFuture<JSONObject>>()

    private fun nodes(context: Context) = runCatching { Tasks.await(Wearable.getCapabilityClient(context).getCapability(WATCH, CapabilityClient.FILTER_REACHABLE), 6, TimeUnit.SECONDS).nodes.toList() }.getOrDefault(emptyList())
    /** Whether a watch with the Autom8 watch app can be reached right now. */
    fun connected(context: Context) = nodes(context).isNotEmpty()

    fun send(context: Context, path: String, data: JSONObject = JSONObject()): Boolean {
        val n = nodes(context); if (n.isEmpty()) return false
        val text = data.toString()
        return n.map { node -> runCatching { Tasks.await(Wearable.getMessageClient(context).sendMessage(node.id, "/a8/$path", text.toByteArray()), 8, TimeUnit.SECONDS); true }
            .onFailure { android.util.Log.w("Autom8Watch", "sending $path failed: ${it.message}") }.getOrDefault(false) }.any { it }
    }
    /** An answer to the watch: in pieces when it's too long for one message (the watch puts them back together). */
    fun reply(context: Context, o: JSONObject): Boolean {
        val text = o.toString(); val size = 60_000
        if (text.length <= size) return send(context, "reply", o)
        val id = o.optString("id"); val parts = text.chunked(size)
        return parts.withIndex().all { (i, part) -> send(context, "piece", JSONObject().put("id", id).put("i", i).put("of", parts.size).put("data", part)) }
    }
    /** Sends and waits for the watch's answer to it. Null when the watch can't be reached or doesn't answer in time. */
    fun request(context: Context, path: String, data: JSONObject, seconds: Long, check: () -> Unit = {}): JSONObject? {
        val id = java.util.UUID.randomUUID().toString().take(12)
        val f = CompletableFuture<JSONObject>(); waiting[id] = f
        try {
            if (!send(context, path, data.put("id", id))) error("The watch isn't reachable (is it on, nearby, and is Autom8 installed on it?)")
            val end = System.currentTimeMillis() + seconds * 1000
            while (System.currentTimeMillis() < end) { check(); runCatching { return f.get(400, TimeUnit.MILLISECONDS) } }
            return null
        } finally { waiting.remove(id) }
    }

    // ------------------------------------------------------------ What the watch keeps: automations, and what to watch for

    private fun used(context: Context, vararg t: String) = TriggerOptions.using(context, *t)
    /** Buttons to show on the watch: the names used by "Watch button" automations. */
    fun buttons(context: Context) = used(context, "watch.button").map { TriggerOptions.text(TriggerOptions.get(context, it.optionsId), "button") }.filter { it.isNotBlank() }.distinct()
    /** Whether anything here uses the watch at all: until then nothing is sent to it. */
    private fun wanted(context: Context) = context.autom8.db.get("engine", "watch.status") != null

    @Volatile private var lastSync = ""
    @Volatile private var lastShape = ""
    @Volatile private var lastPush = 0L
    /** Sends the watch the automations and the sensors to watch, when either changed (cheap to call often). */
    fun sync(context: Context, force: Boolean = false) {
        if (!force && !wanted(context)) return
        val db = context.autom8.db
        val list = db.automations().filter { !dev.autom8.runtime.Modules.isModule(it) && it.id !in dev.autom8.data.UserAddons.hidden(db) }.sortedWith(compareByDescending<dev.autom8.data.Automation> { it.enabled }.thenBy { it.name.lowercase() }).take(40)
        // With how each one's last run went, so the watch can say "failed last time" before you tap it.
        val runs = runCatching { db.runs() }.getOrDefault(emptyList())
        val automations = JSONArray(list.map { a -> val last = runs.firstOrNull { it.automationId == a.id && it.state != "running" }
            JSONObject().put("id", a.id).put("name", a.name).put("group", a.group).put("enabled", a.enabled).put("last", last?.state ?: "").put("lastAt", last?.started ?: 0) }).toString()
        val st = (db.get("engine", "watch.status") as? Map<*, *>).orEmpty()
        val low = ((st["battery"] as? Number)?.toInt() ?: 100) < 15 && st["charging"] != true
        val config = JSONObject().put("wrist", used(context, "watch.onWrist", "watch.offWrist").isNotEmpty()).put("shake", used(context, "watch.shake").isNotEmpty())
            .put("battery", used(context, "watch.battery", "watch.charging", "watch.unplugged").isNotEmpty()).put("heartRate", used(context, "watch.heartRate").isNotEmpty())
            .put("steps", used(context, "watch.steps").isNotEmpty()).put("saving", low).put("buttons", JSONArray(buttons(context))).put("assistant", "Autom8").put("live", runCatching { dev.autom8.live.LivePages.watchName(context) }.getOrNull() ?: "")
            // Kept for watch apps that expect them: nothing else is asked of the watch.
            .put("health", false).put("healthLive", JSONArray()).put("flick", false).put("leftBehind", false).put("assistantOn", false)
            .apply { tapTime(context)?.takeIf { !low }?.let { put("tapTime", it) } }.toString()
        val stamp = automations + config
        if (!force && stamp == lastSync) return
        // A new, renamed or switched automation, or a setting, goes across at once. "It last ran at…" on its own waits:
        // every run of every automation would otherwise wake the watch's radio.
        val shape = list.joinToString("|") { "${it.id}:${it.name}:${it.group}:${it.enabled}" } + config
        val now = System.currentTimeMillis()
        if (!force && shape == lastShape && now - lastPush < 15 * 60_000L) return
        val urgent = force || shape != lastShape
        runCatching {
            val data = Wearable.getDataClient(context)
            Tasks.await(data.putDataItem(PutDataMapRequest.create("/a8/automations").apply { dataMap.putString("json", automations); if (force) dataMap.putLong("at", System.currentTimeMillis()) }.asPutDataRequest().let { if (urgent) it.setUrgent() else it }), 8, TimeUnit.SECONDS)
            Tasks.await(data.putDataItem(PutDataMapRequest.create("/a8/config").apply { dataMap.putString("json", config); if (force) dataMap.putLong("at", System.currentTimeMillis()) }.asPutDataRequest().let { if (urgent) it.setUrgent() else it }), 8, TimeUnit.SECONDS)
            lastSync = stamp; lastShape = shape; lastPush = now
        }
    }

    /** From the engine's regular tick: keeps the watch's copy of the automations and buttons current. */
    fun tick(context: Context) { sync(context); runCatching { WatchUpdate.tick(context) } }

    // ------------------------------------------------------------ The watch's state

    /** What the watch last said about itself (battery, on wrist, heart rate, steps), with whether it's reachable now. */
    fun status(context: Context, ask: Boolean = true): Map<String, Any?> {
        val fresh = if (ask) runCatching { request(context, "status", JSONObject(), 6) }.getOrNull() else null
        if (fresh != null) context.autom8.db.set("engine", "watch.status", dev.autom8.data.Json.decode(fresh.toString()))
        val m = (context.autom8.db.get("engine", "watch.status") as? Map<*, *>).orEmpty().entries.associate { it.key.toString() to it.value }
        return m - "id" + mapOf("connected" to (fresh != null || (ask && connected(context))))
    }

    // ------------------------------------------------------------ From the watch

    fun received(context: Context, path: String, o: JSONObject) {
        when (path) {
            "answer", "measured", "status" -> { if (path == "status") context.autom8.db.set("engine", "watch.status", dev.autom8.data.Json.decode(o.toString())); waiting[o.optString("id")]?.complete(o) }
            "hello" -> { context.autom8.db.set("engine", "watch.status", dev.autom8.data.Json.decode(o.toString())); sync(context, force = true); runCatching { WatchUpdate.check(context) } }
            "updateState" -> WatchUpdate.note(context, o.optString("state"), o.optString("detail"), o.optLong("version"))
            "run" -> send(context, "reply", JSONObject().put("id", o.optString("id")).put("text", run(context, o.optString("automation"))))
            "cancel" -> { runCatching { Scheduler.cancel(context, o.optString("automation")) }; send(context, "reply", JSONObject().put("id", o.optString("id")).put("text", "Stopped")) }
            "stop" -> { runCatching { context.autom8.db.runs().filter { it.state == "running" }.forEach { Scheduler.cancel(context, it.automationId) } }; send(context, "reply", JSONObject().put("id", o.optString("id")).put("text", "Everything is stopped")) }
            "event" -> event(context, o)
            // A live conversation held on the watch: it asks what to start with, the phone runs the tools it calls and keeps what was said.
            "livePage" -> Thread { reply(context, dev.autom8.live.LivePages.watchSession(context).put("id", o.optString("id"))) }.start()
            "liveTool" -> Thread { reply(context, JSONObject().put("id", o.optString("id")).put("text", dev.autom8.live.LivePages.watchTool(context, o))) }.start()
            "liveTurn" -> Thread { dev.autom8.live.LivePages.watchTurn(context, o) }.start()
            // Something a newer watch app asks for that this app doesn't do: say so, so the watch doesn't wait.
            else -> if (o.has("id")) send(context, "reply", JSONObject().put("id", o.optString("id")).put("text", "This phone's Autom8 can't do that."))
        }
    }

    private fun event(context: Context, o: JSONObject) {
        val db = context.autom8.db
        fun note(k: String, v: Any?) { val m = (db.get("engine", "watch.status") as? Map<*, *>).orEmpty().entries.associate { it.key.toString() to it.value }; db.set("engine", "watch.status", m + (k to v) + ("time" to System.currentTimeMillis())) }
        when (o.optString("type")) {
            "onWrist" -> { note("onWrist", true); Scheduler.dispatch(context, "watch.onWrist") }
            "offWrist" -> { note("onWrist", false); Scheduler.dispatch(context, "watch.offWrist") }
            "shake" -> Scheduler.dispatch(context, "watch.shake", mapOf("force" to o.optDouble("force")))
            "button" -> Scheduler.dispatch(context, "watch.button", mapOf("button" to o.optString("button")))
            "charging" -> { note("charging", true); Scheduler.dispatch(context, "watch.charging", mapOf("percent" to o.optInt("percent"))) }
            "unplugged" -> { note("charging", false); Scheduler.dispatch(context, "watch.unplugged", mapOf("percent" to o.optInt("percent"))) }
            "battery" -> { val pct = o.optInt("percent"); note("battery", pct)
                // "Battery below X": once each time it drops under the line (not on every percent after that).
                for (a in used(context, "watch.battery")) { val below = TriggerOptions.num(TriggerOptions.get(context, a.optionsId), "below", 20.0).toInt(); val key = "watchbattery.${a.optionsId}"
                    val under = pct <= below && !o.optBoolean("charging"); val was = db.get("trigger_state", key) == true
                    if (under && !was) TriggerOptions.fire(context, a, "watch.battery", mapOf("percent" to pct, "below" to below))
                    db.set("trigger_state", key, under) } }
            "heartRate" -> { val bpm = o.optInt("bpm"); note("heartRate", bpm); note("heartRateAt", System.currentTimeMillis());
                // "Heart rate above / below X": when it crosses into the range (it has to leave it before it can fire again).
                for (a in used(context, "watch.heartRate")) { val opt = TriggerOptions.get(context, a.optionsId); val above = TriggerOptions.num(opt, "above", 0.0); val below = TriggerOptions.num(opt, "below", 0.0)
                    val inside = (above > 0 && bpm > above) || (below > 0 && bpm < below); val key = "watchhr.${a.optionsId}"; val was = db.get("trigger_state", key) == true
                    if (inside && !was) TriggerOptions.fire(context, a, "watch.heartRate", mapOf("bpm" to bpm))
                    db.set("trigger_state", key, inside) } }
        }
    }

    private fun run(context: Context, id: String): String {
        val db = context.autom8.db
        val a = db.automation(id) ?: return "That automation isn't on the phone any more."
        val before = db.runs().firstOrNull { it.automationId == id }?.id
        Scheduler.enqueue(context, a)
        val end = System.currentTimeMillis() + 25_000
        while (System.currentTimeMillis() < end) {
            Thread.sleep(400)
            val r = db.runs().firstOrNull { it.automationId == id } ?: continue
            if (r.id == before || r.state == "running") continue
            val result = db.logs(r.id).lastOrNull { it.level == "RESULT" }?.message
            return when (r.state) { "succeeded" -> result?.take(300) ?: "${a.name}: done"; "cancelled" -> "${a.name} was cancelled"; else -> "${a.name} failed: ${r.error.take(160)}" }
        }
        return "${a.name} is running; check the phone for the result."
    }

    // ------------------------------------------------------------ For scripts (watch.*)

    private fun list(v: Any?): List<Any?> = (v as? Map<*, *>)?.entries?.sortedBy { (it.key as? Number)?.toInt() ?: 0 }?.map { it.value } ?: (v as? List<*>) ?: emptyList()
    private fun need(ok: Boolean) { check(ok) { "The watch isn't reachable (is it on and nearby, with Autom8 installed on it?)" } }

    /**
     * The time buzzed on the wrist when the watch is lifted: the settings an add-on gave with watch.tapTime(), as they go
     * to the watch. They only count while that add-on is still installed and switched on.
     */
    private fun tapTime(context: Context): JSONObject? {
        val m = context.autom8.db.get("settings", "watch.tapTime") as? Map<*, *> ?: return null
        if (m["on"] != true) return null
        val owner = m["owner"]?.toString().orEmpty()
        if (owner.isNotBlank() && dev.autom8.data.UserAddons.get(context.autom8.db, owner)?.on != true) return null
        return dev.autom8.data.Json.wrap(m) as? JSONObject
    }
    fun tapTime(context: Context, args: Map<*, *>, owner: String?): Map<String, Any?> {
        val settings = (args["settings"] as? Map<*, *>).orEmpty().entries.associate { it.key.toString() to it.value }
        val stored = if (args.containsKey("settings")) (settings + mapOf("owner" to (owner ?: ""))).also { context.autom8.db.set("settings", "watch.tapTime", it) }
            else (context.autom8.db.get("settings", "watch.tapTime") as? Map<*, *>).orEmpty().entries.associate { it.key.toString() to it.value }
        if (args.containsKey("settings")) Thread { runCatching { sync(context, force = true) } }.start()
        var buzzed = false
        if (args["test"] == true) {
            val o = JSONObject().put("settings", dev.autom8.data.Json.wrap(stored))
            (args["hour"] as? Number)?.let { o.put("hour", it.toInt()) }; (args["minute"] as? Number)?.let { o.put("minute", it.toInt()) }
            need(send(context, "taptime", o)); buzzed = true
        }
        val st = (context.autom8.db.get("engine", "watch.status") as? Map<*, *>).orEmpty()
        return mapOf("on" to (stored["on"] == true), "buzzed" to buzzed, "liftBy" to st["liftBy"], "lift" to st["lift"], "supported" to (st["canUpdate"] == true), "binary" to (st["tapBinary"] == true))
    }
    fun vibrate(context: Context, args: Map<*, *>): Map<String, Any?> {
        val o = JSONObject(); val p = list(args["pattern"]).mapNotNull { (it as? Number)?.toLong() }
        if (p.isNotEmpty()) o.put("pattern", JSONArray(p)) else o.put("ms", (args["milliseconds"] as? Number)?.toLong() ?: 350)
        need(send(context, "vibrate", o)); return mapOf("vibrated" to true)
    }
    fun notify(context: Context, args: Map<*, *>): Map<String, Any?> {
        need(send(context, "notify", JSONObject().put("title", args["title"]?.toString().orEmpty()).put("text", args["text"]?.toString().orEmpty()).put("seconds", (args["seconds"] as? Number)?.toInt() ?: 12).put("vibrate", args["vibrate"] != false)))
        return mapOf("shown" to true)
    }
    fun ask(context: Context, args: Map<*, *>, check: () -> Unit): Map<String, Any?> {
        val choices = list(args["choices"]).map { it.toString() }.take(4).ifEmpty { listOf("Yes", "No") }
        val seconds = ((args["timeout"] as? Number)?.toLong() ?: 60).coerceIn(5, 600)
        val r = request(context, "ask", JSONObject().put("prompt", args["prompt"]?.toString().orEmpty()).put("title", args["title"]?.toString().orEmpty()).put("choices", JSONArray(choices)).put("seconds", seconds), seconds + 5, check)
        val choice = r?.optString("choice")?.takeIf { !r.isNull("choice") && it.isNotBlank() }
        return mapOf("choice" to choice, "index" to choice?.let { choices.indexOf(it) + 1 }, "timedOut" to (choice == null))
    }
    fun speak(context: Context, text: String): Map<String, Any?> { need(send(context, "speak", JSONObject().put("text", text.take(900)))); return mapOf("spoken" to true) }
    fun find(context: Context): Map<String, Any?> { need(send(context, "find", JSONObject())); return mapOf("ringing" to true) }
    fun heartRate(context: Context, check: () -> Unit): Map<String, Any?> {
        val r = request(context, "measure", JSONObject(), 36, check) ?: error("The watch didn't answer in time")
        if (r.isNull("bpm")) error(r.optString("error").ifBlank { "No heart-rate reading" })
        return mapOf("bpm" to r.optInt("bpm"), "time" to System.currentTimeMillis())
    }

}

/** Receives everything the watch sends. */
class WatchListener : WearableListenerService() {
    override fun onMessageReceived(e: MessageEvent) {
        val o = runCatching { JSONObject(String(e.data)) }.getOrDefault(JSONObject())
        val path = e.path.removePrefix("/a8/"); val app = applicationContext
        // Answers must come back at once; everything else (running things) takes as long as it takes.
        if (path in setOf("answer", "measured", "status")) Watch.received(app, path, o)
        else Thread({ runCatching { Watch.received(app, path, o) }.onFailure { android.util.Log.w("Autom8Watch", "$path failed: ${it.message}") } }, "watch-$path").start()
    }
    /** The watch is fetching the watch app this phone carries. */
    override fun onChannelOpened(channel: com.google.android.gms.wearable.ChannelClient.Channel) {
        if (channel.path.startsWith("/a8/apk/")) WatchUpdate.serve(applicationContext, channel)
        else runCatching { Wearable.getChannelClient(applicationContext).close(channel) }
    }
    override fun onCapabilityChanged(info: CapabilityInfo) {
        val app = applicationContext; val here = info.nodes.isNotEmpty()
        val was = app.autom8.db.get("engine", "watch.reachable") as? Boolean
        app.autom8.db.set("engine", "watch.reachable", here)
        if (was != here) Thread { if (was != null) Scheduler.dispatch(app, if (here) "watch.connected" else "watch.disconnected"); if (here) { Watch.sync(app, force = true); runCatching { Watch.status(app); WatchUpdate.check(app) } } }.start()
    }
}
