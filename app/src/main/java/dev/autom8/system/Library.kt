package dev.autom8.system

import android.content.Context
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import dev.autom8.autom8
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * The shared library at autom8-app.xyz: automations and add-ons people have shared. Browsing needs no account;
 * installing, sharing, reviewing and reporting need one. The site gives this phone a token of its own when someone
 * signs in (kept encrypted with the other secrets); the password itself is never kept. Once something from the library
 * is on the phone the app asks the site, at most twice a day, whether a newer version exists; otherwise it only talks
 * to the site while the library is open.
 *
 * Every call blocks on the network: use them off the main thread.
 */
object Library {
    const val SITE = "https://autom8-app.xyz"
    private const val API = "$SITE/api/v1"
    private const val TOKEN = "library.token"

    /** What the library is showing over the app: null for nothing, "" to bring up the Library tab, "@name" for a person, otherwise the id of one item. */
    val open = mutableStateOf<String?>(null)
    /** A kind for the Library tab to show next (theme, icons), set from elsewhere in the app. */
    val showKind = mutableStateOf<String?>(null)
    /** Something of the person's own waiting to be shared: the screen asks for a title and sends it. */
    val sharing = mutableStateOf<Share?>(null)
    /** True while the sign-in or account settings screen is showing. */
    val account = mutableStateOf(false)
    /** Goes up whenever the signed-in account changes, so screens look again. */
    val changed = mutableIntStateOf(0)

    class Share(val name: String, val description: String, val bytes: ByteArray, val addon: Boolean)
    class Warning(val level: String, val text: String)
    /** Something an item can't work without. [available] is false when it isn't in the library; then [id] is empty. */
    class Dep(val id: String, val name: String, val kind: String, val author: String, val version: String, val addonId: String, val available: Boolean)
    class Version(val n: Int, val version: String, val notes: String, val size: Long, val created: Long)
    class Review(val user: String, val avatar: String, val rating: Int, val text: String, val created: Long, val mine: Boolean, val canRemove: Boolean)
    class Reviews(val reviews: List<Review>, val total: Int, val page: Int, val pages: Int)
    class Item(val id: String, val kind: String, val name: String, val description: String, val version: String, val count: Int, val size: Long, val created: Long, val updated: Long,
               val downloads: Int, val author: String, val fileName: String, val url: String, val private: Boolean, val rating: Double?, val ratings: Int, val risk: Int, val versions: Int,
               val sources: List<Triple<String, String, Boolean>> = emptyList(), val access: List<String> = emptyList(), val triggers: List<String> = emptyList(),
               val uses: List<String> = emptyList(), val warnings: List<Warning> = emptyList(), val history: List<Version> = emptyList(), val myReview: Pair<Int, String>? = null,
               val mine: Boolean = false, val canRemove: Boolean = false, val addonId: String = "", val requires: List<Dep> = emptyList(), val usedBy: List<Pair<String, String>> = emptyList(), val latest: Int = 0,
               /** Where it works: "phone", "watch", "earbuds". Empty when the library did not say. */ val devices: List<String> = emptyList(),
               /** Checked by the library team. */ val verified: Boolean = false, /** How to use it, in the author's words. */ val howto: String = "",
               /** The collection's note on it, inside a collection. */ val note: String = "",
               /** The add-on level it needs, and the first Autom8 version with it. */ val api: Int? = null, val needsApp: String = "",
               /** What it holds: settings, pages of its own, scripts that run by themselves, other add-ons it needs. */
               val settingsCount: Int = 0, val pagesCount: Int = 0, val scriptsCount: Int = 0, val needsCount: Int = 0,
               /** The icon it names and the categories it gives itself, from its file. */ val icon: String = "", val categories: List<String> = emptyList())
    class Page(val items: List<Item>, val total: Int, val page: Int, val pages: Int)
    class Mine(val username: String, val avatar: String, val role: String, val email: String, val emailVerified: Boolean, val bio: String, val items: List<Item>, val bytes: Long, val maxBytes: Long, val maxItems: Int)
    class Person(val username: String, val avatar: String, val joined: Long, val bio: String, val role: String, val items: List<Item>, val downloads: Int, val blocked: Boolean = false)
    class Config(val google: Boolean, val terms: String, val privacy: String, val maxFile: Long)
    /** What the site said was wrong, in its own words. [pending] is the username still waiting for its emailed code. */
    class Refused(message: String, val code: Int, val pending: String? = null) : Exception(message)

