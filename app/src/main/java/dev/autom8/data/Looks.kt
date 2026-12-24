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
 * A theme is a zip with theme.json and optional fonts/ and images/ (PNG, JPEG, WebP or GIF, moving ones included). An icon pack is a zip with icons.json, ui/ (Autom8's own icons,
 * named like the icon: ui/Settings.svg, ui/AccountTree.filled.svg; SVG, PNG or WebP) and apps/ (other apps' icons,
 * named by package: apps/com.whatsapp.png; PNG or WebP). Each is kept unpacked under files/looks/<kind>/<id>/.
 */
object Looks {
    const val THEME = "theme"
    const val ICONS = "icons"
    const val SCHEMA = 3
    const val PICK_THEME = "looks.theme"
    const val PICK_UI_ICONS = "looks.icons"
    const val PICK_APP_ICONS = "looks.appIcons"

    private const val MAX_FILES = 3000
    private const val MAX_TOTAL = 24_000_000L
    private const val MAX_FONT = 2_000_000
    private const val MAX_FONTS = 6
    private const val MAX_PICTURE = 300_000
    private const val MAX_IMAGE = 4_000_000
    private const val MAX_IMAGES = 12
    private const val MAX_SVG = 64_000
    private const val MAX_MANIFEST = 60_000

    val ID = Regex("^[a-z][a-z0-9_]{1,31}$")
    private val COLOUR = Regex("^#([0-9a-fA-F]{6}|[0-9a-fA-F]{8})$")
    private val FONT_FILE = Regex("^fonts/[A-Za-z0-9_-]{1,40}\\.(ttf|otf)$")
    private val ICON_FILE = Regex("^(ui/[A-Za-z0-9_.-]{1,150}\\.(svg|png|webp)|apps/[A-Za-z0-9_.-]{1,150}\\.(png|webp))$")
    private val IMAGE_FILE = Regex("^images/[A-Za-z0-9_-]{1,40}\\.(png|webp|jpg|jpeg|gif)$")
    private val SOUND_FILE = Regex("^sounds/[A-Za-z0-9_-]{1,40}\\.(ogg|wav)$")
    private const val MAX_SOUND = 400_000
    private const val MAX_SOUNDS = 12
    /** The moments a theme can give a sound. */
    val SOUND_EVENTS = listOf("tap", "tab", "open", "back", "message", "splash")
    const val SOUNDS_OFF = "looks.soundsOff"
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
    val CORNERS = listOf("topStart", "topEnd", "bottomEnd", "bottomStart")
    /** The main tabs by the names a theme orders them with. */
    val TABS = listOf("automations", "addons", "activity", "library", "data")
    /** The buttons in the main title bar by the names a theme orders them with. */
    val ACTIONS = listOf("docs", "settings", "inbox", "profile")
    /** Each screen a theme can rearrange, with its parts in the order they come without a theme. */
    val SCREENS = mapOf(
        "automations" to listOf("notices", "search", "list"),
        "addons" to listOf("about", "list"),
        "activity" to listOf("filters", "runs"),
        "library" to listOf("inbox", "search", "results"),
        "data" to listOf("search", "pinned", "shared", "owned"),
        "settings" to listOf("search", "engine", "access", "features", "appearance", "updates", "help"))
    /** The parts a theme may leave out, as screen.part. The rest can only be moved. */
    val HIDEABLE = setOf("automations.search", "addons.about", "data.search", "settings.search", "settings.help")
    val TRANSITIONS = listOf("slide", "fade", "rise", "zoom", "none")
    val EFFECTS = listOf("scan", "flicker", "glitch", "drift", "pulse")
    /** The parts of the interface a theme can give an animation of its own. */
    val ANIMATED = listOf("title", "action", "tab", "tabs", "icons", "cards", "background", "header")
    val EASES = listOf("linear", "in", "out", "inOut")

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
                    val fonts: Map<String, String>, val headingWeight: Int?, val outlines: Boolean?,
                    val shape: Shape = Shape(), val text: TextLook = TextLook(), val layout: Layout = Layout(), val art: Art = Art(),
                    val screens: Map<String, Screen> = emptyMap(), val motion: Motion = Motion(), val splash: Splash? = null,
                    val sounds: Map<String, String> = emptyMap(), val volume: Float = 1f) {
        val full get() = dark != null || light != null
        val styled get() = corners != null || panels != null || fonts.isNotEmpty() || headingWeight != null || outlines != null || shape.set || text.set || layout.set || art.set || screens.isNotEmpty() || motion.set || splash != null || sounds.isNotEmpty()
        /** Picture files the theme names. */
        val images get() = listOfNotNull(art.background?.image, art.header?.image, art.overlay?.image, splash?.image)
    }
    /** Corners rounded or cut off straight, on all four or only [on]; the line around panels. */
    class Shape(val cut: Boolean? = null, val on: Set<String>? = null, val lineWidth: Float? = null, val lineColour: String? = null) {
        val set get() = cut != null || on != null || lineWidth != null || lineColour != null
    }
    /** Page titles and tab names: in capitals, spaced out, with a few characters before or after. */
    class TextLook(val caps: Set<String> = emptySet(), val titleSpacing: Float? = null, val titlePrefix: String = "", val titleSuffix: String = "") {
        val set get() = caps.isNotEmpty() || titleSpacing != null || titlePrefix.isNotEmpty() || titleSuffix.isNotEmpty()
    }
    /**
     * Where the parts of the main screen go. [nav] is bottom, top, floating or side; [navLabels] always, selected or none;
     * [navMark] how the tab in use is marked: none, pill, line or block; [title] start or center; [action] where the
     * main button sits: end, center or start; [tabs] the order of the tabs.
     */
    class Layout(val nav: String? = null, val navLabels: String? = null, val navMark: String? = null, val title: String? = null,
                 val action: String? = null, val actionLabel: Boolean? = null, val tabs: List<String>? = null,
                 val bar: String? = null, val actions: List<String>? = null, val margin: Float? = null, val gap: Float? = null,
                 val rowIcon: String? = null, val sections: String? = null) {
        val set get() = nav != null || navLabels != null || navMark != null || title != null || action != null || actionLabel != null || tabs != null ||
            bar != null || actions != null || margin != null || gap != null || rowIcon != null || sections != null
    }
    /** One screen rearranged: its parts in [order] (any left out follow in their usual order), the ones in [hide] not shown, and how its list starts out ([view]). */
    class Screen(val order: List<String>, val hide: Set<String>, val view: String?)
    /**
     * How things move. [speed] is how fast: 1 as usual, 2 twice as fast, 0 for no movement at all; [pages] and [tabs] are how a screen or tab
     * arrives: slide, fade, rise, zoom or none; [lists] how rows arrive: none, fade, rise, slide or zoom; [press] what a
     * pressed button does: shrink, grow or none; [effects] are extra movement the theme adds.
     */
    class Motion(val speed: Float? = null, val pages: String? = null, val tabs: String? = null, val lists: String? = null, val press: String? = null, val effects: Set<String> = emptySet(),
                 val pagesOwn: Change? = null, val tabsOwn: Change? = null, val listsOwn: Move? = null, val animations: Map<String, Anim> = emptyMap()) {
        val set get() = speed != null || pages != null || tabs != null || lists != null || press != null || effects.isNotEmpty() || pagesOwn != null || tabsOwn != null || listsOwn != null || animations.isNotEmpty()
    }
    /** How something is drawn at one moment: see-through to solid ([alpha]), moved ([x], [y]), sized ([scale]) and turned ([rotate], degrees). Null leaves it as it is. */
    class Pose(val alpha: Float? = null, val x: Float? = null, val y: Float? = null, val scale: Float? = null, val rotate: Float? = null)
    /** A move to or from [pose] over [ms] milliseconds after [delay], eased by [ease]. */
    class Move(val ms: Int, val ease: String, val delay: Int, val pose: Pose)
    /** A transition a theme wrote itself: what arrives starts at [enter]'s pose, what leaves ends at [exit]'s. x and y are parts of the screen's width and height. */
    class Change(val enter: Move?, val exit: Move?)
    /** An animation a theme wrote itself: poses at points ([at], 0 to 1) along [ms] milliseconds. [loop] is none (played once when shown), restart or reverse. */
    class Anim(val ms: Int, val ease: String, val loop: String, val delay: Int, val keys: List<Pair<Float, Pose>>)
    /** What shows while the app opens: a picture (still or moving) on [colour], a line of [text], for [ms] milliseconds. */
    class Splash(val image: String?, val fit: String, val colour: Long?, val text: String, val ms: Int, val enter: String, val exit: String, val bar: Boolean)
    /** A picture: a file in images/ or, for the overlay, a drawn [pattern] (scanlines, grid). [fit] is cover, fit or tile. */
    class Picture(val image: String?, val pattern: String?, val fit: String, val opacity: Float)
    class Art(val background: Picture? = null, val header: Picture? = null, val overlay: Picture? = null, val live: Live? = null) {
        val set get() = background != null || header != null || overlay != null || live != null
    }
    /** A background that moves, drawn by the app: [kind] is rain, streams, particles or lines, in the colour of the role [colour]. [density] is 0 to 1, [speed] 0 to 3. */
    class Live(val kind: String, val colour: String?, val density: Float, val speed: Float, val opacity: Float)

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
        fun one(o: JSONObject, key: String, vararg allowed: String): String? = if (!o.has(key)) null else o.optString(key).takeIf { it in allowed } ?: error("theme.json: \"$key\" must be one of ${allowed.joinToString()}")
        fun many(o: JSONObject, key: String, allowed: List<String>): List<String>? = o.optJSONArray(key)?.let { a -> (0 until a.length()).map { i -> a.optString(i).also { require(it in allowed) { "theme.json: \"$key\" can hold ${allowed.joinToString()}" } } } }
        fun num(o: JSONObject, key: String, min: Double, max: Double): Float? = if (!o.has(key)) null else o.optDouble(key, Double.NaN).takeIf { !it.isNaN() && it >= min && it <= max }?.toFloat()
            ?: error("theme.json: \"$key\" must be a number from ${min.toString().removeSuffix(".0")} to ${max.toString().removeSuffix(".0")}")
        fun short(o: JSONObject, key: String): String = o.optString(key).also { require(it.length <= 6 && it.none { c -> c.isISOControl() }) { "theme.json: \"$key\" can be up to 6 characters" } }
        val shape = Shape(one(s, "shape", "round", "cut")?.let { it == "cut" }, many(s, "cornersOn", CORNERS)?.toSet(), num(s, "lineWidth", 0.0, 4.0),
            if (s.has("lineColor")) s.optString("lineColor").takeIf { it in ROLES } ?: error("theme.json: \"lineColor\" must be the name of a colour, like primary or outline") else null)
        val text = TextLook(many(s, "caps", listOf("titles", "tabs"))?.toSet().orEmpty(), num(s, "titleSpacing", 0.0, 8.0), short(s, "titlePrefix"), short(s, "titleSuffix"))
        val l = m.optJSONObject("layout") ?: JSONObject()
        val tabs = many(l, "tabs", TABS)?.also { require(it.size == TABS.size && it.toSet().size == TABS.size) { "theme.json: \"tabs\" must name each of ${TABS.joinToString()} once" } }
        val layout = Layout(one(l, "nav", "bottom", "top", "floating", "side"), one(l, "navLabels", "always", "selected", "none"), one(l, "navMark", "none", "pill", "line", "block"),
            one(l, "title", "start", "center"), one(l, "action", "end", "center", "start"), if (l.has("actionLabel")) l.optBoolean("actionLabel") else null, tabs,
            one(l, "bar", "top", "bottom"), many(l, "actions", ACTIONS)?.also { require(it.size == ACTIONS.size && it.toSet().size == ACTIONS.size) { "theme.json: \"actions\" must name each of ${ACTIONS.joinToString()} once" } },
            num(l, "margin", 0.0, 32.0), num(l, "gap", 0.0, 24.0), one(l, "rowIcon", "start", "end", "none"), one(l, "sections", "start", "center", "end"))
        val screens = linkedMapOf<String, Screen>()
        m.optJSONObject("screens")?.let { all -> for (name in all.keys()) {
            val parts = SCREENS[name] ?: error("theme.json: \"screens\" can hold ${SCREENS.keys.joinToString()}")
            val o = all.optJSONObject(name) ?: error("theme.json: the $name screen must be an object")
            val order = many(o, "order", parts).orEmpty().also { require(it.toSet().size == it.size) { "theme.json: the $name screen names a part twice" } }
            val hide = many(o, "hide", parts).orEmpty().toSet().also { h -> h.firstOrNull { "$name.$it" !in HIDEABLE }?.let { error("theme.json: the $name screen can't hide \"$it\"") } }
            val view = if (name == "automations") one(o, "view", "list", "compact", "tiles") else null
            if (order.isNotEmpty() || hide.isNotEmpty() || view != null) screens[name] = Screen(order, hide, view)
        } }
        val mo = m.optJSONObject("motion") ?: JSONObject()
        // far is how far x and y may go: parts of the screen for a transition, dp for a row or an animation.
        fun pose(o: JSONObject, far: Double) = Pose(num(o, "alpha", 0.0, 1.0), num(o, "x", -far, far), num(o, "y", -far, far), num(o, "scale", 0.0, 3.0), num(o, "rotate", -360.0, 360.0))
        fun move(o: JSONObject?, far: Double): Move? = o?.let { Move((num(it, "ms", 0.0, 2000.0) ?: 260f).toInt(), one(it, "ease", *EASES.toTypedArray()) ?: "inOut", (num(it, "delay", 0.0, 2000.0) ?: 0f).toInt(), pose(it, far)) }
        fun change(key: String): Change? = (mo.opt(key) as? JSONObject)?.let { o -> Change(move(o.optJSONObject("enter"), 1.0), move(o.optJSONObject("exit"), 1.0)) }
        fun preset(key: String, allowed: List<String>): String? = if (mo.opt(key) is JSONObject) null else one(mo, key, *allowed.toTypedArray())
        val animations = linkedMapOf<String, Anim>()
        mo.optJSONObject("animations")?.let { all -> for (name in all.keys()) {
            require(name in ANIMATED) { "theme.json: \"animations\" can hold ${ANIMATED.joinToString()}" }
            val o = all.optJSONObject(name) ?: error("theme.json: the $name animation must be an object")
            val ks = o.optJSONArray("keys") ?: error("theme.json: the $name animation needs \"keys\"")
            require(ks.length() in 2..16) { "theme.json: the $name animation needs 2 to 16 keys" }
            val keys = (0 until ks.length()).map { i -> val k = ks.optJSONObject(i) ?: error("theme.json: each key of the $name animation must be an object")
                (num(k, "at", 0.0, 1.0) ?: error("theme.json: each key of the $name animation needs \"at\", from 0 to 1")) to pose(k, 400.0) }
            require(keys.zipWithNext().all { (a, b) -> a.first < b.first }) { "theme.json: the keys of the $name animation must go up in \"at\"" }
            animations[name] = Anim((num(o, "ms", 100.0, 60000.0) ?: 1000f).toInt(), one(o, "ease", *EASES.toTypedArray()) ?: "linear", one(o, "loop", "none", "restart", "reverse") ?: "none", (num(o, "delay", 0.0, 10000.0) ?: 0f).toInt(), keys)
        } }
        val motion = Motion(num(mo, "speed", 0.0, 3.0), preset("pages", TRANSITIONS), preset("tabs", TRANSITIONS),
            preset("lists", listOf("none", "fade", "rise", "slide", "zoom")), one(mo, "press", "shrink", "grow", "none"), many(mo, "effects", EFFECTS)?.toSet().orEmpty(),
            change("pages"), change("tabs"), move(mo.opt("lists") as? JSONObject, 400.0), animations)
        val splash = m.optJSONObject("splash")?.let { o ->
            val image = o.optString("image").takeIf { it.isNotEmpty() }?.also { require(IMAGE_FILE.matches(it)) { "theme.json: the splash picture must be a PNG, JPEG, WebP or GIF in images/" } }
            val text = o.optString("text").also { require(it.length <= 40 && it.none { c -> c.isISOControl() }) { "theme.json: the splash \"text\" can be up to 40 characters" } }
            require(image != null || text.isNotEmpty()) { "theme.json: the splash needs an \"image\" or a \"text\"" }
            val colour = if (o.has("color") || o.has("colour")) colour(o.optString("color").ifEmpty { o.optString("colour") }) ?: error("theme.json: the splash \"color\" must be a colour like #1A2B3C") else null
            Splash(image, one(o, "fit", "cover", "fit") ?: "fit", colour, text, (num(o, "ms", 300.0, 6000.0) ?: 1800f).toInt(),
                one(o, "enter", "fade", "zoom", "rise", "none") ?: "fade", one(o, "exit", "fade", "zoom", "slide", "none") ?: "fade", if (o.has("bar")) o.optBoolean("bar") else false)
        }
        val a = m.optJSONObject("art") ?: JSONObject()
        fun picture(key: String, patterns: Array<String>, opacity: Double): Picture? = a.optJSONObject(key)?.let { o ->
            val image = o.optString("image").takeIf { it.isNotEmpty() }?.also { require(IMAGE_FILE.matches(it)) { "theme.json: the $key picture must be a PNG, JPEG, WebP or GIF in images/" } }
            val pattern = if (patterns.isEmpty()) null else one(o, "pattern", *patterns)
            require(image != null || pattern != null) { "theme.json: the $key needs an \"image\"${if (patterns.isEmpty()) "" else " or a \"pattern\""}" }
            Picture(image, pattern, one(o, "fit", "cover", "fit", "tile") ?: "cover", num(o, "opacity", 0.0, 1.0) ?: opacity.toFloat())
        }
        val live = a.optJSONObject("live")?.let { o -> Live(one(o, "kind", "rain", "streams", "particles", "lines") ?: error("theme.json: the live background needs a \"kind\": rain, streams, particles or lines"),
            if (o.has("color")) o.optString("color").takeIf { it in ROLES } ?: error("theme.json: the live background's \"color\" must be the name of a colour, like primary") else null,
            num(o, "density", 0.0, 1.0) ?: .5f, num(o, "speed", 0.0, 3.0) ?: 1f, num(o, "opacity", 0.0, 1.0) ?: .5f) }
        val art = Art(picture("background", emptyArray(), 1.0), picture("header", emptyArray(), 1.0), picture("overlay", arrayOf("scanlines", "grid"), 0.12), live)
        val sounds = linkedMapOf<String, String>(); val so = m.optJSONObject("sounds") ?: JSONObject()
        for (k in so.keys()) { if (k == "volume") continue
            require(k in SOUND_EVENTS) { "theme.json: \"sounds\" can hold ${SOUND_EVENTS.joinToString()} and volume" }
            sounds[k] = so.optString(k).also { require(SOUND_FILE.matches(it)) { "theme.json: the $k sound must be an OGG or WAV file in sounds/" } } }
        return ThemeSpec(dark, light, dp("corners", 28), dp("panels", 32), fonts, weight, outlines, shape, text, layout, art, screens, motion, splash, sounds, num(so, "volume", 0.0, 1.0) ?: 1f)
    }

    /** What a look file says it is, for the question asked before adding it. */
    class Peek(val kind: String, val id: String, val name: String, val detail: String, val replaces: String?)

    /** A zip that is a theme or an icon pack, or null for anything else. Reads only names and the small manifest. */
    fun peek(context: Context?, open: () -> InputStream): Peek? {
        var manifest: JSONObject? = null; var kind: String? = null; var ui = 0; var apps = 0; var fonts = 0; var images = 0
        runCatching { ZipInputStream(open().buffered()).use { zip -> var n = 0
            while (n++ <= MAX_FILES) { val e = zip.nextEntry ?: break
                when {
                    e.name == "theme.json" || e.name == "icons.json" -> { if (manifest != null) return null; kind = if (e.name == "theme.json") THEME else ICONS; manifest = JSONObject(String(zip.readBounded(MAX_MANIFEST))) }
                    e.name == "addon.json" -> return null
                    e.name.startsWith("ui/") -> ui++
                    e.name.startsWith("apps/") -> apps++
                    e.name.startsWith("fonts/") -> fonts++
                    e.name.startsWith("images/") -> images++
                }
            } } }.getOrElse { return null }
        val m = manifest ?: return null; val k = kind ?: return null
        val name = m.optString("name").take(100).ifBlank { m.optString("id") }
        val bits = mutableListOf<String>()
        bits += "Version ${m.optString("version", "1.0").take(20)}" + m.optString("author").take(80).let { if (it.isBlank()) "" else ", by $it" }
        m.optString("description").take(400).takeIf { it.isNotBlank() }?.let { bits += it }
        if (k == THEME) runCatching { theme(m) }.getOrNull()?.let { t ->
            bits += when { t.full && t.styled -> "Changes the colours and the style."; t.full -> "Changes the colours."; else -> "Changes the style and keeps the colours of the theme you pick." } +
                (if (t.layout.set || t.screens.isNotEmpty()) " Moves parts of the screens." else "") + (if (t.motion.set) " Changes how things move." else "") + (if (t.splash != null) " Adds an opening screen." else "") + (if (t.sounds.isNotEmpty()) " Adds sounds." else "") +
                (if (fonts > 0) " Carries ${if (fonts == 1) "a font" else "$fonts fonts"}." else "") + (if (images > 0) " Carries ${if (images == 1) "a picture" else "$images pictures"}." else "") + (if (ui + apps > 0) " Brings ${ui + apps} icons of its own." else "")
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
            "jpg", "jpeg" -> starts(0xFF, 0xD8, 0xFF)
            "gif" -> starts(0x47, 0x49, 0x46, 0x38)
            "ogg" -> starts(0x4F, 0x67, 0x67, 0x53)
            "wav" -> starts(0x52, 0x49, 0x46, 0x46) && b.size > 12 && String(b, 8, 4, Charsets.US_ASCII) == "WAVE"
            "svg" -> runCatching { Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(b)).toString() }.getOrNull()?.contains("<svg") == true
            else -> false
        }
    }
    private fun limit(name: String): Int? = when {
        FONT_FILE.matches(name) -> MAX_FONT
        IMAGE_FILE.matches(name) -> MAX_IMAGE
        SOUND_FILE.matches(name) -> MAX_SOUND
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
            t.images.forEach { f -> require(f in files) { "The theme names $f, which isn't in it" } }
            t.sounds.values.forEach { f -> require(f in files) { "The theme names $f, which isn't in it" } }
            require(t.sounds.values.toSet().size <= MAX_SOUNDS) { "A theme can carry at most $MAX_SOUNDS sounds" }
            files.filterKeys { (!it.startsWith("fonts/") || it in t.fonts.values) && (!it.startsWith("images/") || it in t.images) && (!it.startsWith("sounds/") || it in t.sounds.values) }.also { kept ->
                require(kept.keys.count { it.startsWith("fonts/") } <= MAX_FONTS) { "A theme can carry at most $MAX_FONTS fonts" }
                require(kept.keys.count { it.startsWith("images/") } <= MAX_IMAGES) { "A theme can carry at most $MAX_IMAGES pictures" } }
        } else files.filterKeys { !it.startsWith("fonts/") && !it.startsWith("images/") && !it.startsWith("sounds/") }.also { kept -> require(kept.keys.any { it.startsWith("ui/") || it.startsWith("apps/") }) { "The icon pack has no icons in ui/ or apps/" } }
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
        fun files(p: Pack?, folder: String) = p?.files(folder)?.associateBy { it.name.substringBeforeLast('.') }.orEmpty()
        // One icon pack for everything. The theme in use can bring icons too; the pack's come first where both have one.
        val id = pickedIcons(db); val pack = id?.let { get(context, ICONS, it) }
        val theme = picked(db, PICK_THEME)?.let { get(context, THEME, it) }
        val tint = (pack?.takeIf { it.files("ui").isNotEmpty() } ?: theme)?.manifest?.let { it.optBoolean("tint", it.optBoolean("iconTint", true)) } ?: true
        return Index(now, "$id+${theme?.id}", "$id+${theme?.id}", files(theme, "ui") + files(pack, "ui"), files(theme, "apps") + files(pack, "apps"), tint).also { index = it }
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

    /** The icon pack in use, or null for none. */
    fun pickedIcons(db: Database): String? = picked(db, PICK_UI_ICONS) ?: picked(db, PICK_APP_ICONS)
    fun pickIcons(db: Database, id: String?) { if (id == null) { db.removeValue("settings", PICK_UI_ICONS); db.removeValue("settings", PICK_APP_ICONS) } else { db.set("settings", PICK_UI_ICONS, id); db.set("settings", PICK_APP_ICONS, id) }; changes.intValue++ }
    fun picked(db: Database, key: String): String? = (db.get("settings", key) as? String)?.takeIf { it.isNotBlank() }
    fun pick(db: Database, key: String, id: String?) { if (id == null) db.removeValue("settings", key) else db.set("settings", key, id); changes.intValue++ }
}
