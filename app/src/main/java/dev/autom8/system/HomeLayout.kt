package dev.autom8.system

import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.os.Build
import android.os.Process
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import dev.autom8.autom8
import org.json.JSONArray
import org.json.JSONObject

/**
 * What is where on a home screen: pages of a grid, a dock along the bottom, and what each spot holds. Kept by Autom8 per
 * launcher (not by the add-on), so the layout stays when a launcher add-on is updated or fails to open.
 */
object HomeLayout {
    /** One thing on the home screen. [page] -1 is the dock. Kinds: app, folder, widget, automation, shortcut, panel. */
    data class Item(
        val id: String = java.util.UUID.randomUUID().toString(), val kind: String, val page: Int, val x: Int, val y: Int, val w: Int = 1, val h: Int = 1,
        val pkg: String = "", val activity: String = "", val widget: Int = 0, val label: String = "", val apps: List<String> = emptyList(), val ref: String = "",
    ) {
        fun covers(p: Int, cx: Int, cy: Int) = page == p && cx in x until x + w && cy in y until y + h
        val app get() = if (pkg.isNotBlank()) "$pkg/$activity" else ""
    }

    /** The layout, plus the person's own choices of size and gestures, which win over what the launcher add-on suggests. */
    data class Layout(val pages: Int, val items: List<Item>, val own: Map<String, Any?>)

    private fun key(name: String) = "home.layout.$name"

    fun load(c: Context, name: String): Layout? = runCatching {
        val o = JSONObject(c.autom8.db.get("settings", key(name)) as? String ?: return null)
        val items = o.optJSONArray("items") ?: JSONArray()
        Layout(o.optInt("pages", 1).coerceIn(1, 12), (0 until items.length()).mapNotNull { i -> items.optJSONObject(i)?.let { j ->
            Item(j.optString("id"), j.optString("kind"), j.optInt("page"), j.optInt("x"), j.optInt("y"), j.optInt("w", 1), j.optInt("h", 1), j.optString("pkg"), j.optString("activity"),
                j.optInt("widget"), j.optString("label"), j.optJSONArray("apps")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty(), j.optString("ref"))
        } }, o.optJSONObject("own")?.let { own -> own.keys().asSequence().associateWith { own.opt(it).takeIf { v -> v != JSONObject.NULL } } }.orEmpty())
    }.getOrNull()

    fun save(c: Context, name: String, l: Layout) {
        val items = JSONArray(); l.items.forEach { i ->
            items.put(JSONObject().put("id", i.id).put("kind", i.kind).put("page", i.page).put("x", i.x).put("y", i.y).put("w", i.w).put("h", i.h).put("pkg", i.pkg).put("activity", i.activity)
                .put("widget", i.widget).put("label", i.label).put("apps", JSONArray(i.apps)).put("ref", i.ref))
        }
        runCatching { c.autom8.db.set("settings", key(name), JSONObject().put("pages", l.pages).put("items", items).put("own", JSONObject(l.own)).toString()) }
    }

    /** A first layout: the launcher's cards across the top, the apps it names below them, and the phone, messages, browser and camera in the dock. */
    fun fresh(c: Context, columns: Int, rows: Int, panel: Boolean, start: List<String>, panelRows: Int = 2, dockOn: Boolean = true, dockColumns: Int = columns): Layout {
        val items = mutableListOf<Item>()
        val ph = panelRows.coerceIn(1, rows - 1)
        if (panel) items += Item(kind = "panel", page = 0, x = 0, y = 0, w = columns, h = ph)
        // Without a dock the everyday apps go on the first page instead.
        val dock = if (dockOn) defaultApps(c).take(dockColumns) else emptyList()
        val first = if (dockOn) start else defaultApps(c).map { it.pkg } + start
        dock.forEachIndexed { i, a -> items += Item(kind = "app", page = -1, x = i, y = 0, pkg = a.pkg, activity = a.activity) }
        var spot = if (panel) ph * columns else 0
        first.distinct().mapNotNull { Home.find(c, it) }.filter { a -> dock.none { it.pkg == a.pkg } }.take(columns * rows - spot).forEach { a ->
            items += Item(kind = "app", page = 0, x = spot % columns, y = spot / columns, pkg = a.pkg, activity = a.activity); spot++
        }
        return Layout(1, items, emptyMap())
    }

