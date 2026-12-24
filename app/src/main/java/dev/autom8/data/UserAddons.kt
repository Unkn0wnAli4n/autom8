package dev.autom8.data

import android.content.Context
import dev.autom8.autom8
import dev.autom8.core.Capability
import dev.autom8.core.Parameter
import dev.autom8.core.Registry
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Add-ons people make themselves. An add-on gives every automation new functions under its own name
 * (`ring.show()`), written in the same Lua as automations, and can carry automations and assets that go with it.
 * It travels as one zip. Its functions run inside the automation that calls them, with that automation's access:
 * an add-on can never do more than the automation using it was allowed to.
 */
data class UserAddon(val id: String, val name: String, val version: String = "1.0", val author: String = "", val description: String = "",
                     val library: String = "", /** What it does by itself: scripts with triggers, kept inside the add-on. */ val automations: List<String> = emptyList(), val assets: List<String> = emptyList(), val imported: Boolean = false,
                     val on: Boolean = false, val settings: List<AddonSetting> = emptyList(),
                     /** What it puts into the app's own screens: see [Places]. */ val contributes: List<Contribution> = emptyList(),
                     /** Its own pages, each filled by one of its functions. */ val pages: List<AddonPage> = emptyList(),
                     /** Access it asks for on top of what its code visibly uses (for add-ons that decide at run time what to call). */ val access: Set<String> = emptySet(),
                     /** The add-on level it asked for. */ val level: Int = 1,
                     /** Other add-ons it can't work without (their ids). */ val requires: List<String> = emptyList(),
                     /** Events from other add-ons it wants to hear, each handed to one of its functions. */ val listens: List<Listen> = emptyList(),
                     /** The icon it is shown with in the add-on list: one of the page icon names, blank for the plain one. */ val icon: String = "",
                     /** How to use it, in the author's words (plain text). */ val howto: String = "",
                     /** What it is about and where it works, as it says itself: see [AddonCategories]. */ val categories: List<String> = emptyList(), val devices: List<String> = emptyList()) {
    fun toMap(): Map<String, Any?> = mapOf("id" to id, "name" to name, "version" to version, "author" to author, "description" to description, "library" to library, "automations" to automations, "assets" to assets, "imported" to imported,
        "on" to on, "settings" to settings.map { it.toMap() }, "contributes" to contributes.map { it.toMap() }, "pages" to pages.map { it.toMap() }, "access" to access.toList(), "level" to level, "requires" to requires, "listens" to listens.map { it.toMap() }, "icon" to icon, "howto" to howto, "categories" to categories, "devices" to devices)
    companion object {
        fun from(m: Map<*, *>) = read(m).copy(icon = (m["icon"] as? String).orEmpty().take(24), howto = (m["howto"] as? String).orEmpty().take(2000),
            categories = words(m["categories"]), devices = words(m["devices"]))
        /** A short list of lowercase words (categories, devices) from a manifest or a saved add-on. */
        internal fun words(v: Any?): List<String> = ((v as? List<*>) ?: (v as? org.json.JSONArray)?.let { arr -> (0 until arr.length()).map { arr.opt(it) } }).orEmpty()
            .mapNotNull { (it as? String)?.trim()?.lowercase()?.takeIf { w -> w.matches(Regex("[a-z][a-z ]{1,19}")) } }.distinct().take(6)
        private fun read(m: Map<*, *>) = UserAddon(m["id"].toString(), m["name"].toString(), m["version"]?.toString() ?: "1.0", m["author"]?.toString().orEmpty(), m["description"]?.toString().orEmpty(), m["library"]?.toString().orEmpty(),
            (m["automations"] as? List<*>).orEmpty().map { it.toString() }, (m["assets"] as? List<*>).orEmpty().map { it.toString() }, m["imported"] == true, m["on"] == true,
            (m["settings"] as? List<*>).orEmpty().mapNotNull { (it as? Map<*, *>)?.let { s -> AddonSetting.from(s) } },
            (m["contributes"] as? List<*>).orEmpty().mapNotNull { (it as? Map<*, *>)?.let { c -> Contribution.from(c) } },
            (m["pages"] as? List<*>).orEmpty().mapNotNull { (it as? Map<*, *>)?.let { c -> AddonPage.from(c) } }, (m["access"] as? List<*>).orEmpty().map { it.toString() }.toSet(),
            (m["level"] as? Number)?.toInt() ?: 1, (m["requires"] as? List<*>).orEmpty().map { it.toString() }, (m["listens"] as? List<*>).orEmpty().mapNotNull { (it as? Map<*, *>)?.let { c -> Listen.from(c) } })
    }
}
/** "When the [event] add-on event happens ("assistant.replied": the sender's id, a dot, the name it gave), call my [function]." */
data class Listen(val event: String, val function: String) {
    fun toMap(): Map<String, Any?> = mapOf("event" to event, "function" to function)
    companion object {
        val EVENT = Regex("[a-z][a-z0-9_]{1,23}\\.[A-Za-z_][A-Za-z0-9_]{0,39}")
        fun from(m: Map<*, *>): Listen? {
            val event = m["event"]?.toString() ?: return null; val function = m["function"]?.toString() ?: return null
            return if (event.matches(EVENT) && function.matches(Regex("[A-Za-z_][A-Za-z0-9_]{0,63}"))) Listen(event, function) else null
        }
    }
}
/** A page of the add-on's own: Autom8 calls [function] and draws the elements it returns. [opensOn] names moments the page opens by itself ("assist": the phone's assistant gesture). */
data class AddonPage(val id: String, val title: String, val function: String, val opensOn: Set<String> = emptySet(),
                     /** Opens as a panel floating over other apps (and a bubble when shrunk) instead of a screen in Autom8. */ val float: Boolean = false,
                     /** Can be the phone's home screen when Autom8 is the home app (see [dev.autom8.system.Home]). */ val home: Boolean = false) {
    fun toMap(): Map<String, Any?> = mapOf("id" to id, "title" to title, "function" to function, "opens_on" to opensOn.toList(), "float" to float, "home" to home)
    companion object {
        private val NAME = Regex("[A-Za-z_][A-Za-z0-9_]{0,63}")
        fun from(m: Map<*, *>): AddonPage? {
            val id = m["id"]?.toString() ?: return null; val function = m["function"]?.toString() ?: return null
            return if (id.matches(NAME) && function.matches(NAME)) AddonPage(id, m["title"]?.toString()?.take(60).orEmpty(), function, (m["opens_on"] as? List<*>).orEmpty().map { it.toString() }.toSet(), m["float"] == true, m["home"] == true) else null
        }
    }
}
/** "Call my [function] to fill [place]": one thing an add-on puts into one of the app's screens. */
data class Contribution(val place: String, val function: String) {
    fun toMap(): Map<String, Any?> = mapOf("place" to place, "function" to function)
    companion object {
        fun from(m: Map<*, *>): Contribution? {
            val place = m["place"]?.toString() ?: return null; val function = m["function"]?.toString() ?: return null
            return if (place in Places.all && function.matches(Regex("[A-Za-z_][A-Za-z0-9_]{0,63}"))) Contribution(place, function) else null
        }
    }
}
/**
 * The places in the app an add-on can put something. An add-on never draws: its function returns a description of
 * elements ({kind = "stat", …}) and the app draws them in its own style. Each place lists the kinds it takes.
 * This list is the contract with add-on makers: places are only ever added, never renamed.
 */
