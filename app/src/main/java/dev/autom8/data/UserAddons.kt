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
                     val on: Boolean = false, val settings: List<AddonSetting> = emptyList()) {
    fun toMap(): Map<String, Any?> = mapOf("id" to id, "name" to name, "version" to version, "author" to author, "description" to description, "library" to library, "automations" to automations, "assets" to assets, "imported" to imported,
        "on" to on, "settings" to settings.map { it.toMap() })
    companion object {
        fun from(m: Map<*, *>) = UserAddon(m["id"].toString(), m["name"].toString(), m["version"]?.toString() ?: "1.0", m["author"]?.toString().orEmpty(), m["description"]?.toString().orEmpty(), m["library"]?.toString().orEmpty(),
            (m["automations"] as? List<*>).orEmpty().map { it.toString() }, (m["assets"] as? List<*>).orEmpty().map { it.toString() }, m["imported"] == true, m["on"] == true,
            (m["settings"] as? List<*>).orEmpty().mapNotNull { (it as? Map<*, *>)?.let { s -> AddonSetting.from(s) } })
    }
}
/** One thing the person using an add-on can change without touching its code. type: text, number or switch. */
data class AddonSetting(val key: String, val label: String, val type: String = "text", val default: Any? = null) {
    fun toMap(): Map<String, Any?> = mapOf("key" to key, "label" to label, "type" to type, "default" to default)
    /** [raw] as this setting's type, or its default when it doesn't fit. */
    fun coerce(raw: Any?): Any? = when (type) {
        "number" -> (raw as? Number)?.toDouble() ?: raw?.toString()?.trim()?.toDoubleOrNull() ?: (default as? Number)?.toDouble() ?: 0.0
        "switch" -> raw as? Boolean ?: (default == true)
        else -> raw?.toString() ?: default?.toString().orEmpty()
    }
    companion object {
        private val KEY = Regex("[A-Za-z_][A-Za-z0-9_]{0,31}")
        fun from(m: Map<*, *>): AddonSetting? {
            val key = m["key"]?.toString() ?: return null; if (!key.matches(KEY)) return null
            val type = m["type"]?.toString().takeIf { it == "number" || it == "switch" } ?: "text"
            return AddonSetting(key, m["label"]?.toString()?.take(60).orEmpty().ifBlank { key }, type, m["default"]).let { it.copy(default = it.coerce(m["default"])) }
        }
    }
}

object UserAddons {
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

    /** "Camera ring" → "camera_ring". */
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
    fun functions(source: String): List<Function> {
        val returned = Regex("(?m)^return[ \\t]+([A-Za-z_]\\w*)[ \\t]*$").findAll(source).lastOrNull()?.groupValues?.get(1)
        return FUNCTION.findAll(source).filter { returned == null || it.groupValues[2] == returned }.map { m ->
            Function(m.groupValues[3], m.groupValues[4].split(',').map { it.trim() }.filter { it.isNotEmpty() && it != "..." },
                m.groupValues[1].lines().map { it.trim().removePrefix("---").trim() }.filter { it.isNotEmpty() }.joinToString(" "))
        }.filter { !it.name.startsWith("_") }.distinctBy { it.name }.toList()
    }

