package dev.autom8.system

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import dev.autom8.BuildConfig
import dev.autom8.R
import dev.autom8.autom8
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

/**
 * Autom8 keeps itself up to date from its releases page on GitHub (BuildConfig.UPDATE_REPO, "owner/name").
 *
 * Twice a day, and when asked in Settings, it looks at the newest release. A newer version's APK is downloaded, checked
 * (it must be this app, a higher version, and signed with the same key as the one installed) and handed to Android to
 * install. Android asks for a yes the first time; after that, updates Autom8 installed itself go in without asking.
 * Nothing is installed while an automation is running, and the background engine comes back by itself afterwards.
 *
 * A build with no releases page (UPDATE_REPO empty: one built from source for yourself) never looks.
 */
object Updater {
    data class Release(val version: String, val url: String, val notes: String, val size: Long)
    data class State(val checkedAt: Long, val latest: Release?, val problem: String?, val downloaded: Boolean)

    val repo: String get() = BuildConfig.UPDATE_REPO
    val available: Boolean get() = repo.isNotBlank()
    private const val CHANNEL = "updates"
    private const val NOTE = 0x0A80
    private fun db(c: Context) = c.autom8.db
    fun auto(c: Context) = db(c).get("settings", "update.auto") != false
    fun setAuto(c: Context, on: Boolean) { db(c).set("settings", "update.auto", on); schedule(c) }

