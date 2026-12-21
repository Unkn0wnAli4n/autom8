package dev.autom8.runtime

import android.content.Context
import dev.autom8.autom8
import dev.autom8.core.Capability
import dev.autom8.data.Automation
import dev.autom8.data.Json
import dev.autom8.data.UserAddon
import dev.autom8.data.UserAddons

/**
 * Which capability calls change something. The list is of calls that only read: everything else, including any call
 * this list doesn't know (new capabilities, add-on hosts, private extras), counts as having an effect.
 */
object Effects {
    val READ_ONLY: Set<String> = setOf(
        "log.info", "log.debug", "log.warn", "log.error", "json.encode", "json.decode", "events.current",
        "storage.get", "storage.keys", "data.get", "time.now", "time.date", "time.sleep", "context.now",
        "device.battery", "device.connectivity", "device.state", "apps.resolve", "apps.icon", "apps.installed",
        "audio.volume", "audio.ringer", "system.get", "clipboard.get", "media.nowPlaying", "media.art",
        "shizuku.status", "shizuku.identity", "shizuku.getSetting", "secrets.get", "usage.ai",
        "ui.findText", "ui.foreground", "ui.elements", "ui.currentApp", "ui.ocr",
        "recordings.list", "recordings.get", "agentdata.get", "agentdata.list",
        "calendar.events", "calendar.list", "contacts.find", "people.list", "people.get",
        "sensors.list", "sensors.read", "sensors.sample", "sensors.waitFor",
        "addons.get", "addons.list", "automations.self", "automations.list", "gestures.list", "gestures.config", "automations.get", "notifications.list", "alarms.next",
        "vpn.status", "vpn.supported", "location.current", "location.places", "steps.today", "screentime.today",
        "qr.read", "btw.list", "watch.status", "assets.info", "assets.read", "assets.list",
        "messages.read", "messages.current", "sms.read", "memory.history", "needle.enabled", "tts.cloners", "tts.clonedVoices",
    )
    fun hasEffect(path: String) = path !in READ_ONLY

    /** Calls a try answers itself (from its throwaway layer, or by not waiting) even though they don't change anything. */
    val LAYERED = setOf("storage.get", "storage.keys", "data.get", "time.sleep", "log.info", "log.debug", "log.warn", "log.error")

    /** Something believable for a stubbed call to hand back, from what the capability says it returns. */
    fun stub(path: String, returns: String, args: Map<String, Any?>): Any? = when (path) {
        "http.request" -> mapOf("ok" to true, "status" to 200, "body" to "", "data" to emptyMap<String, Any?>())
        "notifications.post" -> mapOf("posted" to true, "id" to 0, "timedOut" to (args["wait"] != null))
        "automations.run" -> mapOf("ok" to true)
        "automations.start" -> mapOf("started" to true)
        "automations.later" -> mapOf("at" to ((args["at"] as? Number)?.toLong() ?: System.currentTimeMillis()))
        "input.ask" -> ((args["choices"] as? Map<*, *>)?.values?.firstOrNull() ?: (args["choices"] as? List<*>)?.firstOrNull())?.toString() ?: ""
        else -> value(returns.trim())
    }
    private fun value(type: String): Any? = when {
        type == "nil" || type.isEmpty() -> null
        type == "boolean" -> true
        type == "number" -> 0
        type == "string" -> ""
        type.startsWith("{") && type.endsWith("}") -> type.removePrefix("{").removeSuffix("}").split(',').mapNotNull { f ->
            val name = f.substringBefore(':').trim().removeSuffix("?"); val t = f.substringAfter(':', "").trim()
            if (name.isEmpty() || !name.all { it.isLetterOrDigit() || it == '_' }) null else name to value(t)
        }.toMap()
        type == "table" || type == "any" || type.startsWith("[") || type.startsWith("list") -> emptyMap<String, Any?>()
        else -> null
    }
}

