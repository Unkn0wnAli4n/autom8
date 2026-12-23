package dev.autom8.data

import android.content.Context
import dev.autom8.autom8
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.util.zip.ZipInputStream

/**
 * Themes and icon packs: zip files, from the Library or anywhere else, that change how Autom8 looks. They hold no code.
 *
 * A theme is a zip with theme.json and optional fonts/. An icon pack is a zip with icons.json, ui/ (Autom8's own icons,
 * named like the icon: ui/Settings.svg, ui/AccountTree.filled.svg; SVG, PNG or WebP) and apps/ (other apps' icons,
 * named by package: apps/com.whatsapp.png; PNG or WebP). Each is kept unpacked under files/looks/<kind>/<id>/.
 */
object Looks {
    const val THEME = "theme"
    const val ICONS = "icons"
    const val SCHEMA = 1
    const val PICK_THEME = "looks.theme"
    const val PICK_UI_ICONS = "looks.icons"
    const val PICK_APP_ICONS = "looks.appIcons"

    private const val MAX_FILES = 3000
    private const val MAX_TOTAL = 24_000_000L
    private const val MAX_FONT = 2_000_000
    private const val MAX_FONTS = 6
    private const val MAX_PICTURE = 300_000
    private const val MAX_SVG = 64_000
    private const val MAX_MANIFEST = 60_000

    val ID = Regex("^[a-z][a-z0-9_]{1,31}$")
    private val COLOUR = Regex("^#([0-9a-fA-F]{6}|[0-9a-fA-F]{8})$")
    private val FONT_FILE = Regex("^fonts/[A-Za-z0-9_-]{1,40}\\.(ttf|otf)$")
    private val ICON_FILE = Regex("^(ui/[A-Za-z0-9_.-]{1,150}\\.(svg|png|webp)|apps/[A-Za-z0-9_.-]{1,150}\\.(png|webp))$")
    private val PREVIEW = Regex("^preview\\.(png|webp)$")

    /** Colour-scheme roles a theme can set. */
    val ROLES = listOf("primary", "onPrimary", "primaryContainer", "onPrimaryContainer", "inversePrimary",
        "secondary", "onSecondary", "secondaryContainer", "onSecondaryContainer", "tertiary", "onTertiary", "tertiaryContainer", "onTertiaryContainer",
        "background", "onBackground", "surface", "onSurface", "surfaceVariant", "onSurfaceVariant", "surfaceTint", "inverseSurface", "inverseOnSurface",
        "error", "onError", "errorContainer", "onErrorContainer", "outline", "outlineVariant", "scrim", "surfaceBright", "surfaceDim",
        "surfaceContainerLowest", "surfaceContainerLow", "surfaceContainer", "surfaceContainerHigh", "surfaceContainerHighest")
    /** Fonts on every phone a theme can name instead of carrying a file. */
    val SYSTEM_FONTS = setOf("sans", "serif", "mono", "condensed", "cursive")
    val FONT_SLOTS = listOf("headings", "body", "labels")

    /** Bumped whenever a pack is added, removed or picked, so what is drawn can follow. */
    val changes = androidx.compose.runtime.mutableIntStateOf(0)

    class Pack(val kind: String, val id: String, val name: String, val version: String, val author: String, val description: String, val dir: File, val manifest: JSONObject) {
        val theme: ThemeSpec? get() = if (kind == THEME) runCatching { theme(manifest) }.getOrNull() else null
        fun files(folder: String): List<File> = File(dir, folder).listFiles()?.filter { it.isFile }.orEmpty()
    }

    /**
     * What a theme changes. [dark] and [light] are colours by role as ARGB; both null when it only restyles the theme picked in
     * Settings. Corners are in dp; fonts map a slot (headings, body, labels) to a system font name or a file in the theme.
     */
    class ThemeSpec(val dark: Map<String, Long>?, val light: Map<String, Long>?, val corners: Float?, val panels: Float?,
                    val fonts: Map<String, String>, val headingWeight: Int?, val outlines: Boolean?) {
        val full get() = dark != null || light != null
        val styled get() = corners != null || panels != null || fonts.isNotEmpty() || headingWeight != null || outlines != null
    }