    fun username(c: Context): String? = (c.autom8.db.get("settings", "library.user") as? String)?.takeIf { it.isNotBlank() && token(c) != null }
    private fun token(c: Context): String? = runCatching { c.autom8.secrets.getOrNull(TOKEN) }.getOrNull()
    /** The signed-in account's profile picture, as an address on the site, or "". */
    fun avatar(c: Context): String = (c.autom8.db.get("settings", "library.avatar") as? String).orEmpty()
    private fun keepAvatar(c: Context, url: String) { if (url != avatar(c)) { c.autom8.db.set("settings", "library.avatar", url); changed.intValue++ } }
    private fun signedIn(c: Context, o: JSONObject): JSONObject { c.autom8.secrets.put(TOKEN, o.getString("token")); c.autom8.db.set("settings", "library.user", o.getString("username")); c.autom8.db.set("settings", "library.avatar", o.optString("avatar")); changed.intValue++; return o }
    private fun forget(c: Context) { runCatching { c.autom8.secrets.delete(TOKEN) }; c.autom8.db.removeValue("settings", "library.user"); c.autom8.db.removeValue("settings", "library.avatar"); changed.intValue++ }

    private val pictures = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()
    /** A profile picture from the site, kept in memory while the app runs. */
    fun picture(url: String): ByteArray? {
        if (!url.startsWith("$SITE/")) return null
        pictures[url]?.let { return it }
        return runCatching { val conn = URL(url).openConnection() as HttpURLConnection
            try { conn.connectTimeout = 8_000; conn.readTimeout = 12_000; conn.instanceFollowRedirects = false; conn.setRequestProperty("User-Agent", "Autom8-app")
                if (conn.responseCode == 200) conn.inputStream.use { it.readBounded(600_000) } else null } finally { conn.disconnect() }
        }.getOrNull()?.also { if (pictures.size > 80) pictures.clear(); pictures[url] = it }
    }
    fun setAvatar(c: Context, image: ByteArray) { keepAvatar(c, obj(c, "POST", "/me/avatar", body = image).optString("avatar")) }
    fun removeAvatar(c: Context) { call(c, "DELETE", "/me/avatar"); keepAvatar(c, "") }