object Places {
    /** Activity → Insights. Called with {days}. */
    const val INSIGHTS = "insights.cards"
    /** The top of the Automations screen. Called with {}. */
    const val HOME = "home.cards"
    val all = mapOf(INSIGHTS to setOf("stat", "list", "button"), HOME to setOf("stat", "list", "button"))
}
/** One thing the person using an add-on can change without touching its code. type: text, number or switch. */
data class AddonSetting(val key: String, val label: String, val type: String = "text", val default: Any? = null,
                        /** A number with both [min] and [max] is set with a slider; [step] is how far one notch moves, [unit] is shown after the value. */
                        val min: Double? = null, val max: Double? = null, val step: Double? = null, val unit: String = "",
                        /** For a choice: value to label. */ val options: List<Pair<String, String>> = emptyList(),
                        /** Settings with the same group sit together under that heading. */ val group: String = "", val help: String = "",
                        /** Shown only when another setting is on ("key"), has a value ("key=value") or hasn't ("key!=value"); "a|b" for either. */ val showIf: String = "",
                        /** Tucked under "More options" in its group. */ val advanced: Boolean = false) {
    /** Whether [showIf] holds for these values. */
    fun shown(values: Map<String, Any?>): Boolean = showIf.isBlank() || showIf.split('|').any { holds(it.trim(), values) }
    private fun holds(cond: String, values: Map<String, Any?>): Boolean {
        val not = cond.contains("!="); val parts = cond.split(if (not) "!=" else "=", limit = 2)
        val v = values[parts[0].trim()]
        if (parts.size == 1) return v == true || (v is String && v.isNotEmpty() && v != "false")
        val hit = v?.toString() == parts[1].trim()
        return if (not) !hit else hit
    }
    fun toMap(): Map<String, Any?> = mapOf("key" to key, "label" to label, "type" to type, "default" to default) +
        listOfNotNull(min?.let { "min" to it }, max?.let { "max" to it }, step?.let { "step" to it }, unit.takeIf { it.isNotEmpty() }?.let { "unit" to it },
            options.takeIf { it.isNotEmpty() }?.let { o -> "options" to o.map { mapOf("value" to it.first, "label" to it.second) } }, group.takeIf { it.isNotEmpty() }?.let { "group" to it }, showIf.takeIf { it.isNotEmpty() }?.let { "showIf" to it }, advanced.takeIf { it }?.let { "advanced" to true }, help.takeIf { it.isNotEmpty() }?.let { "help" to it })
    /** [raw] as this setting's type, or its default when it doesn't fit. */
    fun coerce(raw: Any?): Any? = when (type) {
        "number" -> ((raw as? Number)?.toDouble() ?: raw?.toString()?.trim()?.toDoubleOrNull() ?: (default as? Number)?.toDouble() ?: 0.0).let { v -> if (min != null && max != null && min <= max) v.coerceIn(min, max) else v }
        "switch" -> raw as? Boolean ?: (default == true)
        "colour" -> raw?.toString()?.trim()?.takeIf { it.matches(HEX) }?.lowercase() ?: default?.toString()?.takeIf { it.matches(HEX) } ?: "#ffffff"
        "choice" -> raw?.toString()?.takeIf { v -> options.any { it.first == v } } ?: default?.toString()?.takeIf { v -> options.any { it.first == v } } ?: options.firstOrNull()?.first.orEmpty()
        else -> raw?.toString() ?: default?.toString().orEmpty()
    }
    companion object {
        private val KEY = Regex("[A-Za-z_][A-Za-z0-9_]{0,31}")
        val HEX = Regex("#[0-9A-Fa-f]{6}")
        fun from(m: Map<*, *>): AddonSetting? {
            val key = m["key"]?.toString() ?: return null; if (!key.matches(KEY)) return null
            // Kinds this Autom8 doesn't know are shown as plain text, so an add-on made for a newer one still works.
            val type = when (val t = m["type"]?.toString()) { "number", "switch", "secret", "colour", "choice" -> t; "color" -> "colour"; else -> "text" }
            fun num(k: String) = (m[k] as? Number)?.toDouble()
            val options = (m["options"] as? List<*>).orEmpty().mapNotNull { o -> when (o) { is Map<*, *> -> o["value"]?.toString()?.let { v -> v to (o["label"]?.toString() ?: v) }; null -> null; else -> o.toString().let { it to it } } }.take(12)
            return AddonSetting(key, m["label"]?.toString()?.take(60).orEmpty().ifBlank { key }, if (type == "choice" && options.isEmpty()) "text" else type, m["default"], num("min"), num("max"), num("step")?.takeIf { it > 0 },
                m["unit"]?.toString()?.take(8).orEmpty(), options, m["group"]?.toString()?.take(40).orEmpty(), m["help"]?.toString()?.take(200).orEmpty(),
                m["showIf"]?.toString()?.take(80).orEmpty(), m["advanced"] == true).let { it.copy(default = it.coerce(m["default"])) }
        }
    }
}

object UserAddons {
    /**
     * The level of the add-on framework this app has. It goes up by one whenever something is added (a place, an
     * element kind, a function for add-ons); nothing is ever taken away or changed in meaning, so an add-on made for
     * level N runs on every later level. An add-on says the lowest level it needs ("requires": {"api": N}) and can read
     * the level it is running on as id.api, to use newer things only where they exist.
     */
    const val API = 15
    const val NS = "addons.user"
    const val MAX_ASSET = 20_000_000
    const val MAX_TOTAL = 60_000_000L
    data class Function(val name: String, val params: List<String>, val doc: String)
    data class Installed(val addon: UserAddon, val updated: Boolean, val automations: Int, val assets: Int, val problems: List<String>) {
        val summary: String get() = buildString {
            append(if (updated) "Updated ${addon.name}. Switch it on again to use it" else "Added ${addon.name}, switched off")
            if (assets > 0) append(" · $assets asset${if (assets == 1) "" else "s"}")
            if (problems.isNotEmpty()) append(" · ${problems.size} part${if (problems.size == 1) "" else "s"} skipped (${problems.first()})")
        }
    }