/** What a run called, kept short: (path, a few of its arguments as text). Recorded while it runs, stored with the run. */
class CallTrace(private val max: Int = 40) {
    val calls = ArrayList<Pair<String, String>>()
    var more = 0
        private set
    fun record(path: String, args: Map<String, Any?>, cap: Capability?) {
        if (path in QUIET) return
        if (calls.size >= max) { more++; return }
        calls += path to summary(args, cap?.parameters?.map { it.name } ?: args.keys.toList())
    }
    fun record(path: String, summary: String) { if (calls.size >= max) more++ else calls += path to summary.take(80) }
    companion object {
        /** Calls that say nothing about what a run did. */
        val QUIET = setOf("log.info", "log.debug", "log.warn", "log.error", "json.encode", "json.decode", "events.current", "time.now", "time.date")

        /** The first two arguments that read well as text, in the order the capability lists them. */
        fun summary(args: Map<String, Any?>, order: List<String>): String {
            val parts = ArrayList<String>(2)
            for (k in order) { val s = render(args[k]) ?: continue; parts += s; if (parts.size == 2) break }
            return parts.joinToString(" · ").take(80)
        }
        fun render(v: Any?): String? = when (v) {
            null -> null
            is String -> v.replace(Regex("\\s+"), " ").trim().take(40).ifEmpty { null }
            is Boolean -> v.toString()
            is Number -> v.toDouble().let { d -> if (d == Math.floor(d) && Math.abs(d) < 1e12) d.toLong().toString() else d.toString() }
            is Map<*, *> -> (v["__symbol"] as? String)?.substringAfterLast('.')
            else -> null
        }
    }
}

/** A try's own world: storage writes land here instead of the database, effects are written down instead of done. */
private val ASSUMED: Map<String, (Map<String, Any?>) -> Map<String, Any?>> = mapOf(
    "battery.changed" to { p -> if (((p["percent"] as? Number)?.toInt() ?: 100) < 50) mapOf("charging" to mapOf("__symbol" to "device.Charging.Discharging")) else emptyMap() },
    "power.connected" to { _ -> mapOf("charging" to mapOf("__symbol" to "device.Charging.Charging")) },
    "power.disconnected" to { _ -> mapOf("charging" to mapOf("__symbol" to "device.Charging.Discharging")) },
)

class TryLayer {
    val storage = HashMap<String, Any?>()
    val shared = HashMap<String, Any?>()
    val addonData = HashMap<String, Any?>()
    val effects = CallTrace(60)
    /** What it would show, in the order it happened, for the simulated phone (same shape as the website's previews). */
    val scene = TryScene()
    val logs = ArrayList<String>()
    /** Access the code used that it hasn't been given yet. */
    val needs = LinkedHashSet<String>()
    var result: String? = null
    /** Calls answered with a stand-in instead of a real answer, in order: a script can trip over one where it would not for real. */
    val pretended = ArrayList<String>()
    /** The trigger and sample event this try is "as if": reads about the same thing agree with it. */
    var asIf: Pair<String, Map<String, Any?>>? = null

    /**
     * A read during a try, made to agree with the sample event: when the read is about what the trigger is about (device.battery
     * for battery.changed, the Wi-Fi for wifi.connected…), fields it shares with the event take the event's values, and
     * [ASSUMED] fills what such an event implies (a low-battery sample is not charging).
     */
    fun read(path: String, value: Any?): Any? {
        val (type, payload) = asIf ?: return value
        val map = value as? Map<*, *> ?: return value
        val topic = type.substringBefore('.').lowercase().let { if (it == "power") "battery" else it }
        if (topic.length < 3 || !path.lowercase().split('.').any { it.contains(topic) }) return value
        val extra = ASSUMED[type]?.invoke(payload).orEmpty()
        val out = LinkedHashMap<String, Any?>(); map.forEach { (k, v) -> out[k.toString()] = v }
        var changed = false
        (extra + payload).forEach { (k, v) -> if (out.containsKey(k) && k != "type" && k != "time") { out[k] = v; changed = true } }
        return if (changed) out else value
    }