    /** Every add-on's functions as `id.name`, for completion, the reference and the script checker. */
    fun populate(db: Database, r: Registry) {
        all(db).forEach { a ->
            val lib = library(db, a) ?: return@forEach
            // The access the add-on's code uses: whoever calls its functions needs it too.
            val needs = r.capabilities().filter { c -> c.permission != null && Regex("(^|[^\\w.])" + Regex.escape(c.path) + "\\s*\\(").containsMatchIn(lib.source) }.mapNotNull { it.permission }.toSet()
            functions(lib.source).forEach { f ->
                runCatching { r.register(Capability("${a.id}.${f.name}", f.doc.ifBlank { "From the ${a.name} add-on." }, f.params.map { Parameter(it, "any", "", false) }, "any", positional = true, addon = a.id, needs = needs)) }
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
    fun has(db: Database, a: UserAddon, function: String) = library(db, a)?.let { lib -> functions(lib.source).any { it.name == function } } == true

    /** What the person has set, with defaults filled in: this is `id.settings` in scripts. */
    fun values(db: Database, a: UserAddon): Map<String, Any?> { val saved = db.values("addon.settings.${a.id}"); return a.settings.associate { it.key to it.coerce(saved[it.key]) } }
    fun settingsFor(db: Database, id: String): Map<String, Any?> = get(db, id)?.let { values(db, it) }.orEmpty()
    fun setValue(db: Database, a: UserAddon, key: String, value: Any?) { a.settings.firstOrNull { it.key == key }?.let { db.set("addon.settings.${a.id}", key, it.coerce(value)) } }

    /** Runs one of the add-on's own functions (start, open) with [grants], through a small hidden automation. */
    fun call(context: Context, a: UserAddon, function: String, grants: Set<String>) {
        val db = context.autom8.db; if (!has(db, a, function)) return
        val known = runners(db, a); val source = "return ${a.id}.$function()"
        val runner = (known[function]?.let { db.automation(it) } ?: Automation(name = "${a.name} · $function", source = source, timeoutSeconds = 120)).copy(name = "${a.name} · $function", source = source, grants = grants)
        db.save(runner); db.set("settings", "addon.runners.${a.id}", known + (function to runner.id))
        dev.autom8.runtime.Scheduler.enqueue(context, runner)
    }

    /**
     * Switches the add-on on or off. On: what it does by itself starts listening, each script with the access it needs
     * ([grantsFor]), and its start function runs. Off: everything it was doing stops and anything it drew goes away.
     */
    fun setOn(context: Context, a: UserAddon, on: Boolean, grantsFor: (Automation) -> Set<String>): UserAddon {
        val app = context.autom8; val db = app.db
        val next = a.copy(on = on); save(db, next)
        a.automations.mapNotNull { db.automation(it) }.forEach { x ->
            val y = x.copy(enabled = on, grants = if (on) grantsFor(x) else x.grants); db.save(y)
            dev.autom8.runtime.Scheduler.configure(context, y); if (!on) dev.autom8.runtime.Scheduler.cancel(context, y.id)
        }
        if (on) library(db, a)?.let { call(context, next, "start", grantsFor(it)) }
        else runners(db, a).values.forEach { dev.autom8.runtime.Scheduler.cancel(context, it) }
        return next
    }

    /** Removes the add-on: its code, what it does by itself and its settings. Assets go too when it was imported; your own assets stay. */
    fun delete(context: Context, a: UserAddon) {
        val app = context.autom8; val db = app.db
        (a.automations + runners(db, a).values + a.library).forEach { id -> if (db.automation(id) != null) dev.autom8.runtime.Scheduler.delete(context, id) }
        if (a.imported) a.assets.forEach { id -> runCatching { app.assets.delete(id) } }
        db.values("addon.settings.${a.id}").keys.forEach { db.removeValue("addon.settings.${a.id}", it) }
        db.removeValue("settings", "addon.runners.${a.id}"); db.removeValue(NS, a.id); app.refreshRegistry()
    }

    private fun slug(s: String) = s.replace(Regex("[^A-Za-z0-9_-]+"), "_").trim('_').take(60).ifEmpty { "item" }
    fun fileName(a: UserAddon) = "${slug(a.name)}-${a.version.replace(Regex("[^A-Za-z0-9._-]+"), "_").take(20)}.autom8"

    /** Writes the add-on as a zip: addon.json, library.autom8.json, automations/… (what it does by itself), assets/…. No access grants, keys, data or the person's own settings. */
    fun write(context: Context, a: UserAddon, out: OutputStream, appVersion: String) {
        val app = context.autom8; val db = app.db
        val lib = library(db, a) ?: error("This add-on's code was deleted")
        ZipOutputStream(out).use { zip ->
            fun entry(name: String, bytes: ByteArray) { zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry() }
            entry("addon.json", JSONObject().put("format", "autom8-addon").put("schema", 1).put("id", a.id).put("name", a.name).put("version", a.version).put("author", a.author)
                .put("description", a.description).put("settings", JSONArray(a.settings.map { JSONObject(it.toMap()) })).put("app", appVersion).put("exported", System.currentTimeMillis()).toString(2).toByteArray())
            entry("library.autom8.json", AutomationPack.one(db, lib).toString(2).toByteArray())
            a.automations.mapNotNull { db.automation(it) }.forEachIndexed { i, x -> entry("automations/%03d-%s.autom8.json".format(i + 1, slug(x.name)), AutomationPack.one(db, x).toString(2).toByteArray()) }
            val index = JSONArray(); var total = 0L
            a.assets.mapNotNull { id -> runCatching { app.assets.get(id) }.getOrNull() }.forEachIndexed { i, asset ->
                require(asset.size <= MAX_ASSET) { "${asset.name} is over ${MAX_ASSET / 1_000_000} MB: too big to pack in an add-on" }
                total += asset.size; require(total <= MAX_TOTAL) { "The assets add up to more than ${MAX_TOTAL / 1_000_000} MB" }
                val file = "assets/%03d-%s".format(i + 1, asset.fileName.replace(Regex("[^A-Za-z0-9._-]+"), "_").takeLast(80))
                entry(file, app.assets.bytes(asset))
                index.put(JSONObject().put("file", file).put("name", asset.name).put("fileName", asset.fileName).put("mime", asset.mime).put("folder", asset.folder).put("description", asset.description))
            }
            if (index.length() > 0) entry("assets/index.json", index.toString(2).toByteArray())
        }
    }

    /** What a file someone opened is, read without changing anything: for the "add this?" question. */
    data class Peek(val addon: Boolean, val title: String, val detail: String)
    fun peek(open: () -> InputStream): Peek {
        val head = open().use { it.readBounded(1) }
        if (head.size >= 2 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()) {
            var manifest: JSONObject? = null; var scripts = 0; var files = 0; var packed = 0
            ZipInputStream(open().buffered()).use { zip -> var n = 0; while (n++ < 700) { val e = zip.nextEntry ?: break
                when { e.name == "addon.json" -> manifest = JSONObject(String(zip.readBounded(20_000))); e.name.startsWith("automations/") && e.name.endsWith(".json", true) -> { scripts++; packed++ }
                    e.name.startsWith("assets/") && e.name != "assets/index.json" -> files++; e.name.endsWith(".json", true) && e.name != "manifest.json" && e.name != "library.autom8.json" -> packed++ } } }
            manifest?.let { m ->
                require(m.optString("format") == "autom8-addon") { "That file isn't an Autom8 add-on" }
                val name = m.optString("name", m.optString("id")).take(100)
                return Peek(true, name, listOfNotNull("Version ${m.optString("version", "1.0").take(20)}" + m.optString("author").take(80).let { if (it.isBlank()) "" else ", by $it" }, m.optString("description").take(400).ifBlank { null },
                    listOfNotNull(if (scripts > 0) "$scripts script${if (scripts == 1) "" else "s"} of its own" else null, if (files > 0) "$files asset${if (files == 1) "" else "s"}" else null).joinToString(" and ").ifBlank { null }?.let { "Comes with $it." }).joinToString("\n\n"))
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
        ZipInputStream(input.buffered()).use { zip -> var n = 0; while (n++ < 50) { val e = zip.nextEntry ?: return@use false; if (e.name == "addon.json") return@use true }; false }
    }.getOrDefault(false)

    /** Installs an add-on zip, or updates the add-on of the same name in scripts when it is already here. Automations arrive switched off and without access. */
    fun install(context: Context, input: InputStream): Installed {
        val app = context.autom8; val db = app.db
        var manifest: JSONObject? = null; var libraryJson: String? = null; var index: JSONArray? = null
        val automations = mutableListOf<Pair<String, String>>(); val files = linkedMapOf<String, ByteArray>(); var total = 0L
        ZipInputStream(input.buffered()).use { zip ->
            var count = 0
            while (true) {
                val e = zip.nextEntry ?: break
                if (e.isDirectory) continue
                require(++count <= 600) { "The add-on has too many files" }
                val name = e.name; require(!name.contains("..") && !name.startsWith("/")) { "The add-on has a bad file name" }
                when {
                    name == "addon.json" -> manifest = JSONObject(String(zip.readBounded(20_000)))
                    name == "library.autom8.json" -> libraryJson = String(zip.readBounded(AutomationPack.MAX_FILE).also { require(it.size <= AutomationPack.MAX_FILE) { "The add-on's code is too long" } })
                    name == "assets/index.json" -> index = JSONArray(String(zip.readBounded(200_000)))
                    name.startsWith("automations/") && name.endsWith(".json", true) -> { val b = zip.readBounded(AutomationPack.MAX_FILE); if (b.size <= AutomationPack.MAX_FILE) automations += name.substringAfterLast('/') to String(b) }
                    name.startsWith("assets/") -> { val b = zip.readBounded(MAX_ASSET); require(b.size <= MAX_ASSET) { "An asset in the add-on is over ${MAX_ASSET / 1_000_000} MB" }; total += b.size; require(total <= MAX_TOTAL) { "The add-on's assets are over ${MAX_TOTAL / 1_000_000} MB" }; files[name] = b }
                }
            }
        }
        val m = manifest ?: error("That zip isn't an add-on (no addon.json)")
        require(m.optString("format") == "autom8-addon" && m.optInt("schema") == 1) { "This add-on was made for a different version of Autom8" }
        val id = m.getString("id"); val existing = get(db, id)
        idProblem(app.registry, db, id, replacing = id)?.let { error("Can't add this add-on: $it") }
        val lib = JSONObject(libraryJson ?: error("The add-on has no code (library.autom8.json)")); val code = lib.getString("source")
        val name = m.optString("name", id).ifBlank { id }.take(100)
        val problems = mutableListOf<String>()
        // The library: replaced in place on an update so automations keep working.
        val library = existing?.let { library(db, it) }?.copy(name = name, source = code) ?: Automation(name = name, trigger = "module", source = code)
        db.save(library); db.set("settings", "editorMode.${library.id}", "lua")
        val added = automations.mapNotNull { (label, json) -> try { AutomationPack.add(db, json) } catch (e: Exception) { problems += "$label: ${(e.message ?: "not an automation").take(60)}"; null } }
        val assets = mutableListOf<String>()
        index?.let { arr -> for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue; val bytes = files[o.optString("file")] ?: continue
            val assetName = o.optString("name").ifBlank { "Asset" }
            val same = app.assets.byName(assetName)?.takeIf { it.size == bytes.size.toLong() }
            if (same != null) { assets += same.id; continue }
            try {
                val created = app.assets.create(assetName, o.optString("fileName").replace(Regex("[^A-Za-z0-9._ -]+"), "_").takeLast(80).ifBlank { "file" }, o.optString("mime", "application/octet-stream"), bytes, "addon")
                assets += app.assets.save(created.copy(folder = o.optString("folder").take(40), description = o.optString("description").take(300))).id
            } catch (e: Exception) { problems += "$assetName: ${(e.message ?: "couldn't be saved").take(60)}" }
        } }
        val addon = UserAddon(id, name, m.optString("version", "1.0").take(20), m.optString("author").take(80), m.optString("description").take(400), library.id,
            (existing?.automations.orEmpty().filter { db.automation(it) != null } + added.map { it.id }).distinct(), (existing?.assets.orEmpty() + assets).distinct(), imported = existing?.imported ?: true, on = false,
            settings = m.optJSONArray("settings")?.let { arr -> (0 until minOf(arr.length(), 40)).mapNotNull { i -> (Json.decode(arr.optJSONObject(i)?.toString() ?: "null") as? Map<*, *>)?.let { AddonSetting.from(it) } } }.orEmpty().distinctBy { it.key })
        // An update arrives switched off too: what it does may have changed, so it is turned on again by hand.
        existing?.takeIf { it.on }?.let { old -> old.automations.mapNotNull { db.automation(it) }.forEach { x -> db.save(x.copy(enabled = false)); dev.autom8.runtime.Scheduler.cancel(context, x.id) } }
        save(db, addon); app.refreshRegistry()
        return Installed(addon, existing != null, added.size, assets.size, problems)
    }
}