    private val ID = Regex("[a-z][a-z0-9_]{1,23}")
    /** Names scripts already use for something else. */
    private val RESERVED = setOf("assert", "error", "ipairs", "next", "pairs", "pcall", "xpcall", "select", "tonumber", "tostring", "type", "math", "table", "string", "utf8", "require", "event", "breakpoint",
        "and", "or", "not", "if", "then", "else", "elseif", "end", "for", "while", "do", "repeat", "until", "function", "local", "return", "break", "nil", "true", "false", "in", "goto", "os", "io", "debug", "coroutine", "package", "load")

    fun all(db: Database): List<UserAddon> = db.values(NS).values.mapNotNull { (it as? Map<*, *>)?.let { m -> runCatching { UserAddon.from(m) }.getOrNull() } }.sortedBy { it.name.lowercase() }
    fun get(db: Database, id: String): UserAddon? = (db.get(NS, id) as? Map<*, *>)?.let { UserAddon.from(it) }
    fun save(db: Database, a: UserAddon) = db.set(NS, a.id, a.toMap())
    fun library(db: Database, a: UserAddon): Automation? = db.automation(a.library)
    /** The add-on a library belongs to, if this automation is one. */
    fun owning(db: Database, automationId: String): UserAddon? = all(db).firstOrNull { it.library == automationId }

    /** "My add-on" → "my_add_on". */
    fun idFor(name: String): String = name.trim().lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').let { if (it.isEmpty() || !it[0].isLetter()) "x$it" else it }.take(24).trimEnd('_')

    /** Why [id] can't be used as an add-on's name in scripts, or null when it can. */
    fun idProblem(registry: Registry, db: Database, id: String, replacing: String? = null): String? = when {
        !id.matches(ID) -> "Use 2–24 lowercase letters, numbers or underscores, starting with a letter"
        id in RESERVED -> "“$id” already means something in Lua"
        id != replacing && get(db, id) != null -> "Another add-on already uses “$id”"
        (registry.capabilities().filter { it.addon == null }.map { it.path } + registry.symbols().map { it.path }).any { it.substringBefore('.') == id } -> "“$id” is already built into Autom8"
        else -> null
    }

    private val FUNCTION = Regex("(?m)((?:^[ \\t]*---[^\\n]*\\n)*)^[ \\t]*function[ \\t]+([A-Za-z_]\\w*)[.:]([A-Za-z_]\\w*)[ \\t]*\\(([^)]*)\\)")
    /** The functions a library offers: `function M.name(a, b)` on the table it returns, with the `---` lines above as the description. */
    fun functions(source: String): List<Function> = everyFunction(source).filter { !it.name.startsWith("_") }

    /** Also the ones starting with _: an add-on's own pages and buttons can call those, but they aren't offered to automations. */
    private fun everyFunction(source: String): List<Function> {
        val returned = Regex("(?m)^return[ \\t]+([A-Za-z_]\\w*)[ \\t]*$").findAll(source).lastOrNull()?.groupValues?.get(1)
        return FUNCTION.findAll(source).filter { returned == null || it.groupValues[2] == returned }.map { m ->
            Function(m.groupValues[3], m.groupValues[4].split(',').map { it.trim() }.filter { it.isNotEmpty() && it != "..." },
                m.groupValues[1].lines().map { it.trim().removePrefix("---").trim() }.filter { it.isNotEmpty() }.joinToString(" "))
        }.distinctBy { it.name }.toList()
    }

    /** Every add-on's functions as `id.name`, for completion, the reference and the script checker. */
    /** What reading an add-on's code found, kept while the code stays the same: reading it again for every run took most of a run's time. */
    private class Read(val stamp: String, val needs: Set<String>, val functions: List<Function>)
    private val read = java.util.concurrent.ConcurrentHashMap<String, Read>()
    fun populate(db: Database, r: Registry) {
        val gated = r.capabilities().filter { it.permission != null }
        all(db).forEach { a ->
            val lib = library(db, a) ?: return@forEach
            val stamp = "${lib.source.length}:${lib.source.hashCode()}:${gated.size}"
            val known = read[a.id]?.takeIf { it.stamp == stamp } ?: run {
                // The access the add-on's code uses: whoever calls its functions needs it too.
                val needs = gated.filter { c -> lib.source.contains(c.path) && Regex("(^|[^\\w.])" + Regex.escape(c.path) + "\\s*\\(").containsMatchIn(lib.source) }.mapNotNull { it.permission }.toSet()
                Read(stamp, needs, functions(lib.source)).also { read[a.id] = it }
            }
            known.functions.forEach { f ->
                runCatching { r.register(Capability("${a.id}.${f.name}", f.doc.ifBlank { "From the ${a.name} add-on." }, f.params.map { Parameter(it, "any", "", false) }, "any", positional = true, addon = a.id, needs = known.needs)) }
            }
        }
    }
    /** Add-on names the engine should offer to a script. */
    fun namespaces(db: Database): List<String> = all(db).filter { library(db, it) != null }.map { it.id }
    fun source(db: Database, id: String): String? = get(db, id)?.let { library(db, it) }?.source?.ifBlank { "return {}" }
    /** Add-ons whose functions [source] calls. */
    fun used(db: Database, source: String): List<UserAddon> = all(db).filter { Regex("(^|[^\\w.])" + Regex.escape(it.id) + "\\.[A-Za-z_]").containsMatchIn(source) }

    /** Automations that belong to add-ons (their code, what they do by themselves, their runners): kept out of the automations list. */
    fun hidden(db: Database): Set<String> = all(db).flatMap { listOf(it.library) + it.automations + runners(db, it).values }.toSet()
    private fun runners(db: Database, a: UserAddon): Map<String, String> = (db.get("settings", "addon.runners.${a.id}") as? Map<*, *>).orEmpty().entries.associate { it.key.toString() to it.value.toString() }
    fun has(db: Database, a: UserAddon, function: String) = library(db, a)?.let { lib -> everyFunction(lib.source).any { it.name == function } } == true