    /** Answers a call that has an effect or reads from the layer. */
    fun call(path: String, args: Map<String, Any?>, cap: Capability, read: (String, Map<String, Any?>) -> Any?): Any? {
        fun sym(v: Any?) = (v as? Map<*, *>)?.get("__symbol") as? String ?: v?.toString().orEmpty()
        return when (path) {
            "log.info", "log.debug", "log.warn", "log.error" -> { if (logs.size < 200) logs += (if (args["message"] is String) args["message"].toString() else Json.encode(args["message"])).take(500); null }
            "time.sleep" -> null
            "storage.get" -> { val k = args["key"].toString(); if (storage.containsKey(k)) storage[k] else read(path, args) }
            "storage.keys" -> { @Suppress("UNCHECKED_CAST") val real = (read(path, args) as? List<Any?>).orEmpty().map { it.toString() }; (real + storage.filterValues { it != null }.keys).filter { storage[it] != null || !storage.containsKey(it) }.distinct() }
            "data.get" -> { val k = sym(args["key"]); if (shared.containsKey(k)) shared[k] else read(path, args) }
            else -> {
                effects.record(path, args, cap)
                scene.add(path, args, CallTrace.summary(args, cap.parameters.map { it.name }))
                when (path) {
                    "storage.set" -> { storage[args["key"].toString()] = args["value"]; null }
                    "storage.delete" -> { storage[args["key"].toString()] = null; null }
                    "storage.increment" -> { val k = args["key"].toString(); val now = ((if (storage.containsKey(k)) storage[k] else read("storage.get", mapOf("key" to k))) as? Number)?.toDouble() ?: 0.0
                        (now + ((args["amount"] as? Number)?.toDouble() ?: 0.0)).also { storage[k] = it } }
                    "data.set" -> { shared[sym(args["key"])] = args["value"]; null }
                    "data.increment" -> { val k = sym(args["key"]); val now = ((if (shared.containsKey(k)) shared[k] else read("data.get", mapOf("key" to args["key"]))) as? Number)?.toDouble() ?: 0.0
                        (now + ((args["amount"] as? Number)?.toDouble() ?: 0.0)).also { shared[k] = it } }
                    else -> { pretended += path; Effects.stub(path, cap.returns, args) }
                }
            }
        }
    }

    /** An add-on's own storage (id.data): reads fall through to the real one, writes stay here. */
    fun addonData(id: String, op: String, key: String?, value: Any?, real: () -> Any?): Any? = when (op) {
        "get" -> { val k = "$id/$key"; if (addonData.containsKey(k)) addonData[k] else real() }
        "keys" -> { @Suppress("UNCHECKED_CAST") val base = (real() as? List<Any?>).orEmpty().map { it.toString() }
            (base + addonData.keys.filter { it.startsWith("$id/") && addonData[it] != null }.map { it.removePrefix("$id/") }).filter { addonData["$id/$it"] != null || !addonData.containsKey("$id/$it") }.distinct() }
        "set" -> { effects.record("storage.set", key.orEmpty()); addonData["$id/$key"] = value; null }
        "remove" -> { effects.record("storage.delete", key.orEmpty()); addonData["$id/$key"] = null; null }
        else -> null
    }
}

/**
 * A try as the website's previews describe a run: steps ({kind, line, title, text, …}), the pages it draws over the screen
 * (frames) and when each is up (screen). The simulated phone (assets/sim) plays it.
 */
class TryScene {
    val steps = ArrayList<Map<String, Any?>>()
    val frames = ArrayList<MutableMap<String, Any?>>()
    val screen = ArrayList<MutableMap<String, Any?>>()
    private val overlays = HashMap<String, Int>()
    private var names = 0

    private fun text(args: Map<String, Any?>, vararg keys: String): String? = keys.firstNotNullOfOrNull { k -> args[k]?.let { v -> (v as? Map<*, *>)?.get("__symbol")?.toString()?.substringAfterLast('.') ?: v.toString() }?.takeIf { it.isNotBlank() } }?.take(300)
    private fun num(v: Any?) = (v as? Number)?.toDouble()

