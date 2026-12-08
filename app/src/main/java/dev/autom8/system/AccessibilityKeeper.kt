package dev.autom8.system

import android.content.Context
import android.content.pm.PackageManager
import android.os.Looper
import android.provider.Settings
import dev.autom8.autom8

/**
 * Keeps Autom8's accessibility service (UI automation) connected. When the app is closed completely, Android often
 * leaves the service switched on in Settings but no longer connected, and only reconnects it when you toggle it — so
 * Autom8 does that toggle itself, using WRITE_SECURE_SETTINGS (granted once through Shizuku). It also puts the entry
 * back if Android removed it, but only if you had turned it on before (Autom8 never switches it on by itself).
 */
object AccessibilityKeeper {
    private const val WRITE = "android.permission.WRITE_SECURE_SETTINGS"
    @Volatile private var busy = false
    @Volatile var lastResult: String? = null; private set

    private fun component(context: Context) = "${context.packageName}/${ScreenAdapter::class.java.name}"
    /** Set the first time the service connects: the user wants it on. */
    fun markWanted(context: Context) = runCatching { if (context.autom8.db.get("settings", "a11y.wanted") != true) context.autom8.db.set("settings", "a11y.wanted", true) }
    fun wanted(context: Context) = runCatching { context.autom8.db.get("settings", "a11y.wanted") == true }.getOrDefault(false)
    fun canWrite(context: Context) = context.checkSelfPermission(WRITE) == PackageManager.PERMISSION_GRANTED

    /** Grants Autom8 WRITE_SECURE_SETTINGS through Shizuku if it can (off the main thread). */
    private fun grant(context: Context): Boolean {
        if (canWrite(context)) return true
        val s = ShizukuClient.status()
        if (s["authorized"] != true) return false
        runCatching { ShizukuClient.call(context, "grantSecureSettings") }.onFailure { lastResult = "Couldn't grant through Shizuku: ${it.message}" }
        return canWrite(context)
    }

    /** Reconnects the service if it should be on but isn't connected. Returns true when it's connected. Blocks up to ~4 s. */
    fun ensure(context: Context): Boolean {
        if (ScreenAdapter.current != null) return true
        if (Looper.myLooper() == Looper.getMainLooper()) { Thread { ensure(context) }.start(); return false }
        if (busy || !wanted(context)) return ScreenAdapter.current != null
        busy = true
        try {
            if (!grant(context)) { lastResult = lastResult ?: "Needs Shizuku once to keep UI automation connected"; return false }
            val cr = context.contentResolver
            val me = component(context)
            val list = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty().split(':').filter { it.isNotBlank() }
            val others = list.filterNot { it.startsWith("${context.packageName}/") }
            // Off and on again: that's what makes Android bind the service.
            if (list.size != others.size) { Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, others.joinToString(":")); Thread.sleep(700) }
            Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, (others + me).joinToString(":"))
            Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            repeat(40) { if (ScreenAdapter.current != null) { lastResult = "Reconnected"; return true }; Thread.sleep(100) }
            lastResult = "Android didn't reconnect it"
            return false
        } catch (e: Exception) { lastResult = e.message; return false } finally { busy = false }
    }
}