    /** What the person has set, with defaults filled in: this is `id.settings` in scripts. */
    fun values(db: Database, a: UserAddon): Map<String, Any?> { val saved = db.values("addon.settings.${a.id}"); return a.settings.filter { it.type != "secret" }.associate { it.key to it.coerce(saved[it.key]) } }
    /** [own]: asked by the add-on's own code, which also gets its secret settings ("" when not filled in). */
    fun settingsFor(db: Database, id: String, secrets: Secrets? = null, own: Boolean = false): Map<String, Any?> = get(db, id)?.let { a ->
        values(db, a) + if (own && secrets != null) a.settings.filter { it.type == "secret" }.associate { it.key to (secrets.getOrNull(secretName(a.id, it.key)) ?: "") } else emptyMap() }.orEmpty()
    fun setValue(db: Database, a: UserAddon, key: String, value: Any?) { a.settings.firstOrNull { it.key == key && it.type != "secret" }?.let { db.set("addon.settings.${a.id}", key, it.coerce(value)) } }
    /** Secret settings (tokens, passwords) are kept encrypted with the app's other secrets, never in the add-on's settings or an export. */
    fun secretName(id: String, key: String) = "addon.$id.$key"
    fun hasSecret(secrets: Secrets, a: UserAddon, key: String) = secrets.getOrNull(secretName(a.id, key)) != null
    fun setSecret(secrets: Secrets, a: UserAddon, key: String, value: String) { if (a.settings.any { it.key == key && it.type == "secret" }) { if (value.isEmpty()) secrets.delete(secretName(a.id, key)) else secrets.put(secretName(a.id, key), value) } }

    // The add-on's own storage (id.data in scripts): kept with the add-on, removed with it, never exported.
    private fun dataNs(id: String) = "addon.data.$id"
    private val DATA_KEY = Regex("[A-Za-z0-9_.:-]{1,80}")
    /** Whole numbers come back from storage as whole numbers (3, not 3.0), all the way down. */
    private fun whole(v: Any?): Any? = when (v) {
        is Double -> if (v == Math.floor(v) && Math.abs(v) < 9e15) v.toLong() else v
        is Map<*, *> -> v.entries.associate { it.key to whole(it.value) }
        is List<*> -> v.map { whole(it) }
        else -> v
    }
    fun data(db: Database, id: String, op: String, key: String?, value: Any?): Any? {
        require(get(db, id) != null) { "No add-on called $id" }
        if (op == "keys") return db.values(dataNs(id)).keys.toList()
        require(key != null && key.matches(DATA_KEY)) { "A storage key is 1–80 letters, numbers or _ . : -" }
        return when (op) {
            "get" -> whole(db.get(dataNs(id), key))
            "set" -> { if (value == null) db.removeValue(dataNs(id), key) else { require(db.values(dataNs(id)).size < 2000 || db.get(dataNs(id), key) != null) { "This add-on's storage is full (2,000 keys)" }; db.set(dataNs(id), key, value) }; null }
            "remove" -> { db.removeValue(dataNs(id), key); null }
            else -> error("Unknown storage operation")
        }
    }

    /** The add-on whose own code [automationId] is (its library, what it does by itself, its runners): only that code may use its storage and send its events. */
    fun owner(db: Database, automationId: String): String? = all(db).firstOrNull { it.library == automationId || automationId in it.automations || automationId in runners(db, it).values }?.id

    /** [owner] for every add-on script at once: script id → add-on id, read in one pass (for lists of many runs). */
    fun owners(db: Database): Map<String, String> = buildMap { all(db).forEach { a -> (listOf(a.library) + a.automations + runners(db, a).values).forEach { putIfAbsent(it, a.id) } } }

    /** Installed add-ons that need [id] to work (its requires.addons names it). */
    fun dependents(db: Database, id: String): List<UserAddon> = all(db).filter { id in it.requires }

    /**
     * The installed add-on [a] is listed under: the top of the chain of installed add-ons it needs (a needs b, b needs
     * c: both go under c). Null when it needs none that are installed.
     */
    fun parentOf(a: UserAddon, installed: Map<String, UserAddon>): String? {
        var cur = a; val seen = mutableSetOf(a.id)
        repeat(8) {
            val up = cur.requires.firstOrNull { it in installed && it !in seen } ?: return if (cur === a) null else cur.id
            seen += up; cur = installed.getValue(up)
        }
        return cur.id
    }

    /** Required add-ons that are missing or switched off, by name where known. */
    fun missing(db: Database, a: UserAddon): List<String> = a.requires.filter { get(db, it)?.on != true }.map { get(db, it)?.name ?: it }

    /** What scripts may know about an add-on (addons.get, addons.list). */
    fun info(db: Database, a: UserAddon): Map<String, Any?> = mapOf("id" to a.id, "name" to a.name, "version" to a.version, "on" to a.on,
        "functions" to library(db, a)?.let { lib -> functions(lib.source).map { it.name } }.orEmpty(), "pages" to a.pages.map { it.id })

    private val sent = java.util.concurrent.ConcurrentHashMap<String, ArrayDeque<Long>>()
    /**
     * An add-on telling the others something happened (id.emit in its code). Every switched-on add-on that listens
     * for "<from>.<name>" gets its function run, each as a run of its own, with {event, from, name, data}. A listener
     * may emit too; [hops] counts how far a chain has gone so two add-ons can't keep each other going for ever.
     * Returns how many listeners were told.
     */
    fun emit(context: Context, from: String, name: String, data: Any?, hops: Int): Int {
        val db = context.autom8.db; val sender = get(db, from) ?: error("No add-on called $from")
        check(sender.on) { "${sender.name} is switched off" }
        val event = "$from.$name"; require(event.matches(Listen.EVENT)) { "An event name is letters, numbers and underscores (40 at most)" }
        require(hops < 4) { "Add-on events can follow each other at most 4 deep (are two add-ons answering each other?)" }
        require(Json.encode(data).length <= 100_000) { "An event's data can be 100 KB at most" }
        val now = System.currentTimeMillis()
        synchronized(sent) { val times = sent.getOrPut(from) { ArrayDeque() }; while (times.isNotEmpty() && now - times.first() > 60_000) times.removeFirst(); require(times.size < 120) { "${sender.name} is sending events too fast (120 a minute at most)" }; times.addLast(now) }
        val payload = mapOf("addonEvent" to mapOf("event" to event, "from" to from, "name" to name, "data" to data), "addonHops" to hops + 1)
        var told = 0
        all(db).filter { it.on }.forEach { b -> b.listens.filter { it.event == event && has(db, b, it.function) }.map { it.function }.distinct().forEach { f ->
            val lib = library(db, b) ?: return@forEach
            runCatching { call(context, b, f, lib.grants, payload, "return ${b.id}.$f(event.addonEvent)"); told++ }
        } }
        return told
    }