    fun add(path: String, args: Map<String, Any?>, summary: String) {
        if (steps.size >= 60) return
        val line = dev.autom8.ui.RunStory.todo(path, summary).replaceFirstChar { it.uppercase() }
        val watch = path.startsWith("watch.")
        val step: MutableMap<String, Any?> = when (path) {
            "notifications.post", "watch.notify" -> mutableMapOf("kind" to "notify", "title" to text(args, "title"), "text" to text(args, "message", "text", "body"),
                "buttons" to (args["actions"] as? List<*>)?.mapNotNull { a -> (a as? Map<*, *>)?.let { it["title"] ?: it["label"] ?: it["text"] }?.toString() ?: a?.toString() }?.take(3))
            "device.toast" -> mutableMapOf("kind" to "toast", "text" to text(args, "text", "message"))
            "device.vibrate", "watch.vibrate" -> {
                val pattern = (args["pattern"] as? List<*>)?.mapNotNull { num(it) } ?: emptyList()
                val ms = if (pattern.isNotEmpty()) pattern.sum() else num(args["milliseconds"]) ?: num(args["ms"]) ?: 300.0
                // On, off, on… in milliseconds.
                val bars = if (pattern.isNotEmpty()) pattern.chunked(2).map { listOf(it[0].toInt(), (it.getOrNull(1) ?: 0.0).toInt(), 100) } else listOf(listOf(ms.toInt(), 0, 100))
                mutableMapOf("kind" to "vibrate", "title" to "Buzzes", "ms" to ms.toInt(), "bars" to bars)
            }
            "tts.speak", "watch.speak" -> mutableMapOf("kind" to "speak", "text" to text(args, "text", "message"))
            "device.flashlight" -> mutableMapOf("kind" to "flash", "text" to if (args["on"] == false || args["state"] == false) "off" else "on")
            "device.edgeLight" -> mutableMapOf("kind" to "edge", "colours" to (args["colors"] as? List<*> ?: args["colours"] as? List<*>)?.map { it.toString() }?.take(4))
            "overlay.effect" -> mutableMapOf("kind" to "effect", "text" to text(args, "effect", "name"), "words" to (args["options"] as? Map<*, *>)?.let { (it["text"] ?: it["emoji"])?.toString()?.take(60) },
                "colour" to (args["options"] as? Map<*, *>)?.let { (it["color"] ?: it["colour"])?.toString() })
            "phone.call" -> mutableMapOf("kind" to "call", "to" to text(args, "to", "number", "contact"))
            "messages.sendTo", "messages.send", "messages.reply", "sms.send", "sms.sendTo", "whatsapp.sendTo" -> mutableMapOf("kind" to "message", "to" to text(args, "to", "contact", "chat", "number"),
                "text" to text(args, "text", "message"), "via" to when { path.startsWith("sms") -> "SMS"; path.startsWith("whatsapp") -> "WhatsApp"; else -> null })
            "email.send" -> mutableMapOf("kind" to "email", "to" to text(args, "to"), "subject" to text(args, "subject"), "text" to text(args, "text", "body"))
            "input.ask" -> mutableMapOf("kind" to "ask", "text" to text(args, "question", "prompt", "title", "message"))
            "apps.launch" -> mutableMapOf("kind" to "open", "text" to text(args, "app", "name"))
            "sound.play", "audio.play", "media.play" -> mutableMapOf("kind" to "sound", "text" to text(args, "name", "sound", "asset", "file"))
            "overlay.show", "render.show" -> draw(args, path == "render.show") ?: mutableMapOf("kind" to "do")
            "overlay.send" -> { overlays[text(args, "id").orEmpty()]?.let { n -> @Suppress("UNCHECKED_CAST") (frames[n]["sends"] as MutableList<String>).add(dev.autom8.data.Json.encode(args["data"]).take(8000)) }; mutableMapOf("kind" to "redraw") }
            "overlay.close" -> { val id = text(args, "id"); (if (id == null) overlays.values.toList() else listOfNotNull(overlays.remove(id))).forEach { n -> screen.filter { it["frame"] == n && it["gone"] == null }.forEach { it["gone"] = steps.size + 1 } }; if (id == null) overlays.clear(); mutableMapOf("kind" to "undraw") }
            else -> mutableMapOf("kind" to "do")
        }
        if (watch) step["device"] = "watch"
        step["line"] = line
        steps += step.filterValues { it != null }
    }

