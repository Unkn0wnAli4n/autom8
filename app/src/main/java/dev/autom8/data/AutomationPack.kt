package dev.autom8.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Automations as files you can move between phones: one .autom8.json each, or many in a .zip.
 * A file carries the automation, its trigger settings, extra triggers, icon and editor mode. It never carries
 * access grants, API keys, run history, stored data or assets, and everything arrives switched off.
 */
object AutomationPack {
    const val MAX_FILE = 220_000
    const val MAX_ENTRIES = 500
    data class Result(val added: List<Automation>, val skipped: Int, val failed: List<String>) {
        val summary: String get() = buildString {
            append(if (added.isEmpty()) "Nothing new to import" else "Imported ${added.size} automation${if (added.size == 1) "" else "s"}, switched off and without access grants")
            if (skipped > 0) append(" · $skipped already here")
            if (failed.isNotEmpty()) append(" · ${failed.size} couldn't be read (${failed.first()})")
        }
    }

    private fun json(v: Any?): Any = Json.encode(v).let { if (it.startsWith("[")) JSONArray(it) else JSONObject(it) }

    fun one(db: Database, a: Automation): JSONObject {
        val o = JSONObject().put("schema", 1).put("name", a.name).put("source", a.source).put("trigger", a.trigger).put("timeoutSeconds", a.timeoutSeconds).put("group", a.group)
        (db.get("settings", "trigger.${a.id}") as? Map<*, *>)?.let { o.put("triggerOptions", json(it)) }
        val extras = (db.get("settings", "triggers.extra.${a.id}") as? List<*>).orEmpty().mapNotNull { e ->
            val m = e as? Map<*, *> ?: return@mapNotNull null
            val type = m["type"] as? String ?: return@mapNotNull null; val key = m["key"] as? String ?: return@mapNotNull null
            JSONObject().put("type", type).put("key", key).apply { (db.get("settings", "trigger.${a.id}#$key") as? Map<*, *>)?.let { put("options", json(it)) } }
        }
        if (extras.isNotEmpty()) o.put("extraTriggers", JSONArray(extras))
        (db.get("settings", "look.${a.id}") as? Map<*, *>)?.let { o.put("look", json(it)) }
        (db.get("settings", "editorMode.${a.id}") as? String)?.let { o.put("editorMode", it) }
        return o
    }