    /** Runs one of the add-on's own functions (start, open, an event listener) with [grants], through a small hidden automation. */
    fun call(context: Context, a: UserAddon, function: String, grants: Set<String>, payload: Map<String, Any?> = emptyMap(), code: String? = null) {
        val db = context.autom8.db; if (!has(db, a, function)) return
        // start and stop share one runner, so they happen in the order they were asked for (an update switches an
        // add-on off and straight back on); its script picks which from the event.
        val life = code == null && (function == "start" || function == "stop")
        val key = if (life) "start" else function
        val known = runners(db, a)
        val source = code ?: if (life) "if event.lifecycle == \"stop\" then return ${a.id}.stop() end\nreturn ${a.id}.start()" else "return ${a.id}.$function()"
        val label = if (life) "start" else function
        val runner = (known[key]?.let { db.automation(it) } ?: Automation(name = "${a.name} · $label", source = source, timeoutSeconds = 120)).copy(name = "${a.name} · $label", source = source, grants = grants)
        db.save(runner); db.set("settings", "addon.runners.${a.id}", known + (key to runner.id))
        dev.autom8.runtime.Scheduler.enqueue(context, runner, payload = if (life) payload + ("lifecycle" to function) else payload)
    }

    /**
     * Switches the add-on on or off. On: what it does by itself starts listening, each script with the access it needs
     * ([grantsFor]), and its start function runs. Off: everything it was doing stops and anything it drew goes away.
     */
    fun setOn(context: Context, a: UserAddon, on: Boolean, grantsFor: (Automation) -> Set<String>): UserAddon {
        val app = context.autom8; val db = app.db
        if (on) missing(db, a).let { check(it.isEmpty()) { "${a.name} needs ${it.joinToString(" and ")}. Install ${if (it.size == 1) "it" else "them"} and switch ${if (it.size == 1) "it" else "them"} on first." } }
        if (on && !a.on) dev.autom8.billing.Plan.claim(context, db, a) { old -> setOn(context, old, false, grantsFor) }
        val next = a.copy(on = on); save(db, next)
        // A launcher being switched on asks to become the home screen; the one in use being switched off gives the phone's own home screen back.
        if (on && !a.on) a.pages.firstOrNull { it.home }?.let { dev.autom8.system.Home.offer.value = dev.autom8.system.Home.Launcher(a.id, it.id, a.name) }
        if (!on && a.on && a.pages.any { it.home } && db.get("settings", "home.launcher").toString().substringBefore('/') == a.id) {
            dev.autom8.system.Home.choose(context, null)
            if (dev.autom8.system.Home.on(context)) {
                dev.autom8.system.Home.setOn(context, false)
                android.os.Handler(android.os.Looper.getMainLooper()).post { android.widget.Toast.makeText(context, "Your phone's own home screen is back", android.widget.Toast.LENGTH_SHORT).show() }
            }
        }
        // The watch shows what it can talk to (a live page), so it hears about the change.
        if (a.pages.any { "watch" in it.opensOn || "assist" in it.opensOn }) Thread { runCatching { dev.autom8.watch.Watch.sync(context) } }.start()
        a.automations.mapNotNull { db.automation(it) }.forEach { x ->
            val y = x.copy(enabled = on, grants = if (on) grantsFor(x) + a.access else x.grants); db.save(y)
            dev.autom8.runtime.Scheduler.configure(context, y); if (!on) dev.autom8.runtime.Scheduler.cancel(context, y.id)
        }
        library(db, a)?.let { lib -> db.save(lib.copy(grants = if (on) grantsFor(lib) + a.access else emptySet())) }
        if (on) library(db, a)?.let { call(context, next, "start", grantsFor(it) + a.access) }
        else { runners(db, a).values.forEach { dev.autom8.runtime.Scheduler.cancel(context, it) }; dev.autom8.system.Sound.stopOwned(context, a.id)
            // Its stop function puts back what it changed (an add-on level 10 hook; older add-ons have none).
            library(db, a)?.let { call(context, next, "stop", grantsFor(it) + a.access) } }
        // What builds on it can't work without it: switched off with it, and back on with it.
        val withIt = "addon.offWith.${a.id}"
        if (!on) {
            val those = dependents(db, a.id).filter { it.on }
            those.forEach { runCatching { setOn(context, it, false, grantsFor) } }
            if (those.isNotEmpty()) db.set("settings", withIt, those.map { it.id })
        } else {
            (db.get("settings", withIt) as? List<*>)?.forEach { id ->
                get(db, id.toString())?.takeIf { !it.on && missing(db, it).isEmpty() }?.let { runCatching { setOn(context, it, true, grantsFor) } }
            }
            db.removeValue("settings", withIt)
        }
        return next
    }

    /** Removes the add-on: its code, what it does by itself and its settings. Assets go too when it was imported; your own assets stay. */
    fun delete(context: Context, a: UserAddon) {
        val app = context.autom8; val db = app.db
        (a.automations + runners(db, a).values + a.library).forEach { id -> if (db.automation(id) != null) dev.autom8.runtime.Scheduler.delete(context, id) }
        if (a.imported) a.assets.forEach { id -> runCatching { app.assets.delete(id) } }
        db.values("addon.settings.${a.id}").keys.forEach { db.removeValue("addon.settings.${a.id}", it) }
        db.values(dataNs(a.id)).keys.forEach { db.removeValue(dataNs(a.id), it) }
        a.settings.filter { it.type == "secret" }.forEach { runCatching { app.secrets.delete(secretName(a.id, it.key)) } }
        db.removeValue("settings", "addon.runners.${a.id}"); db.removeValue("settings", "addon.offWith.${a.id}"); db.removeValue(NS, a.id); app.refreshRegistry()
    }

    /** One element an add-on put in a place, ready to draw. Kinds the app doesn't know are left out by whoever draws. */
    data class Element(val addon: String, val kind: String, val data: Map<String, Any?>)

    /**
     * Calls one of a switched-on add-on's functions with [args] and hands back what it returned (tables as maps and
     * lists). It runs with the access the add-on was given when it was switched on. Throws when the function fails.
     */
    fun invoke(context: Context, a: UserAddon, function: String, args: Map<String, Any?>, timeoutMillis: Long): Any? {
        val app = context.autom8; val db = app.db
        val lib = library(db, a) ?: error("${a.name} has no code"); check(a.on) { "${a.name} is switched off" }
        require(has(db, a, function)) { "${a.name} has no function called $function" }
        var out: String? = null
        val engine = dev.autom8.runtime.LuaEngine(context, db, app.registry, app.secrets); engine.capture = { out = it }
        engine.execute(lib.copy(source = "return json.encode(${a.id}.$function(event.args))", name = "${a.name} · $function"), "addon-${a.id}", mapOf("type" to mapOf("__symbol" to "events.types.Manual"), "args" to args), timeoutMillis = timeoutMillis)
        return Json.decode(out ?: "null")
    }
    private fun elements(a: UserAddon, value: Any?, kinds: Set<String>?): List<Element> {
        val list = when (value) { is Map<*, *> -> if (value["kind"] != null) listOf(value) else emptyList(); is List<*> -> value; else -> emptyList() }
        return list.take(200).mapNotNull { e -> (e as? Map<*, *>)?.let { m -> val kind = m["kind"]?.toString(); if (kind != null && (kinds == null || kind in kinds)) Element(a.id, kind, m.entries.associate { it.key.toString() to it.value }) else null } }
    }
    /**
     * Asks every switched-on add-on that contributes to [place] for its elements. Each function gets a few seconds;
     * one that fails or returns something else adds nothing.
     */
    fun render(context: Context, place: String, args: Map<String, Any?> = emptyMap()): List<Element> {
        val db = context.autom8.db; val kinds = Places.all[place] ?: return emptyList()
        return all(db).filter { it.on }.flatMap { a -> a.contributes.filter { it.place == place && has(db, a, it.function) }.flatMap { c -> runCatching { elements(a, invoke(context, a, c.function, args, 4_000), kinds).take(12) }.getOrDefault(emptyList()) } }
    }