    /** A page drawn over the screen, sized as the website sizes it: a phone 360 points wide, three pixels to the point. */
    private fun draw(args: Map<String, Any?>, full: Boolean): MutableMap<String, Any?>? {
        val html = args["html"]?.toString(); val script = args["script"]?.toString()
        if (html.isNullOrBlank() && script.isNullOrBlank()) return null
        val f = mutableMapOf<String, Any?>("html" to html.orEmpty().take(200_000), "script" to script.orEmpty().take(200_000), "sends" to mutableListOf<String>())
        if (!full && args["area"]?.toString() == "camera") {
            val pad = num(args["padding"])?.toInt()?.coerceIn(-300, 400) ?: 12
            val w = num(args["width"]); val h = num(args["height"])
            if (w != null && h != null) f += mapOf("area" to "camera", "fit" to "box", "w" to maxOf(3, w.toInt().coerceIn(8, 2000) / 3), "h" to maxOf(3, h.toInt().coerceIn(8, 2000) / 3), "lift" to maxOf(0, (37 + pad) / 3))
            else { val side = num(args["size"])?.toInt()?.coerceIn(8, 1200) ?: (2 * (37 + pad)).coerceIn(8, 1200); val d = maxOf(3, Math.round(side / 3.0).toInt()); f += mapOf("area" to "camera", "fit" to "hole", "w" to d, "h" to d, "lift" to 0) }
            val big = maxOf(f["w"] as Int, f["h"] as Int); f["zoom"] = if (big <= 70) 3 else if (big <= 110) 2 else 0
        } else f += mapOf("area" to "screen", "fit" to "full", "w" to 360, "h" to 780, "lift" to 0, "zoom" to 0)
        if (frames.size >= 20) return null
        val id = text(args, "id") ?: "overlay-${++names}"
        overlays[id]?.let { old -> screen.filter { it["frame"] == old && it["gone"] == null }.forEach { it["gone"] = steps.size + 1 } }
        frames += f; val n = frames.lastIndex; overlays[id] = n
        screen += mutableMapOf("frame" to n, "at" to steps.size + 1, "gone" to null)
        return mutableMapOf("kind" to "draw", "area" to f["area"])
    }

    fun json(label: String): Map<String, Any?> = mapOf("kind" to "trigger", "label" to label, "steps" to steps, "screen" to screen.map { it.filterValues { v -> v != null } })
}

/** Running an automation or add-on once with nothing done for real, to see what it would do. */
object TryMode {
    private val ACTION = Regex("(post|send|sendTo|reply|call|answer|hangUp|set[A-Z]?\\w*|delete|remove|clear|create|add|launch|open\\w*|close|speak|say|toast|tap|type\\w*|swipe|press|vibrate|buzz|notify|play|pause|resume|next|previous|skip|stop|write|save|request|download|upload|share|show|flash|ring|record\\w*|enable|disable|toggle|turn\\w*)")

    /** One tried script: what it would do, what it was tried with, and how it ended. */
    data class Outcome(val name: String, val trigger: String, val event: Map<String, Any?>, val effects: List<Pair<String, String>>, val more: Int,
                       val logs: List<String>, val needs: Set<String>, val result: String?, val error: String?,
                       /** What the code can also do (it calls these somewhere) that this try didn't reach: a notification only when the battery is low, say. */
                       val could: List<String> = emptyList(), val scene: TryScene? = null,
                       /** Set instead of [error] when the try stopped for a reason of its own (a stand-in answer, its time limit), not a fault in the script. */
                       val cut: String? = null)