    fun colour(s: String): Long? {
        if (!COLOUR.matches(s)) return null
        val v = s.substring(1).toLong(16)
        return if (s.length == 7) 0xFF000000L or v else v
    }
    private fun colours(o: JSONObject?): Map<String, Long>? {
        o ?: return null
        val out = linkedMapOf<String, Long>()
        for (role in ROLES) o.optString(role).takeIf { it.isNotEmpty() }?.let { v -> colour(v)?.let { out[role] = it } ?: error("theme.json: \"$role\" must be a colour like #1A2B3C") }
        return out.takeIf { it.isNotEmpty() }
    }
    /** Relative brightness of an ARGB colour, 0 to 1. */
    fun brightness(argb: Long): Double {
        fun ch(shift: Int) = ((argb shr shift) and 0xFF) / 255.0
        return 0.2126 * ch(16) + 0.7152 * ch(8) + 0.0722 * ch(0)
    }

    /** Reads a theme.json. Colours come as {"dark": {...}, "light": {...}} or as one set with "mode" (else judged by the background). */
    fun theme(m: JSONObject): ThemeSpec {
        val c = m.optJSONObject("colors") ?: m.optJSONObject("colours")
        var dark: Map<String, Long>? = null; var light: Map<String, Long>? = null
        if (c != null) {
            if (c.has("dark") || c.has("light")) { dark = colours(c.optJSONObject("dark")); light = colours(c.optJSONObject("light")) }
            else colours(c)?.let { set ->
                val mode = m.optString("mode").lowercase()
                val isDark = when (mode) { "dark" -> true; "light" -> false; "" -> (set["background"] ?: set["surface"])?.let { brightness(it) < 0.5 } ?: true; else -> error("theme.json: \"mode\" must be \"dark\" or \"light\"") }
                if (isDark) dark = set else light = set
            }
        }
        val s = m.optJSONObject("style") ?: JSONObject()
        fun dp(key: String, max: Int): Float? = if (!s.has(key)) null else s.optDouble(key, Double.NaN).takeIf { !it.isNaN() && it >= 0 && it <= max }?.toFloat()
            ?: error("theme.json: \"$key\" must be a number from 0 to $max")
        val fonts = linkedMapOf<String, String>()
        s.optJSONObject("fonts")?.let { f -> for (slot in FONT_SLOTS) f.optString(slot).takeIf { it.isNotEmpty() }?.let { v ->
            require(v in SYSTEM_FONTS || FONT_FILE.matches(v)) { "theme.json: the $slot font must be one of ${SYSTEM_FONTS.joinToString()} or a file in fonts/" }
            fonts[slot] = v } }
        val weight = if (s.has("headingWeight")) s.optInt("headingWeight", -1).takeIf { it in 100..900 } ?: error("theme.json: \"headingWeight\" must be from 100 to 900") else null
        val outlines = if (s.has("outlines")) s.optBoolean("outlines") else null
        return ThemeSpec(dark, light, dp("corners", 28), dp("panels", 32), fonts, weight, outlines)
    }

    /** What a look file says it is, for the question asked before adding it. */
    class Peek(val kind: String, val id: String, val name: String, val detail: String, val replaces: String?)

    /** A zip that is a theme or an icon pack, or null for anything else. Reads only names and the small manifest. */
    fun peek(context: Context?, open: () -> InputStream): Peek? {
        var manifest: JSONObject? = null; var kind: String? = null; var ui = 0; var apps = 0; var fonts = 0
        runCatching { ZipInputStream(open().buffered()).use { zip -> var n = 0
            while (n++ <= MAX_FILES) { val e = zip.nextEntry ?: break
                when {
                    e.name == "theme.json" || e.name == "icons.json" -> { if (manifest != null) return null; kind = if (e.name == "theme.json") THEME else ICONS; manifest = JSONObject(String(zip.readBounded(MAX_MANIFEST))) }
                    e.name == "addon.json" -> return null
                    e.name.startsWith("ui/") -> ui++
                    e.name.startsWith("apps/") -> apps++
                    e.name.startsWith("fonts/") -> fonts++
                }
            } } }.getOrElse { return null }
        val m = manifest ?: return null; val k = kind ?: return null
        val name = m.optString("name").take(100).ifBlank { m.optString("id") }
        val bits = mutableListOf<String>()
        bits += "Version ${m.optString("version", "1.0").take(20)}" + m.optString("author").take(80).let { if (it.isBlank()) "" else ", by $it" }
        m.optString("description").take(400).takeIf { it.isNotBlank() }?.let { bits += it }
        if (k == THEME) runCatching { theme(m) }.getOrNull()?.let { t ->
            bits += when { t.full && t.styled -> "Changes the colours and the style."; t.full -> "Changes the colours."; else -> "Changes the style and keeps the colours of the theme you pick." } +
                (if (fonts > 0) " Carries ${if (fonts == 1) "a font" else "$fonts fonts"}." else "")
        } else bits += listOfNotNull(if (ui > 0) "$ui of Autom8's icons" else null, if (apps > 0) "$apps app icons" else null).joinToString(" and ").ifBlank { "No icons" } + "."
        val id = m.optString("id")
        val have = context?.let { c -> get(c, k, id)?.version }
        return Peek(k, id, name, bits.joinToString("\n\n"), have)
    }