    private fun defaultApps(c: Context): List<Home.App> {
        val pm = c.packageManager
        val wanted = listOf(Intent(Intent.ACTION_DIAL), Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_MESSAGING),
            Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_BROWSER), Intent(android.provider.MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA),
            Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_EMAIL))
        return wanted.mapNotNull { runCatching { pm.resolveActivity(it, 0)?.activityInfo?.packageName }.getOrNull() }.filter { it != "android" }.distinct().mapNotNull { Home.find(c, it) }
    }

    /** The first free spot of [w]×[h] on [page], or null when it is full. */
    fun free(l: Layout, page: Int, w: Int, h: Int, columns: Int, rows: Int, except: String? = null): Pair<Int, Int>? {
        for (y in 0..rows - h) for (x in 0..columns - w) if (fits(l, page, x, y, w, h, columns, rows, except)) return x to y
        return null
    }
    fun fits(l: Layout, page: Int, x: Int, y: Int, w: Int, h: Int, columns: Int, rows: Int, except: String? = null): Boolean {
        if (x < 0 || y < 0 || x + w > columns || (page >= 0 && y + h > rows) || (page < 0 && (y != 0 || h != 1 || w != 1))) return false
        return l.items.none { it.id != except && it.page == page && it.x < x + w && x < it.x + it.w && it.y < y + h && y < it.y + it.h }
    }

    // Widgets other apps offer, drawn by Android inside the home screen.
    const val HOST = 0xA8
    @Volatile private var host: AppWidgetHost? = null
    fun host(c: Context): AppWidgetHost = host ?: synchronized(this) { host ?: AppWidgetHost(c.applicationContext, HOST).also { host = it } }
    fun widgets(c: Context): AppWidgetManager = AppWidgetManager.getInstance(c)
    fun providers(c: Context): List<AppWidgetProviderInfo> = runCatching { widgets(c).installedProviders.sortedWith(compareBy({ it.provider.packageName }, { it.loadLabel(c.packageManager) })) }.getOrDefault(emptyList())
    fun dropWidget(c: Context, id: Int) { if (id != 0) runCatching { host(c).deleteAppWidgetId(id) } }

    /** Shortcuts an app offers for its icon (Compose, New tab, a contact…). Only the phone's home app may read these. */
    fun shortcuts(c: Context, pkg: String): List<ShortcutInfo> = runCatching {
        val la = c.getSystemService(LauncherApps::class.java)
        if (!la.hasShortcutHostPermission()) return emptyList()
        la.getShortcuts(LauncherApps.ShortcutQuery().setPackage(pkg).setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED), Process.myUserHandle())
            .orEmpty().filter { it.isEnabled }.sortedBy { it.rank }.take(8)
    }.getOrDefault(emptyList())
    fun shortcut(c: Context, pkg: String, id: String): ShortcutInfo? = runCatching {
        val la = c.getSystemService(LauncherApps::class.java)
        la.getShortcuts(LauncherApps.ShortcutQuery().setPackage(pkg).setShortcutIds(listOf(id)).setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED), Process.myUserHandle())?.firstOrNull()
    }.getOrNull()
    fun startShortcut(c: Context, pkg: String, id: String) = runCatching { c.getSystemService(LauncherApps::class.java).startShortcut(pkg, id, null, null, Process.myUserHandle()) }.isSuccess
    /** Keeps a shortcut on the home screen after the app stops offering it in its own list. */
    fun pin(c: Context, pkg: String, ids: List<String>) = runCatching { c.getSystemService(LauncherApps::class.java).pinShortcuts(pkg, ids, Process.myUserHandle()) }

    private val shortcutIcons = android.util.LruCache<String, ImageBitmap>(100)
    fun cachedShortcutIcon(pkg: String, id: String): ImageBitmap? = shortcutIcons.get("$pkg/$id")
    fun shortcutIcon(c: Context, pkg: String, id: String, info: ShortcutInfo? = null, px: Int = 144): ImageBitmap? = cachedShortcutIcon(pkg, id) ?: runCatching {
        val s = info ?: shortcut(c, pkg, id) ?: return null
        val d = c.getSystemService(LauncherApps::class.java).getShortcutIconDrawable(s, c.resources.displayMetrics.densityDpi) ?: return null
        val b = android.graphics.Bitmap.createBitmap(px, px, android.graphics.Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, px, px); d.draw(android.graphics.Canvas(b))
        b.asImageBitmap().also { shortcutIcons.put("$pkg/$id", it) }
    }.getOrNull()

    /** Which layout the home screen is showing, so shortcuts other apps pin land there. */
    @Volatile var showing: String? = null
    /** Bumped when something outside the home screen changed its layout. */
    val changed = androidx.compose.runtime.mutableIntStateOf(0)

    /** Puts a shortcut an app asked to pin (Chrome's "Add to home screen", a contact) on the first free spot. */
    fun addPinned(c: Context, pkg: String, id: String, label: String, columns: Int = 4, rows: Int = 5): Boolean {
        val name = showing ?: Home.chosen(c)?.let { "${it.addon}/${it.page}" } ?: "plain"
        val l = load(c, name) ?: fresh(c, columns, rows, true, emptyList())
        val cols = (l.own["columns"] as? Number)?.toInt() ?: columns; val rws = (l.own["rows"] as? Number)?.toInt() ?: rows
        val (page, spot) = (0 until l.pages).firstNotNullOfOrNull { p -> free(l, p, 1, 1, cols, rws)?.let { p to it } } ?: (l.pages to (0 to 0))
        save(c, name, l.copy(pages = maxOf(l.pages, page + 1), items = l.items + Item(kind = "shortcut", page = page, x = spot.first, y = spot.second, pkg = pkg, ref = id, label = label)))
        changed.intValue++
        return true
    }

    /** Pulls down the notifications or quick settings, through screen control when it is on, otherwise the way home screens can. */
    fun shade(c: Context, settings: Boolean): Boolean {
        ScreenAdapter.current?.let { s -> if (runCatching { s.perform(if (settings) "quickSettings" else "notifications") }.isSuccess) return true }
        return runCatching {
            val bar = c.getSystemService("statusbar")
            bar.javaClass.getMethod(if (settings) "expandSettingsPanel" else "expandNotificationsPanel").invoke(bar); true
        }.getOrDefault(false)
    }
    /** Lock, recent apps and the like: only through screen control. */
    fun global(action: String): Boolean = ScreenAdapter.current?.let { runCatching { it.perform(action) }.isSuccess } ?: false
    /** Waiting for Android's answer to "allow this home screen to show widgets", and for a widget's own setup screen. */
    @Volatile var onBound: ((Boolean) -> Unit)? = null
    @Volatile var onConfigured: ((Boolean) -> Unit)? = null
    fun widgetsSupported() = Build.VERSION.SDK_INT >= 26
}
