package dev.autom8.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** A file the user imported (or an automation created) that automations can use: sounds, images, text, video, documents. */
data class Asset(val id: String, val name: String, val kind: String, val mime: String, val size: Long, val fileName: String, val created: Long, val description: String = "", val source: String = "imported", val uri: String = "", val folder: String = "") {
    /** Linked assets read a file in phone storage in place; nothing is copied into the app. */
    val linked get() = uri.isNotEmpty()
    fun toJson() = JSONObject().put("id", id).put("name", name).put("kind", kind).put("mime", mime).put("size", size).put("fileName", fileName).put("created", created).put("description", description).put("source", source).apply { if (uri.isNotEmpty()) put("uri", uri); if (folder.isNotEmpty()) put("folder", folder) }
    val label get() = when (kind) { "image" -> "Image"; "audio" -> "Sound"; "video" -> "Video"; "text" -> "Text"; "document" -> "Document"; else -> "File" }
    companion object {
        fun fromJson(o: JSONObject) = Asset(o.getString("id"), o.getString("name"), o.getString("kind"), o.getString("mime"), o.getLong("size"), o.getString("fileName"), o.getLong("created"), o.optString("description"), o.optString("source", "imported"), o.optString("uri"), o.optString("folder"))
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

/**
 * Files picked from phone storage are linked, not copied: the asset keeps the file's address and reads it where it is.
 * Assets made on the device (screenshots, speech, downloads) live in files/assets/<id>/<file>. Metadata is a JSON row in the key-value table.
 */
class AssetStore(private val context: Context, private val db: Database) {
    private val root get() = File(context.filesDir, "assets").apply { mkdirs() }
    private val links get() = File(context.cacheDir, "asset-links")
    fun all(): List<Asset> = db.values(NS).values.mapNotNull { runCatching { Asset.fromJson(JSONObject(it.toString())) }.getOrNull() }.sortedBy { it.name.lowercase() }
    fun get(id: String): Asset = db.get(NS, id)?.let { Asset.fromJson(JSONObject(it.toString())) } ?: error("Asset not found. It may have been deleted.")
    fun byName(name: String): Asset? = all().firstOrNull { it.name == name || it.name.equals(name, true) }

    /** Reads the asset wherever it lives. Use this rather than [file] whenever a stream will do. */
    fun open(a: Asset): java.io.InputStream {
        if (!a.linked) return file(a).inputStream()
        return try { context.contentResolver.openInputStream(Uri.parse(a.uri)) ?: throw java.io.FileNotFoundException() }
        catch (e: Exception) { error("${a.name} is linked to a file that was moved or deleted. Import it again.") }
    }
    fun bytes(a: Asset): ByteArray = open(a).use { it.readBytes() }
    fun text(a: Asset): String = bytes(a).decodeToString()
    fun bitmap(a: Asset, options: android.graphics.BitmapFactory.Options? = null): android.graphics.Bitmap? = open(a).use { android.graphics.BitmapFactory.decodeStream(it, null, options) }
    /** Points a player at the asset without copying it. */
    fun source(player: android.media.MediaPlayer, a: Asset) {
        if (!a.linked) return player.setDataSource(file(a).path)
        try { player.setDataSource(context, Uri.parse(a.uri)) } catch (e: Exception) { error("${a.name} is linked to a file that was moved or deleted. Import it again.") }
    }
    /** An address another app can read the asset from. */
    fun shareUri(a: Asset): Uri = if (a.linked) Uri.parse(a.uri) else androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.files", file(a))
    fun present(a: Asset): Boolean = if (!a.linked) file(a).isFile else runCatching { context.contentResolver.openFileDescriptor(Uri.parse(a.uri), "r")?.use { true } ?: false }.getOrDefault(false)

    /**
     * A real file, for code that needs a path (speech recognition, voice cloning). A linked asset is copied into the cache
     * for the moment and cleared again within the hour; the cache copy is reused while the original is unchanged.
     */
    fun file(a: Asset): File {
        if (!a.linked) return File(File(root, a.id), a.fileName)
        val now = System.currentTimeMillis()
        links.listFiles()?.forEach { if (it.name != a.id && now - it.lastModified() > KEEP_MS) it.deleteRecursively() }
        val dir = File(links, a.id); val f = File(dir, a.fileName)
        val (size, modified) = stat(Uri.parse(a.uri))
        if (f.isFile && f.length() > 0 && (size < 0 || size == f.length()) && f.lastModified() >= modified) { dir.setLastModified(now); return f }
        dir.mkdirs(); val part = File(dir, a.fileName + ".part")
        try { open(a).use { i -> part.outputStream().use { i.copyTo(it, 65536) } }; f.delete(); check(part.renameTo(f)) { "Can't read ${a.name}" } } catch (e: Exception) { part.delete(); throw e }
        dir.setLastModified(now)
        return f
    }

    /** Size and last-changed time of a picked file; -1 and 0 when the provider doesn't say. */
    private fun stat(uri: Uri): Pair<Long, Long> {
        fun column(name: String): Long? = runCatching { context.contentResolver.query(uri, arrayOf(name), null, null, null)?.use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null } }.getOrNull()
        return (column(OpenableColumns.SIZE) ?: -1L) to (column(android.provider.DocumentsContract.Document.COLUMN_LAST_MODIFIED) ?: 0L)
    }

    private fun link(uri: Uri): Boolean = uri.scheme == "content" && runCatching { context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION); true }.getOrDefault(false)
    private fun unlink(uri: String) {
        if (all().any { it.uri == uri }) return
        runCatching { context.contentResolver.releasePersistableUriPermission(Uri.parse(uri), android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    /**
     * Adds a picked file. A file in phone storage is linked where it is, so it takes no extra space; picking the same file
     * again returns the asset it already has. Only a file that can't be linked (a fresh camera photo, a one-off share) is copied in.
     * Names become Lua identifiers (assets.Name) and stay unique.
     */
    fun import(uri: Uri, preferredName: String? = null): Asset {
        val resolver = context.contentResolver
        all().firstOrNull { it.uri == uri.toString() }?.let { return it }
        var display = "asset"; var size = -1L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c -> if (c.moveToFirst()) { display = c.getString(0) ?: display; size = if (c.isNull(1)) -1 else c.getLong(1) } }
        require(size < 0 || size <= MAX_BYTES) { "Files up to ${MAX_BYTES / 1_000_000} MB can be imported" }
        val mime = resolver.getType(uri) ?: "application/octet-stream"
        val id = UUID.randomUUID().toString()
        val fileName = display.replace(Regex("[^A-Za-z0-9._ -]"), "_").take(80).ifBlank { "asset" }
        val name = preferredName ?: display.substringBeforeLast('.')
        if (link(uri)) return save(Asset(id, uniqueName(name), Asset.kindOf(mime, fileName), mime, size.coerceAtLeast(0), fileName, System.currentTimeMillis(), uri = uri.toString()))
        val dir = File(root, id).apply { mkdirs() }
        val out = File(dir, fileName)
        try {
            resolver.openInputStream(uri)!!.use { input -> out.outputStream().use { o -> val buf = ByteArray(65536); var total = 0L; while (true) { val n = input.read(buf); if (n < 0) break; total += n; require(total <= MAX_BYTES) { "File is larger than ${MAX_BYTES / 1_000_000} MB" }; o.write(buf, 0, n) } } }
        } catch (e: Exception) { dir.deleteRecursively(); throw e }
        return save(Asset(id, uniqueName(name), Asset.kindOf(mime, fileName), mime, out.length(), fileName, System.currentTimeMillis()))
    }

    /** Turns a linked asset into the app's own copy. Needed before changing it, so the file in phone storage is never edited. */
    fun own(a: Asset): Asset {
        if (!a.linked) return a
        val kept = a.copy(uri = ""); val out = file(kept); out.parentFile?.mkdirs()
        try { open(a).use { i -> out.outputStream().use { i.copyTo(it, 65536) } } } catch (e: Exception) { out.parentFile?.deleteRecursively(); throw e }
        save(kept.copy(size = out.length())); File(links, a.id).deleteRecursively(); unlink(a.uri)
        return get(a.id)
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
    /** Folders only organise the Assets page; scripts keep using assets.Name whatever folder it is in. */
    fun folders(): List<String> = all().map { it.folder }.filter { it.isNotEmpty() }.distinct().sortedBy { it.lowercase() }
    fun move(id: String, folder: String) = save(get(id).copy(folder = folder.trim().take(40)))
    fun renameFolder(from: String, to: String) = all().filter { it.folder == from }.forEach { save(it.copy(folder = to.trim().take(40))) }
    fun describe(id: String, description: String) = save(get(id).copy(description = description.take(300)))
    /** Removes the asset. A linked file in phone storage is left where it is; only the link goes. */
    fun delete(id: String) { val uri = runCatching { get(id).uri }.getOrDefault(""); File(root, id).deleteRecursively(); File(links, id).deleteRecursively(); db.removeValue(NS, id); if (uri.isNotEmpty()) unlink(uri) }

    private fun uniqueName(raw: String): String {
        val base = identifier(raw); var n = base; var i = 2
        while (byName(n) != null) n = base + i++
        return n
    }
    companion object {
        const val NS = "assets"
        const val MAX_BYTES = 100_000_000L
        private const val KEEP_MS = 3_600_000L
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
fun Asset.view() = mapOf("id" to id, "name" to name, "kind" to kind, "mime" to mime, "size" to size, "description" to description, "linked" to linked, "folder" to folder)