    /** A page as its function described it. */
    data class Page(val addon: UserAddon, val id: String, val title: String, val elements: List<Element>, val input: Map<String, Any?>?, val refreshSeconds: Int, /** The icon of its bubble when it floats. */ val bubble: String? = null,
                    /** A live voice conversation the floating panel should hold: see [dev.autom8.ui.AddonFloat]. */ val live: Map<String, Any?>? = null)
    fun page(context: Context, addonId: String, pageId: String, args: Map<String, Any?>): Page {
        val db = context.autom8.db; val a = get(db, addonId) ?: error("That add-on isn't installed any more")
        val p = a.pages.firstOrNull { it.id == pageId } ?: error("${a.name} has no page called $pageId")
        val out = invoke(context, a, p.function, args, 20_000) as? Map<*, *> ?: error("${a.name}'s page returned nothing to show")
        return Page(a, pageId, (out["title"]?.toString() ?: p.title).take(60), elements(a, out["elements"], null), (out["input"] as? Map<*, *>)?.entries?.associate { it.key.toString() to it.value }, ((out["refresh"] as? Number)?.toInt() ?: 0).let { if (it <= 0) 0 else it.coerceIn(2, 3600) }, out["bubble"]?.toString()?.take(20), (out["live"] as? Map<*, *>)?.entries?.associate { it.key.toString() to it.value })
    }
    /** The page that opens by itself on [moment] ("assist"), from the first switched-on add-on that has one. */
    fun opensOn(db: Database, moment: String): Pair<String, String>? = all(db).filter { it.on }.firstNotNullOfOrNull { a -> a.pages.firstOrNull { moment in it.opensOn }?.let { a.id to it.id } }

    private fun slug(s: String) = s.replace(Regex("[^A-Za-z0-9_-]+"), "_").trim('_').take(60).ifEmpty { "item" }
    fun fileName(a: UserAddon) = "${slug(a.name)}-${a.version.replace(Regex("[^A-Za-z0-9._-]+"), "_").take(20)}.autom8"
    const val SCHEMA = 2

    /**
     * Writes the add-on as a zip laid out like its project folder: addon.json, main.lua, scripts/…, assets/….
     * No access grants, keys, data or the person's own settings.
     */
    fun write(context: Context, a: UserAddon, out: OutputStream, appVersion: String) {
        val app = context.autom8; val db = app.db
        val lib = library(db, a) ?: error("This add-on's code was deleted")
        ZipOutputStream(out).use { zip ->
            fun entry(name: String, bytes: ByteArray) { zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry() }
            val scripts = JSONArray(); val sources = mutableListOf<Pair<String, String>>()
            a.automations.mapNotNull { db.automation(it) }.forEachIndexed { i, x ->
                val file = "scripts/%02d-%s.lua".format(i + 1, slug(x.name).lowercase()); sources += file to x.source
                val one = AutomationPack.one(db, x)
                val triggers = JSONArray().put(one.optJSONObject("triggerOptions")?.let { JSONObject().put("type", x.trigger).put("options", it) } ?: x.trigger)
                one.optJSONArray("extraTriggers")?.let { arr -> for (k in 0 until arr.length()) { val e = arr.getJSONObject(k); triggers.put(e.optJSONObject("options")?.let { JSONObject().put("type", e.getString("type")).put("options", it) } ?: e.getString("type")) } }
                scripts.put(JSONObject().put("file", file).put("name", x.name).put("triggers", triggers).put("timeout", x.timeoutSeconds))
            }
            val assets = JSONArray(); val blobs = mutableListOf<Pair<String, ByteArray>>(); var total = 0L
            a.assets.mapNotNull { id -> runCatching { app.assets.get(id) }.getOrNull() }.forEachIndexed { i, asset ->
                require(asset.size <= MAX_ASSET) { "${asset.name} is over ${MAX_ASSET / 1_000_000} MB: too big to pack in an add-on" }
                total += asset.size; require(total <= MAX_TOTAL) { "The assets add up to more than ${MAX_TOTAL / 1_000_000} MB" }
                val file = "assets/%02d-%s".format(i + 1, asset.fileName.replace(Regex("[^A-Za-z0-9._-]+"), "_").takeLast(80)); blobs += file to app.assets.bytes(asset)
                assets.put(JSONObject().put("file", file).put("name", asset.name).put("mime", asset.mime).put("folder", asset.folder).put("description", asset.description))
            }
            entry("addon.json", JSONObject().put("format", "autom8-addon").put("schema", SCHEMA).put("id", a.id).put("name", a.name).put("version", a.version).put("author", a.author).put("description", a.description).put("icon", a.icon).apply { if (a.categories.isNotEmpty()) put("categories", JSONArray(a.categories)); if (a.devices.isNotEmpty()) put("devices", JSONArray(a.devices)) }
                .put("settings", JSONArray(a.settings.map { JSONObject(it.toMap()) })).put("scripts", scripts).put("contributes", JSONArray(a.contributes.map { JSONObject(it.toMap()) })).put("pages", JSONArray(a.pages.map { JSONObject(it.toMap()) })).put("access", JSONArray(a.access.toList())).put("listens", JSONArray(a.listens.map { JSONObject(it.toMap()) })).put("requires", JSONObject().put("api", a.level).put("addons", JSONArray(a.requires))).put("assets", assets)
                .put("app", appVersion).toString(2).toByteArray())
            entry("main.lua", lib.source.toByteArray())
            sources.forEach { (f, code) -> entry(f, code.toByteArray()) }
            blobs.forEach { (f, b) -> entry(f, b) }
        }
    }

