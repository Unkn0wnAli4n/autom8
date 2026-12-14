package dev.autom8.wear

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.Wearable
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * This app, updated from the phone. Autom8 on the phone carries the watch app that goes with it; when that one is newer
 * the phone says so ("/a8/update" with its version, size and fingerprint), the watch fetches the file over its link to
 * the phone, checks it arrived whole, and hands it to the system to install. The system only accepts it if it is signed
 * with the same key as the app already here, so nothing but a real Autom8 build can come in this way.
 */
object Update {
    @Volatile private var busy = false

    fun version(c: Context): Long = runCatching { c.packageManager.getPackageInfo(c.packageName, 0).longVersionCode }.getOrDefault(0L)
    private fun tell(c: Context, state: String, detail: String = "", version: Long = 0) {
        android.util.Log.i("Autom8Update", "$state $detail")
        runCatching { Link.send(c, "updateState", JSONObject().put("state", state).put("detail", detail).put("version", version).put("have", version(c))) }
    }

    fun offered(c: Context, o: JSONObject) {
        val version = o.optLong("version"); val size = o.optLong("size"); val sha = o.optString("sha256")
        if (version <= version(c) || size <= 0 || busy) return
        busy = true
        Thread({
            val wake = c.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "autom8:update").apply { acquire(10 * 60_000L) }
            try { run(c, version, size, sha, o.optBoolean("force")) } catch (e: Exception) { tell(c, "failed", e.message ?: e.javaClass.simpleName, version) } finally { busy = false; runCatching { wake.release() } }
        }, "update").start()
    }

    private fun run(c: Context, version: Long, size: Long, sha: String, force: Boolean) {
        // Installing closes the app: not while it's being used, and not on a nearly flat watch.
        val bm = c.getSystemService(BatteryManager::class.java)
        if (!bm.isCharging && bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) < 20) { tell(c, "waiting", "The watch's battery is low", version); return }
        if (!force && inUse(c)) { tell(c, "waiting", "Autom8 is open on the watch", version); return }
        val node = Link.phone(c) ?: return
        tell(c, "fetching", "", version)
        val file = File(c.cacheDir, "update.apk"); file.delete()
        val client = Wearable.getChannelClient(c)
        val channel = Tasks.await(client.openChannel(node, "/a8/apk/$version"), 15, TimeUnit.SECONDS)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            Tasks.await(client.getInputStream(channel), 15, TimeUnit.SECONDS).use { input -> file.outputStream().use { out ->
                val b = ByteArray(32 * 1024)
                while (true) { val n = input.read(b); if (n < 0) break; out.write(b, 0, n); digest.update(b, 0, n); if (file.length() > size + 1024) error("More arrived than was promised") }
            } }
            val got = digest.digest().joinToString("") { "%02x".format(it) }
            if (file.length() != size || !got.equals(sha, ignoreCase = true)) error("The file didn't arrive whole (${file.length()} of $size bytes)")
        } finally { runCatching { client.close(channel) } }
        if (!force && inUse(c)) { tell(c, "waiting", "Autom8 is open on the watch", version); return }
        tell(c, "installing", "", version)
        val installer = c.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(c.packageName); setSize(size)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("autom8", 0, size).use { out -> file.inputStream().use { it.copyTo(out) }; session.fsync(out) }
            val done = PendingIntent.getBroadcast(c, 41, Intent(c, UpdateReceiver::class.java).putExtra("version", version), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
            session.commit(done.intentSender)
        }
        file.delete()
    }

    /** Is someone looking at Autom8 on the watch right now (the list, a question on screen)? */
    private fun inUse(c: Context): Boolean {
        val me = android.app.ActivityManager.RunningAppProcessInfo(); android.app.ActivityManager.getMyMemoryState(me)
        return me.importance <= android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }
}

/** How the install went. The watch may want a tap to allow it the first time: then its question is put on the screen. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val app = c.applicationContext; val version = i.getLongExtra("version", 0)
        when (val status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION") val ask = (if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java) else i.getParcelableExtra(Intent.EXTRA_INTENT)) ?: return
                ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                // Straight onto the screen if the watch allows it, and as a notification to tap either way.
                runCatching { app.startActivity(ask) }
                runCatching {
                    val nm = app.getSystemService(NotificationManager::class.java)
                    nm.createNotificationChannel(NotificationChannel("update", "Updates", NotificationManager.IMPORTANCE_HIGH))
                    nm.notify(42, Notification.Builder(app, "update").setSmallIcon(R.drawable.ic_autom8).setContentTitle("Update Autom8").setContentText("Tap to allow the update from your phone").setAutoCancel(true)
                        .setContentIntent(PendingIntent.getActivity(app, 42, ask, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)).build())
                }
                val wait = goAsync(); Thread { runCatching { Link.send(app, "updateState", JSONObject().put("state", "asking").put("detail", "Allow the update on the watch").put("version", version).put("have", Update.version(app))) }; wait.finish() }.start()
            }
            PackageInstaller.STATUS_SUCCESS -> {}        // the app has been replaced; BootReceiver says hello from the new one
            else -> { val why = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "status $status"
                val wait = goAsync(); Thread { runCatching { Link.send(app, "updateState", JSONObject().put("state", "failed").put("detail", why).put("version", version).put("have", Update.version(app))) }; wait.finish() }.start() }
        }
    }
}