    private fun magic(name: String, b: ByteArray): Boolean {
        fun starts(vararg x: Int) = b.size >= x.size && x.indices.all { b[it] == x[it].toByte() }
        return when (name.substringAfterLast('.').lowercase()) {
            "png" -> starts(0x89, 0x50, 0x4E, 0x47)
            "webp" -> starts(0x52, 0x49, 0x46, 0x46) && b.size > 12 && String(b, 8, 4, Charsets.US_ASCII) == "WEBP"
            "ttf" -> starts(0, 1, 0, 0) || starts(0x74, 0x72, 0x75, 0x65)
            "otf" -> starts(0x4F, 0x54, 0x54, 0x4F)
            "svg" -> runCatching { Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(b)).toString() }.getOrNull()?.contains("<svg") == true
            else -> false
        }
    }
    private fun limit(name: String): Int? = when {
        FONT_FILE.matches(name) -> MAX_FONT
        ICON_FILE.matches(name) -> if (name.endsWith(".svg")) MAX_SVG else MAX_PICTURE
        PREVIEW.matches(name) -> MAX_PICTURE
        else -> null
    }

    /** Unpacks a theme or icon pack, replacing an older copy with the same id. Files it has no use for are left out. */
    fun install(context: Context, input: InputStream): Pack {
        var manifest: JSONObject? = null; var kind: String? = null; var total = 0L
        val files = linkedMapOf<String, ByteArray>()
        ZipInputStream(input.buffered()).use { zip -> var n = 0
            while (true) { val e = zip.nextEntry ?: break
                if (e.isDirectory) continue
                require(++n <= MAX_FILES) { "It holds too many files" }
                val name = e.name
                require(!name.contains("..") && !name.startsWith("/") && !name.contains('\\')) { "It has a bad file name" }
                if (name == "theme.json" || name == "icons.json") {
                    require(manifest == null) { "It holds both a theme and an icon pack" }
                    kind = if (name == "theme.json") THEME else ICONS
                    manifest = JSONObject(String(zip.readBounded(MAX_MANIFEST)))
                    continue
                }
                val max = limit(name) ?: continue
                val b = zip.readBounded(max)
                require(b.size <= max) { "${name.take(80)} is too big" }
                require(magic(name, b)) { "${name.take(80)} isn't the kind of file its name says" }
                total += b.size; require(total <= MAX_TOTAL) { "It's over ${MAX_TOTAL / 1_000_000} MB unpacked" }
                files[name] = b
            }
        }
        val m = manifest ?: error("That file isn't a theme or an icon pack")
        val k = kind!!
        require(m.optString("format") == "autom8-$k") { "${if (k == THEME) "theme.json" else "icons.json"} doesn't say \"format\": \"autom8-$k\"" }
        require(m.optInt("schema", 0) in 1..SCHEMA) { if (m.optInt("schema") > SCHEMA) "It needs a newer Autom8. Update the app and try again." else "That file can't be read" }
        val id = m.optString("id"); require(ID.matches(id)) { "Its id must be 2-32 lowercase letters, numbers or underscores, starting with a letter" }
        val keep = if (k == THEME) {
            val t = theme(m)
            require(t.full || t.styled) { "The theme changes nothing: give it colours or a style" }
            t.fonts.values.filter { it !in SYSTEM_FONTS }.forEach { f -> require(f in files) { "The theme names $f, which isn't in it" } }
            files.filterKeys { !it.startsWith("fonts/") || it in t.fonts.values }.also { kept -> require(kept.keys.count { it.startsWith("fonts/") } <= MAX_FONTS) { "A theme can carry at most $MAX_FONTS fonts" } }
        } else files.filterKeys { !it.startsWith("fonts/") }.also { kept -> require(kept.keys.any { it.startsWith("ui/") || it.startsWith("apps/") }) { "The icon pack has no icons in ui/ or apps/" } }
        val home = File(root(context), k).apply { mkdirs() }
        val part = File(home, ".$id.part"); part.deleteRecursively(); part.mkdirs()
        File(part, "$k.json").writeText(m.toString())
        keep.forEach { (name, b) -> File(part, name).apply { parentFile?.mkdirs() }.writeBytes(b) }
        val dir = File(home, id); dir.deleteRecursively()
        require(part.renameTo(dir)) { "It couldn't be saved" }
        changes.intValue++
        return pack(k, dir) ?: error("It couldn't be read back")
    }

    private fun root(context: Context) = File(context.filesDir, "looks")
    private fun pack(kind: String, dir: File): Pack? = runCatching {
        val m = JSONObject(File(dir, "$kind.json").readText())
        Pack(kind, dir.name, m.optString("name").take(100).ifBlank { dir.name }, m.optString("version", "1.0").take(20), m.optString("author").take(80), m.optString("description").take(400), dir, m)
    }.getOrNull()

    fun list(context: Context, kind: String): List<Pack> = File(root(context), kind).listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") }
        ?.mapNotNull { pack(kind, it) }?.sortedBy { it.name.lowercase() }.orEmpty()
    fun get(context: Context, kind: String, id: String): Pack? = if (!ID.matches(id)) null else File(root(context), "$kind/$id").takeIf { it.isDirectory }?.let { pack(kind, it) }

    fun remove(context: Context, kind: String, id: String) {
        val db = context.autom8.db
        (if (kind == THEME) listOf(PICK_THEME) else listOf(PICK_UI_ICONS, PICK_APP_ICONS)).forEach { key -> if (picked(db, key) == id) db.removeValue("settings", key) }
        if (ID.matches(id)) File(root(context), "$kind/$id").deleteRecursively()
        changes.intValue++
    }

    // The picked icon packs' files by name, read again when anything changes.
    private class Index(val at: Int, val ui: String?, val apps: String?, val uiFiles: Map<String, File>, val appFiles: Map<String, File>, val tint: Boolean)
    @Volatile private var index: Index? = null
    private fun index(context: Context): Index {
        val now = changes.intValue
        index?.takeIf { it.at == now }?.let { return it }
        val db = context.autom8.db
        fun files(id: String?, folder: String) = id?.let { get(context, ICONS, it) }?.files(folder)?.associateBy { it.name.substringBeforeLast('.') }.orEmpty()
        val ui = picked(db, PICK_UI_ICONS); val apps = picked(db, PICK_APP_ICONS)
        val tint = ui?.let { get(context, ICONS, it) }?.manifest?.optBoolean("tint", true) ?: true
        return Index(now, ui, apps, files(ui, "ui"), files(apps, "apps"), tint).also { index = it }
    }
    /** The picked pack's picture for one of Autom8's icons ([name] like "Settings", [style] like "filled"), or null. */
    fun uiIcon(context: Context, name: String, style: String): File? = index(context).uiFiles.let { it["$name.$style"] ?: it[name] }
    /** Whether the picked pack's icons take the colour around them (its "tint", true unless it says false). */
    fun uiTint(context: Context): Boolean = index(context).tint
    /** The picked pack's icon for an app, or null to use the app's own. */
    fun appIcon(context: Context, pkg: String): File? = index(context).appFiles[pkg]
    /** The picked pack's icon for an app drawn at [px] square, or null to use the app's own. Call off the main thread. */
    fun appBitmap(context: Context, pkg: String, px: Int): android.graphics.Bitmap? = appIcon(context, pkg)?.let { f -> runCatching {
        val b = android.graphics.BitmapFactory.decodeFile(f.path) ?: return null
        if (b.width == px && b.height == px) b else android.graphics.Bitmap.createScaledBitmap(b, px, px, true)
    }.getOrNull() }
    /** Ids of the packs in use for Autom8's icons and for app icons, to key caches on. */
    fun iconKey(context: Context): String = index(context).let { "${it.ui}|${it.apps}|${it.at}" }

    fun picked(db: Database, key: String): String? = (db.get("settings", key) as? String)?.takeIf { it.isNotBlank() }
    fun pick(db: Database, key: String, id: String?) { if (id == null) db.removeValue("settings", key) else db.set("settings", key, id); changes.intValue++ }
}
