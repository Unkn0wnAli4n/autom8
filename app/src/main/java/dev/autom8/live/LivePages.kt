package dev.autom8.live

import android.content.Context
import dev.autom8.autom8
import dev.autom8.data.UserAddons
import org.json.JSONArray
import org.json.JSONObject

/**
 * An add-on page that describes a live voice conversation ({live = {...}}), held on the phone (the floating window) or
 * on the watch. What both need: the voice's key, the tools turned into what the model understands, and the add-on's
 * own functions called for each tool and each finished exchange.
 */
object LivePages {
    fun geminiKey(context: Context): String? {
        val app = context.autom8
        val p = app.integrations.profiles().firstOrNull { it.enabled && it.url.contains("generativelanguage.googleapis.com") && it.secret.isNotBlank() } ?: return null
        return app.secrets.getOrNull(p.secret)
    }

    /** {name, description, parameters = {arg = "what it is" or {type, description}}, required = {…}} → a Gemini function declaration. */
    fun declaration(t: Map<*, *>): JSONObject? {
        val name = t["name"]?.toString()?.takeIf { it.matches(Regex("[A-Za-z_][A-Za-z0-9_]{0,63}")) } ?: return null
        val props = JSONObject()
        (t["parameters"] as? Map<*, *>)?.forEach { (k, v) ->
            val m = v as? Map<*, *>
            val type = (m?.get("type")?.toString() ?: "string").uppercase().let { if (it in setOf("STRING", "INTEGER", "NUMBER", "BOOLEAN")) it else "STRING" }
            props.put(k.toString(), JSONObject().put("type", type).put("description", (m?.get("description") ?: v).toString().take(400)))
        }
        val o = JSONObject().put("name", name).put("description", t["description"]?.toString()?.take(1000).orEmpty())
        if (props.length() > 0) o.put("parameters", JSONObject().put("type", "OBJECT").put("properties", props).put("required", JSONArray((t["required"] as? List<*>).orEmpty().map { it.toString() })))
        return o
    }

    /** The page's tools, plus "express" for its face unless the page turned the face off. */
    fun functions(cfg: Map<String, Any?>): JSONArray {
        val functions = JSONArray()
        (cfg["tools"] as? List<*>).orEmpty().take(64).forEach { t -> (t as? Map<*, *>)?.let { declaration(it) }?.let { functions.put(it) } }
        if (cfg["face"] != false) functions.put(JSONObject().put("name", "express").put("description", "Show a feeling on your face. Call it silently, without mentioning it, whenever your feeling changes.")
            .put("parameters", JSONObject().put("type", "OBJECT").put("properties", JSONObject().put("emotion", JSONObject().put("type", "STRING").put("description", "One of: " + Emotions.joinToString(", ")))).put("required", JSONArray().put("emotion"))))
        return functions
    }

