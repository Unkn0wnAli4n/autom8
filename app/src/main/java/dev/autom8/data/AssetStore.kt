package dev.autom8.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** A file the user imported (or an automation created) that automations can use: sounds, images, text, video, documents. */
data class Asset(val id: String, val name: String, val kind: String, val mime: String, val size: Long, val fileName: String, val created: Long, val description: String = "", val source: String = "imported") {
    fun toJson() = JSONObject().put("id", id).put("name", name).put("kind", kind).put("mime", mime).put("size", size).put("fileName", fileName).put("created", created).put("description", description).put("source", source)
    val label get() = when (kind) { "image" -> "Image"; "audio" -> "Sound"; "video" -> "Video"; "text" -> "Text"; "document" -> "Document"; else -> "File" }
    companion object {
        fun fromJson(o: JSONObject) = Asset(o.getString("id"), o.getString("name"), o.getString("kind"), o.getString("mime"), o.getLong("size"), o.getString("fileName"), o.getLong("created"), o.optString("description"), o.optString("source", "imported"))
        fun kindOf(mime: String, fileName: String): String {
            val ext = fileName.substringAfterLast('.', "").lowercase()
            return when {
                mime.startsWith("image/") -> "image"
                mime.startsWith("audio/") || ext in setOf("mp3", "m4a", "wav", "ogg", "opus", "flac", "aac") -> "audio"
                mime.startsWith("video/") -> "video"
                mime.startsWith("text/") || mime in setOf("application/json", "application/xml", "application/x-lua") || ext in setOf("txt", "md", "json", "csv", "lua", "xml", "html", "yaml", "yml") -> "text"
                mime == "application/pdf" || ext in setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx") -> "document"
                else -> "file"
            }
        }
    }
}

/** Assets live in files/assets/<id>/<file>; their metadata is a JSON row in the key-value table. */
class AssetStore(private val context: Context, private val db: Database) {
    private val root get() = File(context.filesDir, "assets").apply { mkdirs() }
    fun all(): List<Asset> = db.values(NS).values.mapNotNull { runCatching { Asset.fromJson(JSONObject(it.toString())) }.getOrNull() }.sortedBy { it.name.lowercase() }
    fun get(id: String): Asset = db.get(NS, id)?.let { Asset.fromJson(JSONObject(it.toString())) } ?: error("Asset not found. It may have been deleted.")
    fun byName(name: String): Asset? = all().firstOrNull { it.name == name || it.name.equals(name, true) }
    fun file(a: Asset): File = File(File(root, a.id), a.fileName)

    /** Copies a picked file in. Names become Lua identifiers (assets.Name) and stay unique. */
    fun import(uri: Uri, preferredName: String? = null): Asset {
        val resolver = context.contentResolver
        var display = "asset"; var size = -1L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c -> if (c.moveToFirst()) { display = c.getString(0) ?: display; size = if (c.isNull(1)) -1 else c.getLong(1) } }
        require(size < 0 || size <= MAX_BYTES) { "Files up to ${MAX_BYTES / 1_000_000} MB can be imported" }
        val mime = resolver.getType(uri) ?: "application/octet-stream"
        val id = UUID.randomUUID().toString()
        val fileName = display.replace(Regex("[^A-Za-z0-9._ -]"), "_").take(80).ifBlank { "asset" }
        val dir = File(root, id).apply { mkdirs() }
        val out = File(dir, fileName)
        try {
            resolver.openInputStream(uri)!!.use { input -> out.outputStream().use { o -> val buf = ByteArray(65536); var total = 0L; while (true) { val n = input.read(buf); if (n < 0) break; total += n; require(total <= MAX_BYTES) { "File is larger than ${MAX_BYTES / 1_000_000} MB" }; o.write(buf, 0, n) } } }
        } catch (e: Exception) { dir.deleteRecursively(); throw e }
        return save(Asset(id, uniqueName(preferredName ?: display.substringBeforeLast('.')), Asset.kindOf(mime, fileName), mime, out.length(), fileName, System.currentTimeMillis()))
    }

    /** Stores bytes produced on the device (screenshots, speech) as a new asset. */
    fun create(name: String, fileName: String, mime: String, bytes: ByteArray, source: String): Asset {
        require(bytes.size <= MAX_BYTES)
        val id = UUID.randomUUID().toString()
        val f = File(File(root, id).apply { mkdirs() }, fileName); f.writeBytes(bytes)
        return save(Asset(id, uniqueName(name), Asset.kindOf(mime, fileName), mime, f.length(), fileName, System.currentTimeMillis(), source = source))
    }

    fun save(a: Asset): Asset { db.set(NS, a.id, a.toJson().toString()); return a }
    fun rename(id: String, name: String): Asset { val a = get(id); val n = identifier(name); require(n == a.name || byName(n) == null) { "Another asset is called $n" }; return save(a.copy(name = n)) }
    fun describe(id: String, description: String) = save(get(id).copy(description = description.take(300)))
    fun delete(id: String) { File(root, id).deleteRecursively(); db.removeValue(NS, id) }

    private fun uniqueName(raw: String): String {
        val base = identifier(raw); var n = base; var i = 2
        while (byName(n) != null) n = base + i++
        return n
    }
    companion object {
        const val NS = "assets"
        const val MAX_BYTES = 100_000_000L
        /** "my clip (2).mp3" → "MyClip2": a stable Lua identifier. */
        fun identifier(raw: String): String {
            val words = raw.split(Regex("[^A-Za-z0-9]+")).filter { it.isNotEmpty() }
            val joined = words.joinToString("") { it.replaceFirstChar { c -> c.uppercase() } }.take(48)
            return if (joined.isEmpty()) "Asset" else if (joined[0].isDigit()) "A$joined" else joined
        }
    }
}

/** Resolves what a script passed as an asset: assets.Name, a table with id (from ui.screenshot), or a name string. */
fun AssetStore.resolve(registry: dev.autom8.core.Registry, value: Any?): Asset {
    val m = value as? Map<*, *>
    (m?.get("id") as? String)?.let { return get(it) }
    (m?.get("__symbol") as? String)?.let { return get(registry.symbol(it).canonical) }
    (value as? String)?.let { s -> return byName(s) ?: get(s) }
    error("Expected an asset, such as assets.Name")
}
fun Asset.view() = mapOf("id" to id, "name" to name, "kind" to kind, "mime" to mime, "size" to size, "description" to description)