    /** What a file someone opened is, read without changing anything: for the "add this?" question. */
    data class Peek(val addon: Boolean, val title: String, val detail: String, val replaces: Replace? = null)
    /**
     * The file has the id of an add-on already here. [same]: it comes from the Library item that one came from (an ordinary
     * update). Otherwise it is a different copy taking that add-on's place, and the add-ons built on it ([users]) would run its code.
     */
    data class Replace(val name: String, val from: String, val to: String, val same: Boolean, val users: List<String>)
    fun peek(db: Database? = null, fromItem: String? = null, origin: (String) -> String? = { null }, open: () -> InputStream): Peek {
        val head = open().use { it.readBounded(1) }
        if (head.size >= 2 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()) {
            var manifest: JSONObject? = null; var packed = 0
            ZipInputStream(open().buffered()).use { zip -> var n = 0; while (n++ < 700) { val e = zip.nextEntry ?: break
                when { e.name == "addon.json" -> manifest = JSONObject(String(zip.readBounded(60_000))); e.name.endsWith(".json", true) && e.name != "manifest.json" -> packed++ } } }
            manifest?.let { m ->
                require(m.optString("format") == "autom8-addon") { "That file isn't an Autom8 add-on" }
                val name = m.optString("name", m.optString("id")).take(100)
                val places = m.optJSONArray("contributes")?.let { arr -> (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optString("place") } }.orEmpty().distinct().mapNotNull { when (it) { Places.INSIGHTS -> "Insights"; Places.HOME -> "the Automations screen"; else -> null } }
                val existing = db?.let { d -> m.optString("id").takeIf { it.isNotBlank() }?.let { get(d, it) } }
                val replace = existing?.let { e -> val was = origin(e.id)
                    val users = dependents(db, e.id).map { it.name }
                    // Same source: the same Library item, or a file over a file nothing else is built on (your own add-on, updated).
                    Replace(e.name, e.version, m.optString("version", "1.0").take(20), was == fromItem && (was != null || users.isEmpty()), users) }
                return Peek(true, name, listOfNotNull("Version ${m.optString("version", "1.0").take(20)}" + m.optString("author").take(80).let { if (it.isBlank()) "" else ", by $it" }, m.optString("description").take(400).ifBlank { null },
                    if (places.isNotEmpty()) "Adds to: ${places.joinToString()}." else null,
                    m.optJSONObject("requires")?.optJSONArray("addons")?.let { arr -> (0 until minOf(arr.length(), 20)).mapNotNull { i -> (arr.optJSONObject(i)?.optString("id") ?: arr.optString(i)).ifBlank { null } } }?.takeIf { it.isNotEmpty() }?.let { ids -> "Needs: ${ids.joinToString { id -> db?.let { get(it, id) }?.name ?: "$id (not installed)" }}." }).joinToString("\n\n"), replaces = replace)
            }
            require(packed > 0) { "That zip has no automations or add-on in it" }
            return Peek(false, "$packed automation${if (packed == 1) "" else "s"}", "")
        }
        val o = runCatching { JSONObject(String(open().use { it.readBounded(AutomationPack.MAX_FILE) })) }.getOrNull()
        require(o != null && o.has("source") && o.has("name")) { "That file isn't an Autom8 automation or add-on" }
        return Peek(false, o.optString("name").take(120), "")
    }

    /** True when the zip is an add-on (addon.json at its top) rather than a pack of automations. */
    fun isAddon(input: InputStream): Boolean = runCatching {
        ZipInputStream(input.buffered()).use { zip -> var n = 0; while (n++ < 700) { val e = zip.nextEntry ?: return@use false; if (e.name == "addon.json") return@use true }; false }
    }.getOrDefault(false)