    /** Writes [list] as a zip: manifest.json plus automations/NN-name.autom8.json. */
    fun write(db: Database, list: List<Automation>, out: OutputStream, version: String) {
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(JSONObject().put("format", "autom8-automations").put("schema", 1).put("app", version).put("count", list.size).put("exported", System.currentTimeMillis()).toString(2).toByteArray())
            zip.closeEntry()
            list.forEachIndexed { i, a ->
                val slug = a.name.replace(Regex("[^A-Za-z0-9_-]+"), "_").trim('_').take(60).ifEmpty { "automation" }
                zip.putNextEntry(ZipEntry("automations/%03d-%s.autom8.json".format(i + 1, slug)))
                zip.write(one(db, a).toString(2).toByteArray()); zip.closeEntry()
            }
        }
    }


    /** Adds one exported automation. Returns null when the very same automation is already here. */
    /** Adds the automation in [source]; with [replace] (one of the same name), its code and settings go into that one instead, which keeps its id, on/off, access, history and values. */
    fun add(db: Database, source: String, replace: Automation? = null): Automation? {
        require(source.length <= MAX_FILE) { "File exceeds ${MAX_FILE / 1000} KB" }
        val o = JSONObject(source); require(o.getInt("schema") == 1) { "Unsupported automation schema" }
        val trigger = o.optString("trigger", "manual"); require(trigger.matches(TRIGGER)) { "Unknown trigger" }
        val name = o.getString("name").take(120); val code = o.getString("source")
        val existing = db.automations()
        if (existing.any { it.name == name && it.source == code && it.trigger == trigger }) return null
        if (replace != null && replace.name.equals(name, true) && (trigger == "module") == (replace.trigger == "module")) {
            val a = replace.copy(source = code, trigger = trigger, timeoutSeconds = o.optInt("timeoutSeconds", replace.timeoutSeconds).coerceIn(1, 86_400), updated = System.currentTimeMillis())
            db.save(a)
            o.optJSONObject("triggerOptions")?.let { db.set("settings", "trigger.${a.id}", Json.decode(it.toString()) as Map<*, *>) }
            o.optString("editorMode").takeIf { it == "lua" || it == "blocks" }?.let { db.set("settings", "editorMode.${a.id}", it) }
            return a
        }
        // A taken name gets a number ("Name 2"), modules too: require("Name") keeps loading the one already here.
        val unique = AutomationRefs.free(db, name)
        val a = Automation(name = unique, source = code, trigger = trigger, timeoutSeconds = o.optInt("timeoutSeconds", 120).coerceIn(1, 86_400), group = o.optString("group", "").take(60))
        db.save(a) // switched off, no grants
        fun options(v: JSONObject?) = v?.let { Json.decode(it.toString()) as? Map<*, *> }
        options(o.optJSONObject("triggerOptions"))?.let { db.set("settings", "trigger.${a.id}", it) }
        val extras = o.optJSONArray("extraTriggers")?.let { arr -> (0 until minOf(arr.length(), 20)).mapNotNull { arr.optJSONObject(it) } }.orEmpty().mapNotNull { e ->
            val type = e.optString("type"); val key = e.optString("key")
            if (!type.matches(TRIGGER) || !key.matches(Regex("[A-Za-z0-9-]{1,40}"))) return@mapNotNull null
            options(e.optJSONObject("options"))?.let { db.set("settings", "trigger.${a.id}#$key", it) }
            mapOf("type" to type, "key" to key)
        }
        if (extras.isNotEmpty()) db.set("settings", "triggers.extra.${a.id}", extras)
        options(o.optJSONObject("look"))?.let { db.set("settings", "look.${a.id}", it) }
        o.optString("editorMode").takeIf { it == "lua" || it == "blocks" }?.let { db.set("settings", "editorMode.${a.id}", it) }
        return a
    }
    private val TRIGGER = Regex("[a-z][A-Za-z.]{0,40}")

    /** Reads a .autom8.json file or a zip of them; which one is told from the first bytes. */
    fun read(db: Database, input: InputStream, replace: Automation? = null): Result {
        val buffered = input.buffered(); buffered.mark(4)
        val head = ByteArray(2); val got = buffered.read(head); buffered.reset()
        val added = mutableListOf<Automation>(); var skipped = 0; val failed = mutableListOf<String>()
        fun take(label: String, bytes: ByteArray) {
            try { add(db, String(bytes))?.let { added += it } ?: skipped++ } catch (e: Exception) { failed += "$label: ${(e.message ?: "not an automation").take(80)}" }
        }
        if (got == 2 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()) {
            ZipInputStream(buffered).use { zip ->
                var count = 0
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val label = entry.name.substringAfterLast('/')
                    if (entry.isDirectory || !label.endsWith(".json", true) || label.equals("manifest.json", true)) continue
                    require(++count <= MAX_ENTRIES) { "The zip holds more than $MAX_ENTRIES automations" }
                    val bytes = zip.readBounded(MAX_FILE)
                    if (bytes.size > MAX_FILE) failed += "$label: exceeds ${MAX_FILE / 1000} KB" else take(label, bytes)
                }
                require(count > 0) { "No automations in that zip" }
            }
        } else {
            val bytes = buffered.readBounded(MAX_FILE); require(bytes.size <= MAX_FILE) { "File exceeds ${MAX_FILE / 1000} KB" }
            add(db, String(bytes), replace)?.let { added += it } ?: skipped++
        }
        return Result(added, skipped, failed)
    }
}