    /** Is [a] a later version than [b]? ("v0.10.1" against "0.9"): numbers compared part by part. */
    fun newer(a: String, b: String): Boolean {
        fun parts(v: String) = v.trim().removePrefix("v").removePrefix("V").split('.', '-', '+').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        val x = parts(a); val y = parts(b)
        for (i in 0 until maxOf(x.size, y.size)) { val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }; if (d != 0) return d > 0 }
        return false
    }

    @Suppress("UNCHECKED_CAST")
    fun state(c: Context): State {
        val m = (db(c).get("engine", "update.state") as? Map<String, Any?>).orEmpty()
        val latest = (m["version"] as? String)?.takeIf { it.isNotBlank() && newer(it, BuildConfig.VERSION_NAME) }?.let { Release(it, m["url"] as? String ?: "", m["notes"] as? String ?: "", (m["size"] as? Number)?.toLong() ?: 0) }
        return State((m["checkedAt"] as? Number)?.toLong() ?: 0, latest, m["problem"] as? String, latest != null && file(c, latest.version).let { it.exists() && it.length() == latest.size })
    }
    private fun save(c: Context, r: Release?, problem: String?) = db(c).set("engine", "update.state",
        mapOf("checkedAt" to System.currentTimeMillis(), "version" to (r?.version ?: ""), "url" to (r?.url ?: ""), "notes" to (r?.notes ?: ""), "size" to (r?.size ?: 0), "problem" to problem))
    private fun file(c: Context, version: String) = File(File(c.cacheDir, "update").apply { mkdirs() }, "autom8-$version.apk")

    /** Asks GitHub for the newest release. Returns it when it's newer than what's installed, null when up to date. Not on the main thread. */
    fun check(c: Context): Release? {
        check(available) { "This build has no releases page to update from" }
        try {
            val conn = URL("https://api.github.com/repos/$repo/releases/latest").openConnection() as HttpURLConnection
            conn.connectTimeout = 15000; conn.readTimeout = 20000
            conn.setRequestProperty("Accept", "application/vnd.github+json"); conn.setRequestProperty("User-Agent", "Autom8/${BuildConfig.VERSION_NAME}")
            if (conn.responseCode == 404) { save(c, null, null); return null }          // no release published yet
            check(conn.responseCode == 200) { if (conn.responseCode == 403) "GitHub is asking to slow down: try again in a while" else "GitHub answered ${conn.responseCode}" }
            val o = JSONObject(conn.inputStream.bufferedReader().readText())
            val version = o.optString("tag_name").removePrefix("v")
            val assets = o.optJSONArray("assets"); var apk: JSONObject? = null
            if (assets != null) for (i in 0 until assets.length()) { val a = assets.getJSONObject(i); val n = a.optString("name"); if (n == "autom8.apk") { apk = a; break }; if (apk == null && n.endsWith(".apk") && !n.contains("watch")) apk = a }
            val r = if (apk != null && newer(version, BuildConfig.VERSION_NAME)) Release(version, apk.getString("browser_download_url"), o.optString("body").take(4000), apk.optLong("size")) else null
            save(c, r, null)
            File(c.cacheDir, "update").listFiles()?.forEach { f -> if (r == null || f.name != "autom8-${r.version}.apk") f.delete() }
            return r
        } catch (e: Exception) { val was = state(c).latest; save(c, was, e.message ?: "Couldn't reach GitHub"); throw e }
    }

    /** Downloads [r]'s APK (once) and checks it. [progress] gets 0..1. Not on the main thread. */
    fun download(c: Context, r: Release, progress: (Float) -> Unit = {}): File {
        val out = file(c, r.version)
        if (!(out.exists() && out.length() == r.size)) {
            check(r.url.startsWith("https://github.com/$repo/")) { "The download isn't from Autom8's releases page" }
            val part = File(out.path + ".part")
            val conn = URL(r.url).openConnection() as HttpURLConnection
            conn.connectTimeout = 15000; conn.readTimeout = 30000; conn.instanceFollowRedirects = true; conn.setRequestProperty("User-Agent", "Autom8/${BuildConfig.VERSION_NAME}")
            check(conn.responseCode == 200) { "The download failed (${conn.responseCode})" }
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: r.size
            conn.inputStream.use { input -> part.outputStream().use { o -> val buf = ByteArray(1 shl 16); var done = 0L
                while (true) { val n = input.read(buf); if (n < 0) break; o.write(buf, 0, n); done += n; if (total > 0) progress((done.toFloat() / total).coerceIn(0f, 1f)) } } }
            check(r.size <= 0 || part.length() == r.size) { "The download was cut short" }
            check(part.renameTo(out)) { "Couldn't keep the download" }
        }
        verify(c, out)?.let { out.delete(); error(it) }
        return out
    }

    /** What's wrong with this APK as an update, or null when it's fine: it must be this app, newer, and signed like the installed one. */
    private fun verify(c: Context, apk: File): String? {
        val pm = c.packageManager
        val info = pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNING_CERTIFICATES) ?: return "The download isn't an Android app"
        if (info.packageName != c.packageName) return "The download isn't Autom8"
        val mine = pm.getPackageInfo(c.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        if (info.longVersionCode <= mine.longVersionCode) return "The download isn't newer than what's installed"
        fun certs(i: android.content.pm.PackageInfo) = i.signingInfo?.let { s -> (if (s.hasMultipleSigners()) s.apkContentsSigners else s.signingCertificateHistory)?.map { it.toByteArray().contentHashCode() }?.toSet() }
        val a = certs(info); val b = certs(mine)
        // (Where the phone can't read a file's signature, Android's own check at install still refuses a different key.)
        if (a != null && b != null && a.isNotEmpty() && a.intersect(b).isEmpty()) return "This copy of Autom8 was signed with a different key than the release (it was built from source, or installed from somewhere else), so it can't be updated in place. Export your automations, uninstall, and install the release."
        return null
    }

    /** Whether something is going on that an install (which restarts the app) would cut off. */
    fun busy(c: Context): Boolean = runCatching { db(c).runs().any { it.state == "running" && System.currentTimeMillis() - it.started < 30 * 60_000L } }.getOrDefault(false) || HiddenScreen.session.value != null

    /** Hands the checked APK to Android. The app is restarted by the install; [UpdateReceiver] hears how it went. */
    fun install(c: Context, apk: File, version: String) {
        val pi = c.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(c.packageName); setSize(apk.length())
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            if (Build.VERSION.SDK_INT >= 26) setInstallReason(PackageManager.INSTALL_REASON_USER)
        }
        val id = pi.createSession(params)
        pi.openSession(id).use { s ->
            s.openWrite("autom8.apk", 0, apk.length()).use { o -> apk.inputStream().use { it.copyTo(o, 1 shl 16) }; s.fsync(o) }
            db(c).set("engine", "update.installing", version)
            val done = PendingIntent.getBroadcast(c, id, Intent(c, UpdateReceiver::class.java).setAction("dev.autom8.action.UPDATE_STATUS"), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
            s.commit(done.intentSender)
        }
    }

    /** Check, download and install in one go (the daily worker, and "Update now"). Returns a line saying what happened. */
    fun run(c: Context, byHand: Boolean, progress: (Float) -> Unit = {}): String {
        val r = check(c) ?: return "Autom8 ${BuildConfig.VERSION_NAME} is the latest version"
        if (!byHand && !auto(c)) { tell(c, "Autom8 ${r.version} is available", "Open Settings to update.", null); return "Autom8 ${r.version} is available" }
        val apk = try { download(c, r, progress) } catch (e: Exception) { save(c, r, e.message); throw e }
        if (!byHand && busy(c)) return "Autom8 ${r.version} is ready; it installs when nothing is running"
        install(c, apk, r.version)
        return "Installing Autom8 ${r.version}…"
    }

    /** Looks for updates twice a day when there's a connection (or stops looking, when switched off or there's nowhere to look). */
    fun schedule(c: Context) {
        val wm = runCatching { WorkManager.getInstance(c) }.getOrNull() ?: return
        if (!available) { wm.cancelUniqueWork("updates"); return }
        wm.enqueueUniquePeriodicWork("updates", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<UpdateWorker>(12, TimeUnit.HOURS).setInitialDelay(20, TimeUnit.MINUTES).setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build())
    }

    /** On start-up: if this is the first run of a version the updater installed, say so once and tidy up. */
    fun started(c: Context) {
        schedule(c)
        val was = db(c).get("engine", "update.installing") as? String ?: return
        db(c).set("engine", "update.installing", null)
        if (was == BuildConfig.VERSION_NAME) { File(c.cacheDir, "update").deleteRecursively(); save(c, null, null); tell(c, "Autom8 was updated to $was", "Your automations carried on as they were.", null, quiet = true) }
    }

    internal fun tell(c: Context, title: String, text: String, tap: PendingIntent?, quiet: Boolean = false) {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "App updates", NotificationManager.IMPORTANCE_LOW))
        val open = tap ?: PendingIntent.getActivity(c, NOTE, Intent(c, dev.autom8.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        runCatching { nm.notify(NOTE, NotificationCompat.Builder(c, CHANNEL).setSmallIcon(R.drawable.ic_autom8).setContentTitle(title).setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open).setAutoCancel(true).setSilent(quiet).build()) }
    }
}

class UpdateWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result = runCatching { Updater.run(applicationContext, byHand = false) }.fold({ Result.success() }, { Result.retry() })
}

/** Hears from Android how an install went: it needs a yes from the person (the first time), or it failed. Success restarts the app, so that's noticed at start-up instead. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION") val confirm = (if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java) else intent.getParcelableExtra(Intent.EXTRA_INTENT)) ?: return
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                // Straight to Android's "update this app?" when Autom8 is open; otherwise a notification that leads there.
                val shown = InputRequests.foreground > 0 && runCatching { context.startActivity(confirm) }.isSuccess
                if (!shown) Updater.tell(context, "Autom8 update is ready", "Tap to install it. After this once, updates install themselves.",
                    PendingIntent.getActivity(context, 1, confirm, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            }
            PackageInstaller.STATUS_SUCCESS -> {}
            else -> {
                context.autom8.db.set("engine", "update.installing", null)
                val why = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
                if (status != PackageInstaller.STATUS_FAILURE_ABORTED) Updater.tell(context, "Autom8 couldn't update itself", when (status) {
                    PackageInstaller.STATUS_FAILURE_STORAGE -> "There isn't enough free space."
                    PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "This copy can't be updated in place (it was signed with a different key). $why"
                    else -> why.ifBlank { "Android refused the install." } }, null)
            }
        }
    }
}