    private fun call(c: Context, method: String, path: String, json: JSONObject? = null, body: ByteArray? = null, raw: Boolean = false): ByteArray {
        val conn = URL(API + path).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method; conn.connectTimeout = 12_000; conn.readTimeout = 30_000; conn.instanceFollowRedirects = false
            conn.setRequestProperty("Accept", "application/json"); conn.setRequestProperty("User-Agent", "Autom8-app")
            token(c)?.let { conn.setRequestProperty("Authorization", "Bearer $it") }
            val send = json?.toString()?.toByteArray() ?: body
            if (send != null) { conn.doOutput = true; conn.setRequestProperty("Content-Type", if (json != null) "application/json" else "application/octet-stream"); conn.setFixedLengthStreamingMode(send.size); conn.outputStream.use { it.write(send) } }
            val code = conn.responseCode
            val bytes = (if (code in 200..299) conn.inputStream else conn.errorStream)?.use { it.readBounded(if (raw) 4_000_000 else 1_500_000) } ?: ByteArray(0)
            if (code !in 200..299) {
                val o = runCatching { JSONObject(String(bytes)) }.getOrNull()
                // A token the site no longer knows (signed out elsewhere, account deleted): this phone is signed out too.
                if (code == 401 && token(c) != null && !path.startsWith("/login")) forget(c)
                throw Refused(o?.optString("error").orEmpty().ifBlank { "The library answered with an error ($code)." }, code, o?.takeIf { it.optBoolean("pending") }?.optString("username")?.takeIf { it.isNotBlank() })
            }
            return bytes
        } catch (e: Refused) { throw e
        } catch (e: java.io.IOException) { throw Refused("The library can't be reached right now.", 0)
        } finally { conn.disconnect() }
    }
    private fun java.io.InputStream.readBounded(max: Int): ByteArray { val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(16_384)
        while (true) { val n = read(buf); if (n < 0) break; out.write(buf, 0, n); if (out.size() > max) throw java.io.IOException("too large") }; return out.toByteArray() }
    private fun obj(c: Context, method: String, path: String, json: JSONObject? = null, body: ByteArray? = null) = JSONObject(String(call(c, method, path, json, body)))
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun strings(a: JSONArray?) = (0 until (a?.length() ?: 0)).map { a!!.optString(it) }
    private fun <T> list(a: JSONArray?, f: (JSONObject) -> T): List<T> = (0 until (a?.length() ?: 0)).mapNotNull { a!!.optJSONObject(it)?.let(f) }
    private fun item(o: JSONObject): Item {
        val f = o.optJSONObject("facts")
        fun arr(k: String): JSONArray? = o.optJSONArray(k) ?: f?.optJSONArray(k)
        return Item(o.optString("id"), o.optString("kind"), o.optString("name"), o.optString("description"), o.optString("version"), o.optInt("count", 1), o.optLong("size"),
        o.optLong("created") * 1000, o.optLong("updated", o.optLong("created")) * 1000, o.optInt("downloads"), o.optString("author"), o.optString("filename"), o.optString("url"),
        o.optString("visibility") == "private", if (o.isNull("rating")) null else o.optDouble("rating").takeIf { !it.isNaN() }, o.optInt("ratings"), o.optInt("risk"), o.optInt("versions", 1),
        list(o.optJSONArray("sources")) { s -> Triple(s.optString("name"), s.optString("text"), s.optBoolean("cut")) },
        strings(arr("access")), strings(arr("triggers")), strings(arr("uses")),
        list(o.optJSONArray("warnings")) { w -> Warning(w.optString("level"), w.optString("text")) },
        list(o.optJSONArray("history")) { v -> Version(v.optInt("n"), v.optString("version"), v.optString("notes"), v.optLong("size"), v.optLong("created") * 1000) },
        o.optJSONObject("myReview")?.let { it.optInt("rating") to it.optString("text") }, o.optBoolean("mine"), o.optBoolean("canRemove"), o.optString("addonId"),
        list(o.optJSONArray("requires")) { d -> Dep(d.optString("id"), d.optString("name"), d.optString("kind"), d.optString("author"), d.optString("version"), d.optString("addonId"), d.optBoolean("available") && d.optString("id").isNotBlank()) },
        list(o.optJSONArray("usedBy")) { d -> d.optString("id") to d.optString("name") },
        o.optInt("latest", o.optJSONArray("history")?.optJSONObject(0)?.optInt("n") ?: 0), strings(o.optJSONArray("devices")),
        o.optBoolean("verified"), o.optString("howto").take(2000), o.optString("note").take(400),
        f?.optInt("api", 0)?.takeIf { it > 0 }, f?.optString("app").orEmpty().takeIf { it != "null" }.orEmpty(),
        f?.optInt("settings") ?: 0, f?.optInt("pages") ?: 0, f?.optInt("scripts") ?: 0, f?.optInt("needs") ?: 0,
        f?.optString("icon").orEmpty().take(24), strings(f?.optJSONArray("categories")).take(6)) }

    fun config(c: Context): Config = obj(c, "GET", "/config").let { Config(it.optBoolean("google"), it.optString("terms", "$SITE/terms"), it.optString("privacy", "$SITE/privacy"), it.optLong("maxFile", 2_097_152)) }

    // ------------------------------------------------------------ The account

    /** Makes the account, not yet usable: a code goes to [email] and [verify] finishes it. Returns the address as the site shows it. */
    fun signUp(c: Context, username: String, email: String, password: String, accepted: Boolean): String =
        obj(c, "POST", "/signup", JSONObject().put("username", username.trim()).put("email", email.trim()).put("password", password).put("accept", accepted)).optString("email", email.trim())
    fun verify(c: Context, username: String, code: String) { signedIn(c, obj(c, "POST", "/verify", JSONObject().put("username", username.trim()).put("code", code.trim()))) }
    fun resend(c: Context, username: String) { call(c, "POST", "/resend", JSONObject().put("username", username.trim())) }
    /** Signs in with a username or an email address. True when the account still has no email address on it. */
    fun signIn(c: Context, name: String, password: String): Boolean = signedIn(c, obj(c, "POST", "/login", JSONObject().put("username", name.trim()).put("password", password))).optBoolean("needsEmail")
    fun forgot(c: Context, email: String) { call(c, "POST", "/forgot", JSONObject().put("email", email.trim())) }
    fun reset(c: Context, email: String, code: String, password: String) { call(c, "POST", "/reset", JSONObject().put("email", email.trim()).put("code", code.trim()).put("password", password)) }
    /** Puts an email address on the account (or changes it): a code goes there and [confirmEmail] finishes it. */
    fun setEmail(c: Context, email: String, password: String): String = obj(c, "POST", "/email", JSONObject().put("email", email.trim()).put("password", password)).optString("email", email.trim())
    fun confirmEmail(c: Context, code: String) { call(c, "POST", "/email/verify", JSONObject().put("code", code.trim())); changed.intValue++ }
    /** Changing the password signs every device out; the site hands this one a new token straight away. */
    fun setPassword(c: Context, current: String, password: String) { obj(c, "POST", "/password", JSONObject().put("current", current).put("password", password)).optString("token").takeIf { it.isNotBlank() }?.let { c.autom8.secrets.put(TOKEN, it) } }
    fun setBio(c: Context, bio: String) { call(c, "POST", "/me", JSONObject().put("bio", bio.take(300))) }
    /** The end of signing in with Google in the browser: the site hands the app a one-time code, swapped here for a token. */
    fun exchange(c: Context, code: String) { signedIn(c, obj(c, "POST", "/exchange", JSONObject().put("code", code))) }
    fun signOut(c: Context) { runCatching { call(c, "POST", "/logout", JSONObject()) }; forget(c) }
    fun deleteAccount(c: Context, confirm: String) { call(c, "DELETE", "/me", JSONObject().put("confirm", confirm)); forget(c) }
    fun mine(c: Context): Mine = obj(c, "GET", "/me").let { o -> keepAvatar(c, o.optString("avatar")); Mine(o.optString("username"), o.optString("avatar"), o.optString("role", "user"), o.optString("email"), o.optBoolean("emailVerified"), o.optString("bio"),
        list(o.optJSONArray("items"), ::item), o.optLong("bytes"), o.optLong("maxBytes"), o.optInt("maxItems")) }
    fun person(c: Context, name: String): Person = obj(c, "GET", "/users/${enc(name)}").let { o -> Person(o.optString("username"), o.optString("avatar"), o.optLong("joined") * 1000, o.optString("bio"), o.optString("role", "user"), list(o.optJSONArray("items"), ::item), o.optInt("downloads"), o.optBoolean("blocked")) }

    // ------------------------------------------------------------ What is shared

    fun items(c: Context, query: String, kind: String, sort: String, page: Int, device: String = ""): Page = obj(c, "GET", "/items?q=${enc(query)}&kind=${enc(kind)}&sort=${enc(sort)}&page=$page" + (if (device.isNotEmpty()) "&device=${enc(device)}" else "")).let { o ->
        val all = list(o.optJSONArray("items"), ::item)
        // A server that doesn't know the kind asked for answers with everything.
        if (kind.isNotEmpty() && all.any { it.kind != kind }) all.filter { it.kind == kind }.let { Page(it, it.size, 1, 1) }
        else Page(all, o.optInt("total"), o.optInt("page", 1), o.optInt("pages", 1)) }
    fun item(c: Context, id: String): Item = item(obj(c, "GET", "/items/${enc(id)}"))
    /** The file itself (the newest version unless [version] says otherwise), saved where "Open with Autom8" can read it. */
    fun download(c: Context, id: String, fileName: String, version: Int? = null): java.io.File {
        val bytes = call(c, "GET", "/items/${enc(id)}/download" + (version?.let { v -> "?v=$v" } ?: ""), raw = true)
        val dir = java.io.File(c.cacheDir, "library").apply { mkdirs() }
        return java.io.File(dir, id.filter { it.isLetterOrDigit() }.take(12) + "-" + fileName.replace(Regex("[^A-Za-z0-9._-]+"), "_").takeLast(80).ifBlank { "item.autom8" }).apply { writeBytes(bytes) }
    }
    private val waiting = java.util.ArrayDeque<java.io.File>()
    /**
     * Fetches [it] and, first, each of [with] (what it needs). The files are then offered one after another through
     * the usual "add this?" question: the first is returned, [next] hands out the rest.
     */
    fun fetch(c: Context, it: Item, version: Int? = null, with: List<Dep> = emptyList()): java.io.File {
        java.io.File(c.cacheDir, "library").listFiles()?.forEach { f -> f.delete() }
        arriving.clear()
        fun note(f: java.io.File, i: Item, n: Int) = f.also { arriving[it.path] = mapOf("id" to i.id, "n" to n, "name" to i.name, "kind" to i.kind, "addonId" to i.addonId) }
        val files = with.filter { d -> d.available }.map { d -> val full = item(c, d.id); note(download(c, full.id, full.fileName), full, full.latest) } +
            note(download(c, it.id, it.fileName, version), it, version ?: it.latest)
        synchronized(waiting) { waiting.clear(); waiting.addAll(files.drop(1)) }
        return files.first()
    }
    fun next(): java.io.File? = synchronized(waiting) { waiting.poll() }

    // ------------------------------------------------------------ Sent to this phone from the website

    class Sent(val box: String, val at: Long, val n: Int, val item: Item)
    /** What was sent to this phone from the website and not installed or dismissed yet. */
    val inbox = mutableStateOf<List<Sent>>(emptyList())
    fun checkInbox(c: Context) { if (token(c) == null) { inbox.value = emptyList(); return }
        inbox.value = list(obj(c, "GET", "/me/inbox").optJSONArray("items")) { e -> e.optJSONObject("item")?.let { Sent(e.optString("id"), e.optLong("at") * 1000, e.optInt("n"), item(it)) } }.filterNotNull() }
    fun dismiss(c: Context, box: String) { runCatching { call(c, "DELETE", "/me/inbox/${enc(box)}") }; inbox.value = inbox.value.filter { it.box != box } }
    /** Puts [id] in the signed-in person's inbox, for their other phones. */
    fun send(c: Context, id: String) { call(c, "POST", "/items/${enc(id)}/send", JSONObject()) }

    // ------------------------------------------------------------ Collections

    class Shelf(val id: String, val title: String, val description: String, val author: String, val featured: Boolean, val count: Int, val devices: List<String>, val url: String, val preview: List<String>, val items: List<Item> = emptyList())
    private fun shelf(o: JSONObject, items: List<Item> = emptyList()) = Shelf(o.optString("id"), o.optString("title"), o.optString("description"), o.optString("author"), o.optBoolean("featured"), o.optInt("count", items.size),
        strings(o.optJSONArray("devices")), o.optString("url"), list(o.optJSONArray("preview")) { it.optString("name") }, items)
    fun collections(c: Context, page: Int = 1, featured: Boolean = false): Pair<List<Shelf>, Int> = obj(c, "GET", "/collections?page=$page" + (if (featured) "&featured=1" else "")).let { o -> list(o.optJSONArray("collections")) { shelf(it) } to o.optInt("pages", 1) }
    fun collection(c: Context, id: String): Shelf = obj(c, "GET", "/collections/${enc(id)}").let { o -> shelf(o, list(o.optJSONArray("items"), ::item)) }

    /** Code changes people suggested for [id] that the author hasn't answered yet. */
    fun openSuggestions(c: Context, id: String): Int = list(obj(c, "GET", "/items/${enc(id)}/suggestions").optJSONArray("suggestions")) { it.optString("status") }.count { it == "open" || it == "pending" }

    // ------------------------------------------------------------ What is installed, and newer versions of it

    class Update(val id: String, val name: String, val kind: String, val version: String, val notes: String, val n: Int)
    /** Newer versions of things installed from the library. */
    val updates = mutableStateOf<List<Update>>(emptyList())
    private const val INSTALLED = "library.installed"
    private val arriving = java.util.concurrent.ConcurrentHashMap<String, Map<String, Any>>()
    private fun records(c: Context): Map<String, Map<*, *>> = (c.autom8.db.get("settings", INSTALLED) as? Map<*, *>).orEmpty().entries.mapNotNull { (k, v) -> (v as? Map<*, *>)?.let { k.toString() to it } }.toMap()
    /** The version of [id] on this phone that came from the library, or null. */
    /** The Library item a file being offered right now came from, or null for a file from anywhere else. */
    fun arrivingItem(uri: android.net.Uri): String? = uri.path?.let { arriving[it] }?.get("id")?.toString()
    /** The Library item an installed add-on came from, or null if it was added from a file. */
    fun origin(c: Context, addonId: String): String? = records(c).entries.firstOrNull { it.value["addonId"]?.toString() == addonId }?.key
    fun installedVersion(c: Context, id: String): Int? = (records(c)[id]?.get("n") as? Number)?.toInt()
    /** A file from the library was offered: [added] says whether it went in. Remembers the version so a newer one can be pointed out. */
    fun arrived(c: Context, uri: android.net.Uri, added: Boolean) {
        val r = uri.path?.let { arriving.remove(it) } ?: return
        if (!added) return
        c.autom8.db.set("settings", INSTALLED, records(c) + (r["id"].toString() to (r + ("at" to System.currentTimeMillis()))))
        updates.value = updates.value.filter { it.id != r["id"] }; changed.intValue++
        inbox.value.filter { it.item.id == r["id"] }.forEach { s -> Thread { dismiss(c, s.box) }.start() }
        if (token(c) != null) Thread { runCatching { call(c, "POST", "/items/${enc(r["id"].toString())}/installed", JSONObject().put("n", r["n"])) } }.start()
    }
    /** Asks the site for newer versions of what is installed: at most twice a day unless [now]. */
    fun check(c: Context, now: Boolean = false) {
        var mine = records(c)
        // An add-on that was removed from the phone is no longer followed.
        mine.filter { (_, r) -> val kind = r["kind"]?.toString(); val id = r["addonId"]?.toString().orEmpty()
            id.isNotBlank() && if (kind == dev.autom8.data.Looks.THEME || kind == dev.autom8.data.Looks.ICONS) dev.autom8.data.Looks.get(c, kind, id) == null else dev.autom8.data.UserAddons.get(c.autom8.db, id) == null }.keys.takeIf { it.isNotEmpty() }?.let { mine = mine - it; c.autom8.db.set("settings", INSTALLED, mine) }
        if (mine.isEmpty()) { updates.value = emptyList(); return }
        val last = (c.autom8.db.get("settings", "library.checked") as? Number)?.toLong() ?: 0
        if (!now && System.currentTimeMillis() - last < 3_600_000L) {
            // Looked not long ago: what was found then still counts (the bell shows it without being opened), less anything updated since.
            if (updates.value.isEmpty()) runCatching { updates.value = list(JSONArray(c.autom8.db.get("settings", "library.updates") as? String ?: "[]")) { u -> Update(u.optString("id"), u.optString("name"), u.optString("kind"), u.optString("version"), u.optString("notes"), u.optInt("n")) }
                .filter { u -> mine[u.id]?.let { r -> ((r["n"] as? Number)?.toInt() ?: 0) < u.n } == true } }
            return
        }
        val o = runCatching { obj(c, "POST", "/updates", JSONObject().put("items", JSONArray(mine.map { (id, r) -> JSONObject().put("id", id).put("n", (r["n"] as? Number)?.toInt() ?: 0) }))) }.getOrNull() ?: return
        c.autom8.db.set("settings", "library.checked", System.currentTimeMillis())
        strings(o.optJSONArray("gone")).takeIf { it.isNotEmpty() }?.let { c.autom8.db.set("settings", INSTALLED, mine - it.toSet()) }
        updates.value = list(o.optJSONArray("updates")) { u -> Update(u.optString("id"), u.optString("name"), u.optString("kind"), u.optString("version"), u.optString("notes"), u.optInt("n")) }
        c.autom8.db.set("settings", "library.updates", (o.optJSONArray("updates") ?: JSONArray()).toString())
    }
    fun share(c: Context, s: Share, title: String, description: String, private: Boolean): Item =
        item(obj(c, "POST", "/items?title=${enc(title.take(100))}&description=${enc(description.take(400))}&visibility=${if (private) "private" else "public"}", body = s.bytes))
    /** Sends [s] as a new version of something already shared. */
    fun update(c: Context, id: String, s: Share, notes: String): Item = item(obj(c, "POST", "/items/${enc(id)}/versions?notes=${enc(notes.take(400))}", body = s.bytes))
    fun edit(c: Context, id: String, title: String? = null, description: String? = null, private: Boolean? = null): Item =
        item(obj(c, "POST", "/items/${enc(id)}", JSONObject().apply { title?.let { put("title", it) }; description?.let { put("description", it) }; private?.let { put("visibility", if (it) "private" else "public") } }))
    fun remove(c: Context, id: String) { call(c, "DELETE", "/items/${enc(id)}") }
    fun removeVersion(c: Context, id: String, n: Int) { call(c, "DELETE", "/items/${enc(id)}/versions/$n") }
    /** Hides (or shows again) someone's items and reviews for the signed-in person. */
    fun block(c: Context, name: String, on: Boolean) { call(c, if (on) "POST" else "DELETE", "/users/${enc(name)}/block", if (on) JSONObject() else null) }
    fun reportUser(c: Context, name: String, reason: String) { call(c, "POST", "/users/${enc(name)}/report", JSONObject().put("reason", reason.take(300))) }
    fun reportReview(c: Context, id: String, user: String, reason: String) { call(c, "POST", "/items/${enc(id)}/reviews/${enc(user)}/report", JSONObject().put("reason", reason.take(300))) }
    fun report(c: Context, id: String, reason: String) { call(c, "POST", "/items/${enc(id)}/report", JSONObject().put("reason", reason.take(300))) }
    fun reviews(c: Context, id: String, page: Int): Reviews = obj(c, "GET", "/items/${enc(id)}/reviews?page=$page").let { o ->
        Reviews(list(o.optJSONArray("reviews")) { r -> Review(r.optString("user"), r.optString("avatar"), r.optInt("rating"), r.optString("text"), r.optLong("updated", r.optLong("created")) * 1000, r.optBoolean("mine"), r.optBoolean("canRemove")) }, o.optInt("total"), o.optInt("page", 1), o.optInt("pages", 1)) }
    fun review(c: Context, id: String, rating: Int, text: String) { call(c, "POST", "/items/${enc(id)}/reviews", JSONObject().put("rating", rating).put("text", text.take(1000))) }
    /** Takes a review away: your own, or [user]'s for a moderator. */
    fun removeReview(c: Context, id: String, user: String? = null) { call(c, "DELETE", "/items/${enc(id)}/reviews" + (user?.let { "/${enc(it)}" } ?: "")) }

    /** A link into the library opened from the website or the browser: autom8://library/item/<id>, a person, or the end of a Google sign-in. */
    fun link(c: Context, uri: android.net.Uri) {
        if (uri.scheme != "autom8" || uri.host != "library") return
        val parts = uri.pathSegments
        when {
            parts.firstOrNull() == "item" && parts.size >= 2 && parts[1].matches(Regex("[A-Za-z0-9_-]{4,40}")) -> open.value = parts[1]
            parts.firstOrNull() == "user" && parts.size >= 2 && parts[1].matches(Regex("[A-Za-z0-9_]{3,20}")) -> open.value = "@" + parts[1]
            parts.firstOrNull() == "auth" -> { open.value = open.value ?: ""; uri.getQueryParameter("code")?.takeIf { it.length in 20..100 }?.let { code -> Thread { runCatching { exchange(c.applicationContext, code) } }.start() } }
            else -> open.value = ""
        }
    }
}
