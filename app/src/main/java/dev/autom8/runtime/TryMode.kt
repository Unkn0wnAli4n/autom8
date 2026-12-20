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
        "messages.read", "messages.current", "sms.read", "memory.history", "needle.enabled",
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
class TryLayer {
    val storage = HashMap<String, Any?>()
    val shared = HashMap<String, Any?>()
    val addonData = HashMap<String, Any?>()
    val effects = CallTrace(60)
    val logs = ArrayList<String>()
    /** Access the code used that it hasn't been given yet. */
    val needs = LinkedHashSet<String>()
    var result: String? = null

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
                when (path) {
                    "storage.set" -> { storage[args["key"].toString()] = args["value"]; null }
                    "storage.delete" -> { storage[args["key"].toString()] = null; null }
                    "storage.increment" -> { val k = args["key"].toString(); val now = ((if (storage.containsKey(k)) storage[k] else read("storage.get", mapOf("key" to k))) as? Number)?.toDouble() ?: 0.0
                        (now + ((args["amount"] as? Number)?.toDouble() ?: 0.0)).also { storage[k] = it } }
                    "data.set" -> { shared[sym(args["key"])] = args["value"]; null }
                    "data.increment" -> { val k = sym(args["key"]); val now = ((if (shared.containsKey(k)) shared[k] else read("data.get", mapOf("key" to args["key"]))) as? Number)?.toDouble() ?: 0.0
                        (now + ((args["amount"] as? Number)?.toDouble() ?: 0.0)).also { shared[k] = it } }
                    else -> Effects.stub(path, cap.returns, args)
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

/** Running an automation or add-on once with nothing done for real, to see what it would do. */
object TryMode {
    private val ACTION = Regex("(post|send|sendTo|reply|call|answer|hangUp|set[A-Z]?\\w*|delete|remove|clear|create|add|launch|open\\w*|close|speak|say|toast|tap|type\\w*|swipe|press|vibrate|buzz|notify|play|pause|resume|next|previous|skip|stop|write|save|request|download|upload|share|show|flash|ring|record\\w*|enable|disable|toggle|turn\\w*)")

    /** One tried script: what it would do, what it was tried with, and how it ended. */
    data class Outcome(val name: String, val trigger: String, val event: Map<String, Any?>, val effects: List<Pair<String, String>>, val more: Int,
                       val logs: List<String>, val needs: Set<String>, val result: String?, val error: String?,
                       /** What the code can also do (it calls these somewhere) that this try didn't reach: a notification only when the battery is low, say. */
                       val could: List<String> = emptyList())

    fun run(context: Context, a: Automation, type: String, payload: Map<String, Any?>, timeoutMillis: Long = 30_000, library: String = ""): Outcome {
        val app = context.autom8
        val registry = app.refreshRegistry()
        val event = Scheduler.event(context, type, payload)
        val layer = TryLayer()
        val engine = LuaEngine(context, app.db, registry, app.secrets).also { it.trial = layer; it.capture = { r -> layer.result = r } }
        val error = try { engine.execute(a, "try-" + java.util.UUID.randomUUID(), event, timeoutMillis = minOf(timeoutMillis, a.timeoutSeconds * 1000L)); null }
            catch (e: Exception) { friendlyError(app.secrets.redact(e.message ?: e.javaClass.simpleName)) }
        val done = layer.effects.calls.map { it.first }.toSet(); val source = a.source + "\n" + library
        // Only plain actions (sending, showing, changing, opening…): not reads the read-only list doesn't know, nor add-on functions.
        val addons = UserAddons.all(app.db).map { it.id }.toSet()
        val could = registry.capabilities().map { it.path }.filter { p -> p != "events.on" && p.substringBefore('.') !in addons && Effects.hasEffect(p) && p !in Effects.LAYERED && p !in done &&
            ACTION.matches(p.substringAfterLast('.')) && dev.autom8.ui.uses(source, p) }.take(8)
        return Outcome(a.name, type, payload, layer.effects.calls.toList(), layer.effects.more, layer.logs.toList(), layer.needs.toSet(), layer.result, error, could)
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