    /** Lua errors from using a value that isn't what the code expected: what a stand-in answer causes. */
    private val MISUSE = Regex("attempt to (index|call|compare|perform arithmetic on|concatenate|get length of|perform bitwise operation on)|bad argument|number has no integer representation")
    private const val TRY_LIMIT = 30_000L

    fun run(context: Context, a: Automation, type: String, payload: Map<String, Any?>, timeoutMillis: Long = TRY_LIMIT, library: String = ""): Outcome {
        val app = context.autom8
        val registry = app.refreshRegistry()
        val event = Scheduler.event(context, type, payload)
        val layer = TryLayer().also { it.asIf = type to payload }
        val engine = LuaEngine(context, app.db, registry, app.secrets).also { it.trial = layer; it.capture = { r -> layer.result = r } }
        val limit = minOf(timeoutMillis, a.timeoutSeconds * 1000L)
        var raw: String? = null
        var error = try { engine.execute(a, "try-" + java.util.UUID.randomUUID(), event, timeoutMillis = limit); null }
            catch (e: Exception) { raw = e.message ?: e.javaClass.simpleName; friendlyError(app.secrets.redact(raw)) }
        var cut: String? = null
        if (error != null) {
            val line = Regex("Line (\\d+)").find(error)?.groupValues?.get(1)
            val at = line?.let { " (line $it)" }.orEmpty()
            when {
                // Stopped by the try's own limit, shorter than the script's: for real it has longer.
                raw!!.contains("Execution timeout") && limit < a.timeoutSeconds * 1000L ->
                    cut = "The test stops after ${limit / 1000} seconds, and it was still going$at. For real it can run for up to ${a.timeoutSeconds} seconds."
                MISUSE.containsMatchIn(raw!!) && layer.pretended.isNotEmpty() -> {
                    val what = dev.autom8.ui.RunStory.todo(layer.pretended.last(), "")
                    cut = "The test went as far as it could$at. It doesn't really $what, so it only had a stand-in answer to work with. For real it gets the actual answer and carries on."
                }
            }
            if (cut != null) error = null
        }
        val done = layer.effects.calls.map { it.first }.toSet(); val source = a.source + "\n" + library
        // Only plain actions (sending, showing, changing, opening…): not reads the read-only list doesn't know, nor add-on functions.
        val addons = UserAddons.all(app.db).map { it.id }.toSet()
        val could = registry.capabilities().map { it.path }.filter { p -> p != "events.on" && p.substringBefore('.') !in addons && Effects.hasEffect(p) && p !in Effects.LAYERED && p !in done &&
            ACTION.matches(p.substringAfterLast('.')) && dev.autom8.ui.uses(source, p) }.take(8)
        return Outcome(a.name, type, payload, layer.effects.calls.toList(), layer.effects.more, layer.logs.toList(), layer.needs.toSet(), layer.result, error, could, layer.scene, cut)
    }

    /** An add-on: its start function, then each script it runs by itself, each with a sample event ([payload]). */
    fun addon(context: Context, a: UserAddon, payload: (Automation) -> Map<String, Any?>): List<Outcome> {
        val db = context.autom8.db
        val out = ArrayList<Outcome>()
        UserAddons.library(db, a)?.takeIf { UserAddons.has(db, a, "start") }?.let { lib ->
            out += run(context, lib.copy(name = "${a.name} · start", source = "return ${a.id}.start()", grants = lib.grants + a.access), "manual", emptyMap(), library = lib.source)
        }
        val lib = UserAddons.library(db, a)?.source.orEmpty()
        a.automations.mapNotNull { db.automation(it) }.forEach { x -> out += run(context, x.copy(grants = x.grants + a.access), x.trigger, payload(x), library = lib) }
        return out
    }
}