    private val TRIGGER = Regex("[a-z][A-Za-z.]{0,40}")
    /** Installs an add-on file, or updates the add-on with the same id when it is already here. It arrives switched off and without access. */
    fun install(context: Context, input: InputStream): Installed {
        val app = context.autom8; val db = app.db
        var manifest: JSONObject? = null; val texts = linkedMapOf<String, String>(); val old = sortedMapOf<String, String>(); var oldAssets: String? = null; val files = linkedMapOf<String, ByteArray>(); var total = 0L
        ZipInputStream(input.buffered()).use { zip ->
            var count = 0
            while (true) {
                val e = zip.nextEntry ?: break
                if (e.isDirectory) continue
                require(++count <= 600) { "The add-on has too many files" }
                val name = e.name; require(!name.contains("..") && !name.startsWith("/") && !name.contains('\\')) { "The add-on has a bad file name" }
                when {
                    name == "addon.json" -> manifest = JSONObject(String(zip.readBounded(60_000)))
                    name.endsWith(".autom8.json") -> old[name] = String(zip.readBounded(AutomationPack.MAX_FILE))
                    name == "assets/index.json" -> oldAssets = String(zip.readBounded(200_000))
                    name.endsWith(".lua") -> { val b = zip.readBounded(AutomationPack.MAX_FILE - 20_000); require(b.size <= AutomationPack.MAX_FILE - 20_000) { "$name is too long" }; texts[name] = String(b) }
                    name.startsWith("assets/") -> { val b = zip.readBounded(MAX_ASSET); require(b.size <= MAX_ASSET) { "An asset in the add-on is over ${MAX_ASSET / 1_000_000} MB" }; total += b.size; require(total <= MAX_TOTAL) { "The add-on's assets are over ${MAX_TOTAL / 1_000_000} MB" }; files[name] = b }
                }
            }
        }
        val m = manifest ?: error("That file isn't an add-on (no addon.json)")
        require(m.optString("format") == "autom8-addon") { "That file isn't an Autom8 add-on" }
        // Files exported by Autom8 0.4.2 (schema 1) kept the code as exported automations: read them as today's layout.
        if (m.optInt("schema") == 1) {
            texts["main.lua"] = JSONObject(old["library.autom8.json"] ?: error("The add-on has no code")).optString("source")
            val scripts = JSONArray()
            old.filterKeys { it.startsWith("automations/") }.values.forEachIndexed { i, text ->
                val o = JSONObject(text); val file = "scripts/old-$i.lua"; texts[file] = o.optString("source")
                val triggers = JSONArray().put(JSONObject().put("type", o.optString("trigger")).apply { o.optJSONObject("triggerOptions")?.let { put("options", it) } })
                o.optJSONArray("extraTriggers")?.let { x -> for (j in 0 until x.length()) x.optJSONObject(j)?.let { t -> triggers.put(JSONObject().put("type", t.optString("type")).apply { t.optJSONObject("options")?.let { put("options", it) } }) } }
                scripts.put(JSONObject().put("file", file).put("name", o.optString("name")).put("timeout", o.optInt("timeoutSeconds", 60)).put("triggers", triggers))
            }
            m.put("scripts", scripts); oldAssets?.let { m.put("assets", JSONArray(it)) }; m.put("schema", SCHEMA)
        }
        require(m.optInt("schema") == SCHEMA) { if (m.optInt("schema") > SCHEMA) "This add-on needs a newer Autom8. Update the app and try again." else "That add-on file can't be read." }
        val needs = m.optJSONObject("requires")?.optInt("api", 1) ?: 1
        require(needs <= API) { "${m.optString("name", "This add-on")} needs a newer Autom8 (add-on level $needs; this app has $API). Update the app and try again." }
        val id = m.getString("id"); val existing = get(db, id)
        idProblem(app.registry, db, id, replacing = id)?.let { error("Can't add this add-on: $it") }
        val code = texts["main.lua"] ?: error("The add-on has no code (main.lua)")
        val name = m.optString("name", id).ifBlank { id }.take(100)
        val problems = mutableListOf<String>()
        // A new version arrives switched off: the old one is switched off properly first (what builds on it goes off
        // with it, and comes back when the new one is switched on).
        if (existing?.on == true) runCatching { setOn(context, existing, false) { emptySet() } }
        // What the old version did by itself goes; the code is replaced in place so automations that call it keep working.
        existing?.let { old -> (old.automations + runners(db, old).values).forEach { x -> if (db.automation(x) != null) dev.autom8.runtime.Scheduler.delete(context, x) }; db.removeValue("settings", "addon.runners.${old.id}")
            // Their past runs stay the add-on's: filed under its code, which is kept, so history still says whose they were.
            db.moveRuns(old.automations + runners(db, old).values, old.library) }
        val library = (existing?.let { library(db, it) } ?: Automation(name = name, trigger = "module", source = code)).copy(name = name, source = code, grants = emptySet())
        db.save(library); db.set("settings", "editorMode.${library.id}", "lua")
        val scripts = m.optJSONArray("scripts")?.let { arr -> (0 until minOf(arr.length(), 40)).mapNotNull { arr.optJSONObject(it) } }.orEmpty().mapNotNull { o ->
            val file = o.optString("file"); val label = o.optString("name").ifBlank { file.substringAfterLast('/').removeSuffix(".lua") }.take(100)
            try {
                val source = texts[file] ?: error("$file is missing")
                val triggers = o.optJSONArray("triggers")?.let { t -> (0 until minOf(t.length(), 20)).map { i -> t.optJSONObject(i)?.let { x -> x.getString("type") to (Json.decode(x.optJSONObject("options")?.toString() ?: "null") as? Map<*, *>) } ?: (t.getString(i) to null) } }.orEmpty()
                require(triggers.isNotEmpty()) { "it has no trigger" }; triggers.forEach { require(it.first.matches(TRIGGER) && it.first != "module") { "unknown trigger ${it.first}" } }
                val x = Automation(name = label, source = source, trigger = triggers[0].first, timeoutSeconds = o.optInt("timeout", 60).coerceIn(1, 600)); db.save(x); db.set("settings", "editorMode.${x.id}", "lua")
                triggers[0].second?.let { db.set("settings", "trigger.${x.id}", it) }
                val extras = triggers.drop(1).mapIndexed { i, (type, options) -> val key = "t${i + 1}"; options?.let { db.set("settings", "trigger.${x.id}#$key", it) }; mapOf("type" to type, "key" to key) }
                if (extras.isNotEmpty()) db.set("settings", "triggers.extra.${x.id}", extras)
                x.id
            } catch (e: Exception) { problems += "$label: ${(e.message ?: "couldn't be read").take(60)}"; null }
        }
        val assets = m.optJSONArray("assets")?.let { arr -> (0 until minOf(arr.length(), 200)).mapNotNull { arr.optJSONObject(it) } }.orEmpty().mapNotNull { o ->
            val file = o.optString("file"); val bytes = files[file]; val assetName = o.optString("name").ifBlank { file.substringAfterLast('/').substringBeforeLast('.') }
            if (bytes == null) { problems += "$file is missing"; return@mapNotNull null }
            app.assets.byName(assetName)?.takeIf { it.size == bytes.size.toLong() }?.let { return@mapNotNull it.id }
            try {
                val fileName = file.substringAfterLast('/').replace(Regex("[^A-Za-z0-9._ -]+"), "_").takeLast(80).ifBlank { "file" }
                val mime = o.optString("mime").ifBlank { java.net.URLConnection.guessContentTypeFromName(fileName) ?: "application/octet-stream" }
                val created = app.assets.create(assetName, fileName, mime, bytes, "addon")
                app.assets.save(created.copy(folder = o.optString("folder").take(40), description = o.optString("description").take(300))).id
            } catch (e: Exception) { problems += "$assetName: ${(e.message ?: "couldn't be saved").take(60)}"; null }
        }
        // Settings may run to 120 (they fold into groups); other lists stop at 40.
        fun maps(key: String) = m.optJSONArray(key)?.let { arr -> (0 until minOf(arr.length(), if (key == "settings") 120 else 40)).mapNotNull { i -> Json.decode(arr.optJSONObject(i)?.toString() ?: "null") as? Map<*, *> } }.orEmpty()
        val addon = UserAddon(id, name, m.optString("version", "1.0").take(20), m.optString("author").take(80), m.optString("description").take(400), library.id, scripts,
            (existing?.assets.orEmpty() + assets).distinct(), imported = true, on = false, settings = maps("settings").mapNotNull { AddonSetting.from(it) }.distinctBy { it.key },
            contributes = maps("contributes").mapNotNull { Contribution.from(it) }.distinct(), pages = maps("pages").mapNotNull { AddonPage.from(it) }.distinctBy { it.id },
            requires = m.optJSONObject("requires")?.optJSONArray("addons")?.let { arr -> (0 until minOf(arr.length(), 20)).mapNotNull { i -> (arr.optJSONObject(i)?.optString("id") ?: arr.optString(i)).takeIf { it.matches(ID) && it != id } } }.orEmpty().distinct(),
            listens = maps("listens").mapNotNull { Listen.from(it) }.distinct().take(40), level = needs,
            access = m.optJSONArray("access")?.let { arr -> (0 until minOf(arr.length(), 40)).map { arr.optString(it) } }.orEmpty().filter { it.matches(Regex("[A-Za-z]{2,40}")) }.toSet(),
            icon = m.optString("icon").take(24), howto = m.optString("howto").take(2000), categories = UserAddon.words(m.optJSONArray("categories")), devices = UserAddon.words(m.optJSONArray("devices")))
        save(db, addon); app.refreshRegistry()
        return Installed(addon, existing != null, scripts.size, assets.size, problems)
    }
}