    /** One of the page's tools, done by the add-on's {tool} function. */
    /** [via]: where the conversation is ("live" on the phone, "watch"), so the add-on can ask for a yes in the right place. */
    fun tool(context: Context, addon: String, cfg: Map<String, Any?>, name: String, args: JSONObject, via: String = "live"): String {
        val fn = cfg["tool"]?.toString() ?: return "There are no tools."
        val a = runCatching { dev.autom8.data.Json.decode(args.toString()) as? Map<*, *> }.getOrNull().orEmpty().entries.associate { it.key.toString() to it.value }
        return runCatching {
            val target = UserAddons.get(context.autom8.db, addon) ?: error("The add-on is gone")
            when (val r = UserAddons.invoke(context, target, fn, mapOf("name" to name, "args" to a, "via" to via), 120_000)) { null -> "ok"; is String -> r; else -> dev.autom8.data.Json.encode(r) }.take(8000)
        }.getOrElse { "Failed: ${dev.autom8.runtime.friendlyError(it.message ?: "it didn't work")}" }
    }

    /** A finished exchange, for the add-on's {turn} function (to keep its history). */
    fun turn(context: Context, addon: String, cfg: Map<String, Any?>, user: String, answer: String) {
        val fn = cfg["turn"]?.toString() ?: return
        if (user.isBlank() && answer.isBlank()) return
        runCatching { UserAddons.get(context.autom8.db, addon)?.let { UserAddons.invoke(context, it, fn, mapOf("user" to user, "assistant" to answer), 30_000) } }
    }

    // ------------------------------------------------------------ On the watch

    /** The page the watch talks to: one that opens on "watch", else the one the phone's assistant gesture opens. */
    fun forWatch(context: Context): Pair<String, String>? { val db = context.autom8.db; return UserAddons.opensOn(db, "watch") ?: UserAddons.opensOn(db, "assist") }
    /** What the watch shows for it before it's opened (its name), or null when there's nothing to talk to. */
    fun watchName(context: Context): String? = forWatch(context)?.let { (a, p) -> UserAddons.get(context.autom8.db, a)?.let { addon -> addon.pages.firstOrNull { it.id == p }?.title?.ifBlank { null } ?: addon.name } }

    private const val ON_WATCH = "\n\nRight now they're talking to you through their watch: a small round screen on their wrist with your face on it, and its small speaker. Keep answers to a sentence or two unless they ask for more. Your tools still act on their phone."
    /**
     * What the watch needs to hold the conversation itself: {mode = "live", addon, key, model, voice, prompt, functions,
     * name, look, idle, say}, or {mode = "off", why} when it can't.
     */
    fun watchSession(context: Context): JSONObject {
        val (addon, page) = forWatch(context) ?: return JSONObject().put("mode", "off").put("why", "Nothing to talk to yet. Switch on an assistant add-on in Autom8 on your phone.")
        val p = runCatching { UserAddons.page(context, addon, page, mapOf("on" to "watch")) }.getOrElse { return JSONObject().put("mode", "off").put("why", dev.autom8.runtime.friendlyError(it.message ?: "It didn't open")) }
        val cfg = p.live ?: return JSONObject().put("mode", "off").put("name", p.title).put("why", "Turn on live voice in ${p.addon.name} to talk from your watch.")
        if (cfg["watch"] == false) return JSONObject().put("mode", "off").put("name", p.title).put("why", "${p.addon.name} doesn't talk from the watch.")
        val key = geminiKey(context) ?: return JSONObject().put("mode", "off").put("name", p.title).put("why", "Live voice needs a Gemini API key. Add one in Autom8 on your phone under Settings → AI models.")
        cached = Triple(addon, System.currentTimeMillis(), cfg)
        val look = (cfg["look"] as? Map<*, *>)?.let { JSONObject(dev.autom8.data.Json.encode(it)) } ?: JSONObject()
        return JSONObject().put("mode", "live").put("addon", addon).put("name", p.title).put("key", key)
            .put("model", cfg["model"]?.toString()?.ifBlank { null } ?: "gemini-3.8-live").put("voice", cfg["voice"]?.toString()?.ifBlank { null } ?: "Kore")
            .put("prompt", cfg["instructions"]?.toString().orEmpty().take(60_000) + (cfg["watchInstructions"]?.toString() ?: ON_WATCH)).put("functions", functions(cfg))
            .put("look", look).put("face", cfg["face"] != false).put("idle", (cfg["idle"] as? Number)?.toInt() ?: 60).put("say", cfg["say"]?.toString().orEmpty())
            .put("language", java.util.Locale.getDefault().let { l -> if (l.country.isNotEmpty()) "${l.language}-${l.country}" else l.language })
    }
    /** The page's config again, for running a tool or recording a turn the watch asks for. */
    private fun config(context: Context, addon: String): Map<String, Any?>? {
        val page = forWatch(context)?.takeIf { it.first == addon }?.second ?: UserAddons.get(context.autom8.db, addon)?.pages?.firstOrNull { "watch" in it.opensOn || "assist" in it.opensOn }?.id ?: return null
        return runCatching { UserAddons.page(context, addon, page, mapOf("on" to "watch")).live }.getOrNull()
    }
    @Volatile private var cached: Triple<String, Long, Map<String, Any?>>? = null
    private fun cfg(context: Context, addon: String): Map<String, Any?>? {
        cached?.takeIf { it.first == addon && System.currentTimeMillis() - it.second < 120_000 }?.let { return it.third }
        return config(context, addon)?.also { cached = Triple(addon, System.currentTimeMillis(), it) }
    }
    fun watchTool(context: Context, o: JSONObject): String {
        val addon = o.optString("addon"); val c = cfg(context, addon) ?: return "That add-on isn't on any more."
        return tool(context, addon, c, o.optString("name"), o.optJSONObject("args") ?: JSONObject(), via = "watch")
    }
    fun watchTurn(context: Context, o: JSONObject) { val addon = o.optString("addon"); cfg(context, addon)?.let { turn(context, addon, it, o.optString("user").trim(), o.optString("assistant").trim()) } }
}
