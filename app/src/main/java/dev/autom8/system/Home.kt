package dev.autom8.system

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import dev.autom8.autom8
import dev.autom8.data.UserAddons

/**
 * Autom8 as the phone's home screen. Off until the person switches it on; then the Home button shows [dev.autom8.HomeActivity],
 * which draws the home page of the launcher add-on they picked, or a plain app grid when there is none or it fails.
 */
object Home {
    /** An app as the home screen lists it: one of its launcher entries. */
    data class App(val pkg: String, val activity: String, val label: String)

    private fun entry(c: Context) = ComponentName(c.packageName, "dev.autom8.Home")
    fun on(c: Context) = c.packageManager.getComponentEnabledSetting(entry(c)) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
    /** Makes Autom8 one of the home apps Android offers (or takes it out of that list). */
    fun setOn(c: Context, on: Boolean) = c.packageManager.setComponentEnabledSetting(entry(c),
        if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
    /** Whether the Home button opens Autom8 now. */
    fun isDefault(c: Context) = runCatching { c.packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName == c.packageName }.getOrDefault(false)
    /** Android's page for picking the home app. */
    fun pickerIntent(): Intent = Intent(Settings.ACTION_HOME_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** A launcher: an add-on's page marked as a home page. */
    data class Launcher(val addon: String, val page: String, val name: String)
    /** A launcher that was just switched on, waiting to be offered as the home screen. */
    val offer = androidx.compose.runtime.mutableStateOf<Launcher?>(null)
    fun launchers(c: Context): List<Launcher> = UserAddons.all(c.autom8.db).filter { it.on }.flatMap { a -> a.pages.filter { it.home }.map { Launcher(a.id, it.id, a.name) } }
    /** The picked launcher, or null for the plain grid (also when the picked one was removed or switched off). */
    fun chosen(c: Context): Launcher? {
        val v = c.autom8.db.get("settings", "home.launcher") as? String ?: return launchers(c).firstOrNull()?.takeIf { c.autom8.db.get("settings", "home.plain") != true }
        if (v == "plain") return null
        return launchers(c).firstOrNull { "${it.addon}/${it.page}" == v }
    }
    fun choose(c: Context, l: Launcher?) = c.autom8.db.set("settings", "home.launcher", l?.let { "${it.addon}/${it.page}" } ?: "plain")

    @Volatile private var cached: List<App>? = null
    fun forget() { cached = null; icons.evictAll() }
    /** Every app with a launcher entry, by name. Kept until an app is installed or removed. */
    fun apps(c: Context): List<App> = cached ?: run {
        val pm = c.packageManager
        pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { App(it.activityInfo.packageName, it.activityInfo.name, it.loadLabel(pm).toString()) }
            .distinctBy { it.pkg to it.activity }.sortedBy { it.label.lowercase() }.also { cached = it }
    }
    fun find(c: Context, pkg: String) = apps(c).firstOrNull { it.pkg == pkg }

    private val icons = android.util.LruCache<String, ImageBitmap>(400)
    // Icons are kept under the icon pack in use, so picking another one draws them again.
    @Volatile private var pack = ""
    fun cachedIcon(a: App): ImageBitmap? = icons.get(a.pkg + "/" + a.activity + "@" + pack)
    /** An app's icon, drawn once at [px] and kept: the picked icon pack's when it has one. Call off the main thread. */
    fun icon(c: Context, a: App, px: Int = 144): ImageBitmap? = run { pack = dev.autom8.data.Looks.iconKey(c); cachedIcon(a) } ?: runCatching {
        dev.autom8.data.Looks.appBitmap(c, a.pkg, px)?.let { return@runCatching it.asImageBitmap().also { b -> icons.put(a.pkg + "/" + a.activity + "@" + pack, b) } }
        val d = c.packageManager.getActivityIcon(ComponentName(a.pkg, a.activity))
        val b = android.graphics.Bitmap.createBitmap(px, px, android.graphics.Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, px, px); d.draw(android.graphics.Canvas(b))
        b.asImageBitmap().also { icons.put(a.pkg + "/" + a.activity + "@" + pack, it) }
    }.getOrNull()

    /**
     * An app's icon as a white line drawing: the one-colour glyph Android 13+ apps give for themed icons, or else a thin ring
     * with the app's first letter. [line] traces the glyph's edges so it is drawn in thin lines. Drawn once at [px] and kept. Call off the main thread.
     */
    fun monoIcon(c: Context, a: App, px: Int = 144, line: Boolean = false): ImageBitmap? = icons.get(a.pkg + "/" + a.activity + if (line) "#line" else "#mono") ?: runCatching {
        val b = android.graphics.Bitmap.createBitmap(px, px, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(b)
        val d = c.packageManager.getActivityIcon(ComponentName(a.pkg, a.activity))
        val glyph = if (android.os.Build.VERSION.SDK_INT >= 33) (d as? android.graphics.drawable.AdaptiveIconDrawable)?.monochrome else null
        if (glyph != null) {
            // The glyph sits in a 108-unit square of which the middle 72 show; that middle fills the bitmap.
            val pad = px / 4
            glyph.setBounds(-pad, -pad, px + pad, px + pad)
            glyph.colorFilter = android.graphics.PorterDuffColorFilter(android.graphics.Color.WHITE, android.graphics.PorterDuff.Mode.SRC_IN)
            glyph.draw(canvas)
            if (line) outline(b, (px / 48).coerceAtLeast(2))
        } else {
            val stroke = px / 40f
            val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.WHITE; style = android.graphics.Paint.Style.STROKE; strokeWidth = stroke }
            canvas.drawCircle(px / 2f, px / 2f, px * 0.32f, p)
            p.style = android.graphics.Paint.Style.FILL; p.textSize = px * 0.3f; p.textAlign = android.graphics.Paint.Align.CENTER
            p.typeface = android.graphics.Typeface.create("sans-serif-light", android.graphics.Typeface.NORMAL)
            val letter = a.label.trim().take(1).uppercase()
            canvas.drawText(letter, px / 2f, px / 2f - (p.descent() + p.ascent()) / 2, p)
        }
        b.asImageBitmap().also { icons.put(a.pkg + "/" + a.activity + if (line) "#line" else "#mono", it) }
    }.getOrNull()
    fun cachedMono(a: App, line: Boolean): ImageBitmap? = icons.get(a.pkg + "/" + a.activity + if (line) "#line" else "#mono")

    /** Keeps only the rim of each shape in [b], [w] pixels wide, so filled shapes become line drawings. */
    private fun outline(b: android.graphics.Bitmap, w: Int) {
        val n = b.width; val h = b.height
        val src = IntArray(n * h); b.getPixels(src, 0, n, 0, 0, n, h)
        fun inside(x: Int, y: Int) = x in 0 until n && y in 0 until h && (src[y * n + x] ushr 24) > 127
        val out = IntArray(n * h)
        for (y in 0 until h) for (x in 0 until n) {
            if (!inside(x, y)) continue
            var edge = false
            loop@ for (dy in -w..w) for (dx in -w..w) if (dx * dx + dy * dy <= w * w && !inside(x + dx, y + dy)) { edge = true; break@loop }
            if (edge) out[y * n + x] = src[y * n + x]
        }
        b.setPixels(out, 0, n, 0, 0, n, h)
    }

    /** How many notifications each app has showing (needs Notification access; empty without it). */
    fun badges(): Map<String, Int> = runCatching {
        dev.autom8.messaging.MessageNotificationAccess.current?.activeNotifications.orEmpty()
            .filter { !it.isOngoing && it.notification.flags and android.app.Notification.FLAG_GROUP_SUMMARY == 0 }
            .groupingBy { it.packageName }.eachCount()
    }.getOrDefault(emptyMap())

    fun launch(c: Context, a: App) = runCatching {
        c.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(ComponentName(a.pkg, a.activity))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
    }.isSuccess
    fun launch(c: Context, pkg: String) = find(c, pkg)?.let { launch(c, it) }
        ?: runCatching { c.startActivity(c.packageManager.getLaunchIntentForPackage(pkg)!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
    fun info(c: Context, pkg: String) = runCatching { c.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }

    /** For add-ons: the apps a home screen can show. */
    fun installed(c: Context): List<Map<String, Any?>> = apps(c).distinctBy { it.pkg }.map { mapOf("package" to it.pkg, "name" to it.label) }
}
