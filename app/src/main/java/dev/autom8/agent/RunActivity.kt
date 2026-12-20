package dev.autom8.agent

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import dev.autom8.R
import dev.autom8.autom8
import dev.autom8.data.Automation
import dev.autom8.runtime.Scheduler

/**
 * Invisible entry point for shortcuts and assistants: autom8://run/<id> runs an automation, and
 * autom8://voice?text=… sends a voice command. Shows a short confirmation and closes.
 */
class RunActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent?.data
        val message = try {
            when {
                uri?.host == "run" -> { val a = autom8.db.automation(uri.lastPathSegment.orEmpty()) ?: error("That automation no longer exists")
                    // Home-screen icons and Autom8's own tiles may run things; another app only if you've allowed links from other apps.
                    if (!trustedCaller()) { error("Blocked: another app tried to run ${a.name}. Allow it in Settings → Backup & privacy.") }
                    Scheduler.enqueue(this, a); "Running ${a.name}" }
                // NFC tags (or links) written as autom8://tag/<name> run automations with the "NFC tag" trigger.
                // Same rule as running one: a tag read by the phone, the home screen or Autom8 itself; another app or a web page only if allowed.
                uri?.host == "tag" -> { val tag = uri.lastPathSegment.orEmpty()
                    if (!trustedCaller()) error("Blocked: another app tried to start the tag “$tag”. Allow it in Settings → Backup & privacy.")
                    dev.autom8.runtime.Scheduler.dispatch(this, "nfc.tag", mapOf("tag" to tag), "tag:$tag:${System.currentTimeMillis() / 3000}"); "Tag “$tag”" }
                uri?.host == "voice" -> { val text = uri.getQueryParameter("text") ?: intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
                    if (!trustedCaller()) error("Blocked: another app tried to send a voice command. Allow it in Settings → Backup & privacy.")
                    "Voice command sent to ${VoiceCommands.dispatch(this, text, "shortcut")} automation(s)" }
                else -> "Nothing to run"
            }
        } catch (e: Exception) { e.message ?: "Couldn't run it" }
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        finish()
    }

    /** Who started this, as Android reports it (an app can't fake it unless it passes its own referrer, which counts as untrusted). */
    private fun caller(): String? = if (intent?.hasExtra(Intent.EXTRA_REFERRER) == true || intent?.hasExtra(Intent.EXTRA_REFERRER_NAME) == true) "an app hiding its name" else referrer?.takeIf { it.scheme == "android-app" }?.host
    private fun trustedCaller(): Boolean {
        if (autom8.db.get("settings", "safety.linksFromApps") == true) return true
        val who = caller() ?: return intent?.hasExtra(Intent.EXTRA_REFERRER) != true && intent?.hasExtra(Intent.EXTRA_REFERRER_NAME) != true      // no caller at all: the system itself (a tile, adb)
        // Autom8's own widgets and shortcuts carry this install's key. Without it, "from Autom8" means something inside
        // Autom8 was steered into opening the link (an add-on page, a link in text), which earns no trust.
        if (who == packageName) return intent?.getStringExtra(KEY) == key(this)
        if (who == "android" || who == "com.android.systemui" || who == "com.android.shell") return true
        val homes = packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0).map { it.activityInfo.packageName }
        if (who in homes) return true
        // Parts of the phone itself (the NFC service reading a tag, the phone maker's assistant): pre-installed, not downloaded.
        return runCatching { packageManager.getApplicationInfo(who, 0).flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM != 0 }.getOrDefault(false)
    }

    companion object {
        fun intent(context: Context, a: Automation) = Intent(Intent.ACTION_VIEW, Uri.parse("autom8://run/${a.id}"), context, RunActivity::class.java).putExtra(KEY, key(context))
        private const val KEY = "dev.autom8.key"
        /** A random key made once per install and never leaving the phone (not in backups: see data_extraction_rules.xml). */
        private fun key(context: Context): String {
            val prefs = context.getSharedPreferences("local_keys", Context.MODE_PRIVATE)
            return prefs.getString("run", null) ?: java.util.UUID.randomUUID().toString().also { prefs.edit().putString("run", it).apply() }
        }
        private fun shortcut(context: Context, a: Automation) = ShortcutInfoCompat.Builder(context, "run-${a.id}").setShortLabel(a.name.take(24)).setLongLabel("Run ${a.name}".take(45))
            .setIcon(IconCompat.createWithResource(context, R.drawable.ic_autom8)).setIntent(intent(context, a)).build()
        /** Puts a one-tap "run" icon on the home screen. */
        fun pin(context: Context, a: Automation): Boolean = ShortcutManagerCompat.isRequestPinShortcutSupported(context) && ShortcutManagerCompat.requestPinShortcut(context, shortcut(context, a), null)
        /** Long-press-the-app-icon shortcuts (and assistant suggestions) for the most recently used automations. */
        fun refreshDynamic(context: Context) = runCatching {
            val list = context.autom8.db.automations().sortedByDescending { it.updated }.take(ShortcutManagerCompat.getMaxShortcutCountPerActivity(context).coerceAtMost(4))
            ShortcutManagerCompat.setDynamicShortcuts(context, list.map { shortcut(context, it) })
        }
    }
}
