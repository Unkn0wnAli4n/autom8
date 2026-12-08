package dev.autom8.safety

import android.content.Context
import dev.autom8.autom8
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Everything Autom8 holds (automations, runs, settings, data, saved
 * keys) in one file locked with a password you choose. Without the password the file is noise: the key is stretched
 * from it (PBKDF2, 210,000 rounds) and the contents sealed with AES-256-GCM, which also detects tampering.
 * The saved keys normally can't leave the phone (they're tied to its secure hardware), so they travel inside the
 * sealed file and are tied to the new phone's hardware on restore.
 */
object Backup {
    private val MAGIC = "A8BK1".toByteArray()
    private val DATABASES = listOf("autom8.db", "integrations.db")
    private fun key(password: String, salt: ByteArray) = SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(password.toCharArray(), salt, 210_000, 256)).encoded, "AES")

    /** Writes the sealed backup. Returns what went in, for telling the person. */
    fun create(context: Context, password: String, out: OutputStream): String {
        require(password.length >= 8) { "Choose a password of at least 8 characters" }
        val app = context.autom8
        // Everything written so far goes into the main database file first.
        runCatching { app.db.writableDatabase.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() } }
        val plain = ByteArrayOutputStream()
        ZipOutputStream(plain).use { zip ->
            for (name in DATABASES) { val f = context.getDatabasePath(name); if (f.exists()) { zip.putNextEntry(ZipEntry(name)); f.inputStream().use { it.copyTo(zip) }; zip.closeEntry() } }
            val secrets = JSONObject(); app.secrets.names().forEach { n -> runCatching { secrets.put(n, app.secrets.get(n)) } }
            zip.putNextEntry(ZipEntry("secrets.json")); zip.write(secrets.toString().toByteArray()); zip.closeEntry()
            zip.putNextEntry(ZipEntry("about.json")); zip.write(JSONObject().put("made", System.currentTimeMillis()).put("version", dev.autom8.BuildConfig.VERSION_NAME).put("automations", app.db.automations().size).toString().toByteArray()); zip.closeEntry()
        }
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }; val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key(password, salt), GCMParameterSpec(128, iv)); updateAAD(MAGIC) }
        out.write(MAGIC); out.write(salt); out.write(iv); out.write(cipher.doFinal(plain.toByteArray())); out.flush()
        return "${app.db.automations().size} automations, your settings, data and ${app.secrets.names().size} saved keys"
    }

    // ------------------------------------------------------------ Every week, by itself

    fun autoOn(c: Context) = c.autom8.db.get("settings", "backup.auto") == true && c.autom8.db.get("settings", "backup.folder") is String && c.autom8.secrets.getOrNull("backup.password") != null
    fun lastAuto(c: Context) = (c.autom8.db.get("engine", "backup.last") as? Number)?.toLong() ?: 0
    /** Switches the weekly backup on (into [folder], a folder the person picked, locked with [password]) or off. */
    fun setAuto(c: Context, folder: android.net.Uri?, password: String?) {
        val db = c.autom8.db
        if (folder == null || password == null) { db.set("settings", "backup.auto", false); runCatching { c.autom8.secrets.delete("backup.password") }; return }
        require(password.length >= 8) { "Choose a password of at least 8 characters" }
        c.contentResolver.takePersistableUriPermission(folder, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        c.autom8.secrets.put("backup.password", password)                  // kept with the phone's other keys, tied to its secure hardware
        db.set("settings", "backup.folder", folder.toString()); db.set("settings", "backup.auto", true)
    }
    /** Writes a backup into the chosen folder now and keeps the newest four. Returns the file's name. */
    fun runAuto(c: Context): String {
        val db = c.autom8.db; val tree = android.net.Uri.parse(db.get("settings", "backup.folder") as? String ?: error("No folder chosen"))
        val password = c.autom8.secrets.getOrNull("backup.password") ?: error("No backup password saved")
        val folder = android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, android.provider.DocumentsContract.getTreeDocumentId(tree))
        val name = "autom8-auto-${java.time.LocalDate.now()}.a8backup"
        val file = android.provider.DocumentsContract.createDocument(c.contentResolver, folder, "application/octet-stream", name) ?: error("The folder can't be written to any more: pick it again")
        c.contentResolver.openOutputStream(file)!!.use { create(c, password, it) }
        db.set("engine", "backup.last", System.currentTimeMillis())
        // Older ones go, newest four stay.
        runCatching {
            val children = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(tree, android.provider.DocumentsContract.getTreeDocumentId(tree)); val mine = ArrayList<Pair<String, String>>()
            c.contentResolver.query(children, arrayOf(android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID, android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { q ->
                while (q.moveToNext()) { val n = q.getString(1) ?: continue; if (n.startsWith("autom8-auto-") && n.contains(".a8backup")) mine += n to q.getString(0) } }
            mine.sortedByDescending { it.first }.drop(4).forEach { (_, id) -> android.provider.DocumentsContract.deleteDocument(c.contentResolver, android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, id)) }
        }
        return name
    }
    /** From the engine now and then: a backup once a week. A failure is remembered so the Safety page can say so. */
    fun tick(c: Context) {
        if (!autoOn(c) || System.currentTimeMillis() - lastAuto(c) < 7 * 86_400_000L) return
        val db = c.autom8.db
        if (System.currentTimeMillis() - ((db.get("engine", "backup.tried") as? Number)?.toLong() ?: 0) < 6 * 3_600_000L) return
        db.set("engine", "backup.tried", System.currentTimeMillis())
        runCatching { runAuto(c) }.onSuccess { db.removeValue("engine", "backup.error") }.onFailure { db.set("engine", "backup.error", it.message ?: "The weekly backup failed") }
    }

    /** Opens a backup: the files inside it by name. Fails with a plain message on a wrong password or a damaged file. */
    fun open(password: String, input: InputStream): Map<String, ByteArray> {
        val all = input.readBytes()
        require(all.size > MAGIC.size + 28 && all.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) { "That isn't an Autom8 backup file" }
        val salt = all.copyOfRange(5, 21); val iv = all.copyOfRange(21, 33)
        val plain = try { Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(password, salt), GCMParameterSpec(128, iv)); updateAAD(MAGIC) }.doFinal(all, 33, all.size - 33) }
            catch (e: Exception) { error("Wrong password, or the file is damaged") }
        val files = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(plain)).use { zip -> while (true) { val e = zip.nextEntry ?: break; files[e.name] = zip.readBytes() } }
        return files
    }

    /**
     * Replaces everything in Autom8 with the backup, then closes the app (open it again to carry on). The current data
     * is copied aside first (databases/before-restore-…), in case the wrong file was picked.
     */
    fun restore(context: Context, password: String, input: InputStream): String {
        val files = open(password, input)
        require(files["autom8.db"]?.let { it.size > 100 && String(it, 0, 15) == "SQLite format 3" } == true) { "The backup doesn't contain Autom8's data" }
        val app = context.autom8; val stamp = System.currentTimeMillis()
        runCatching { app.db.writableDatabase.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() } }
        runCatching { app.db.close() }
        for (name in DATABASES) {
            val f = context.getDatabasePath(name); val data = files[name] ?: continue
            if (f.exists()) f.copyTo(java.io.File(f.parentFile, "before-restore-$stamp-$name"), overwrite = true)
            listOf("-wal", "-shm", "-journal").forEach { java.io.File(f.path + it).delete() }
            f.writeBytes(data)
        }
        files["secrets.json"]?.let { s -> val o = JSONObject(String(s)); o.keys().forEach { n -> runCatching { app.secrets.put(n, o.getString(n)) } } }
        val about = files["about.json"]?.let { runCatching { JSONObject(String(it)) }.getOrNull() }
        // The app has the old data open everywhere: start clean.
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ android.os.Process.killProcess(android.os.Process.myPid()) }, 1500)
        return "Restored${about?.optInt("automations")?.let { " $it automations and everything else" } ?: ""}. Autom8 is closing; open it again."
    }
}
