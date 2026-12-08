package dev.autom8.system

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.media.ImageReader
import android.os.*
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import dev.autom8.BuildConfig
import org.json.JSONObject
import rikka.shizuku.Shizuku
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A private screen the screen agent drives in the background (needs Shizuku). Apps opened there run and can be tapped,
 * typed into and read, while the real screen stays free. Autom8 shows it live, and the person can pause the agent,
 * take over by touching the live view, hand back, or stop.
 */
object HiddenScreen {
    /** keep: stays open after its run ends (reused by the next run of the same automation; closes after 2 idle minutes). */
    data class Session(val displayId: Int, val width: Int, val height: Int, val automationId: String, val automation: String, val run: String, val keep: Boolean = false)

    /** Observable from Compose. */
    val session = mutableStateOf<Session?>(null)
    val frame = mutableStateOf<Bitmap?>(null)
    /** True while the person has taken over: the agent's next screen action waits. */
    val paused = mutableStateOf(false)
    /** Set while the agent is waiting for the person's help; shown in the live view. */
    val helpQuestion = mutableStateOf<String?>(null)
    /** What the person typed for the agent when handing back (optional). */
    @Volatile var helpReply: String? = null
    val steps = mutableStateListOf<String>()
    /** Bumped when the "Watch" notification is tapped, so the app opens the live view. */
    val watchRequest = androidx.compose.runtime.mutableIntStateOf(0)

    private var service: IPrivileged? = null
    private var connection: ServiceConnection? = null
    private var args: Shizuku.UserServiceArgs? = null
    @Volatile private var reader: ImageReader? = null
    private val frameLock = Any()
    private var thread: HandlerThread? = null
    @Volatile private var latest: Bitmap? = null
    private val main = Handler(Looper.getMainLooper())

    fun active(): Session? = session.value

    /** Opens the hidden screen for this run (or reuses it). */
    @Synchronized fun start(context: Context, automationId: String, automation: String, run: String, keep: Boolean = false): Session {
        session.value?.let {
            if (it.run == run) return it.also { s -> if (keep && !s.keep) session.value = s.copy(keep = true) }.let { session.value!! }
            // A kept screen: the same automation picks it up again; anyone else gets it closed for them.
            if (it.keep && it.automationId == automationId) { cancelIdle(); val s = it.copy(run = run, keep = keep || it.keep); session.value = s; return s }
            if (it.keep) stop(context) else error("Another automation (${it.automation}) is using the background screen")
        }
        check(Looper.myLooper() != Looper.getMainLooper())
        check(Shizuku.pingBinder()) { "Background screens need Shizuku running. Open Settings → Shizuku." }
        check(Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) { "Allow Autom8 in Shizuku first (Settings → Shizuku)" }
        val remote = bind(context)
        val m = context.resources.displayMetrics
        val w = m.widthPixels; val h = m.heightPixels; val dpi = m.densityDpi
        val t = HandlerThread("hidden-screen").apply { start() }
        val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)
        var lastUi = 0L
        r.setOnImageAvailableListener({ ir ->
            // Never read a frame while (or after) the reader is being closed: that frees the buffer under us.
            synchronized(frameLock) {
            if (reader !== ir && reader != null) return@setOnImageAvailableListener
            val img = runCatching { ir.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
            try {
                val p = img.planes[0]; val rowPixels = p.rowStride / p.pixelStride
                val full = Bitmap.createBitmap(rowPixels, h, Bitmap.Config.ARGB_8888); full.copyPixelsFromBuffer(p.buffer)
                val bmp = if (rowPixels == w) full else Bitmap.createBitmap(full, 0, 0, w, h)
                latest = bmp
                val now = SystemClock.uptimeMillis()
                if (now - lastUi > 120) { lastUi = now; main.post { frame.value = bmp } }   // ~8 fps for the live view
            } finally { img.close() }
            }
        }, Handler(t.looper))
        val id = remote.createDisplay(r.surface, w, h, dpi)
        reader = r; thread = t
        val s = Session(id, w, h, automationId, automation, run, keep)
        main.post { session.value = s; paused.value = false; steps.clear() }
        session.value = s
        AgentNotice.show(context, automation)
        runCatching { animations(context, off = true) }
        return s
    }

    // ------------------------------------------------------------ Faster runs: no animations while the agent works
    private val scales = listOf("window" to "window_animation_scale", "transition" to "transition_animation_scale", "animator" to "animator_duration_scale")
    /**
     * Android has one animation speed for every screen, so this can't be only for the hidden one: with "Skip animations"
     * on (Settings → Screen agent), animations are switched off while the agent works and put back when it's done.
     */
    private fun animations(context: Context, off: Boolean) {
        val db = (context.applicationContext as dev.autom8.Autom8App).db
        if (off) {
            if (db.get("settings", "agent.fastAnimations") != true) return
            if (db.get("engine", "animations.saved") == null) db.set("engine", "animations.saved", scales.associate { (k, key) -> k to android.provider.Settings.Global.getFloat(context.contentResolver, key, 1f).toDouble() })
            service?.perform("animations", JSONObject().put("window", 0).put("transition", 0).put("animator", 0).toString())
        } else {
            val saved = db.get("engine", "animations.saved") as? Map<*, *> ?: return
            val args = JSONObject(); scales.forEach { (k, _) -> args.put(k, (saved[k] as? Number)?.toDouble() ?: 1.0) }
            val done = runCatching { service?.perform("animations", args.toString()) != null }.getOrDefault(false) ||
                runCatching { ShizukuClient.call(context, "animations", scales.associate { (k, _) -> k to ((saved[k] as? Number)?.toDouble() ?: 1.0) }); true }.getOrDefault(false)
            if (done) db.set("engine", "animations.saved", null)
        }
    }
    /** After a crash or an update mid-run: put the person's animation speeds back. */
    fun restoreAnimations(context: Context) { if (session.value == null) runCatching { animations(context, off = false) } }

    // ------------------------------------------------------------ Screen-off runs
    private var wakeLock: PowerManager.WakeLock? = null
    @Volatile private var panelOff = false

    /**
     * If the phone is asleep, keeps it awake for this run with the display panel switched off: the screen stays dark and locked
     * while the agent works on the hidden screen. Undone by [stop] (and by Android on the next sleep/wake if anything goes wrong).
     */
    fun screenOff(context: Context) {
        darkWake(context)
        watch(context)
    }
    /** Wakes a sleeping phone without lighting it: a wake lock that wakes it, the panel switched off, and a nudge if the lock alone didn't do it. */
    private fun darkWake(context: Context) {
        val pm = context.getSystemService(PowerManager::class.java)
        if (pm.isInteractive) return
        val remote = service ?: return
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        @Suppress("DEPRECATION")
        wakeLock = pm.newWakeLock(PowerManager.SCREEN_DIM_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "autom8:screen-off-run").apply { acquire(30 * 60_000L) }
        runCatching { remote.perform("setPanel", JSONObject().put("on", false).toString()) }
        panelOff = true
        // The lock doesn't always wake it (straight after the phone was sent to sleep, for one): check, and press "wake" if not.
        Thread.sleep(350)
        if (!pm.isInteractive) { runCatching { remote.perform("wake", "{}") }; Thread.sleep(250); runCatching { remote.perform("setPanel", JSONObject().put("on", false).toString()) } }
        android.util.Log.i("Autom8Hidden", "phone was asleep: woken dark for the background screen (awake now: ${pm.isInteractive})")
    }
    @Volatile private var watching = false
    /**
     * While a background screen is open, the phone has to stay awake behind its dark panel: asleep, the background screen is
     * black and nothing on it can be read (runs used to sit looking at a black screen until they ran out of time). The phone
     * can fall asleep mid-run: it was awake when the run began and then timed out or was locked, or it was only just sent
     * to sleep by the run before. So it's looked at every second, and woken dark again when it has dropped off.
     * Someone pressing the power button to use their phone must still get it: after a sleep there's a pause before the
     * dark wake, and a phone that comes awake by itself in that pause is theirs (the panel is left alone from then on).
     */
    private fun watch(context: Context) {
        if (watching) return; watching = true
        val app = context.applicationContext
        Thread({
            try {
                val pm = app.getSystemService(PowerManager::class.java); var asleepSince = 0L; var beat = 0
                while (session.value != null) {
                    Thread.sleep(1000)
                    if (session.value == null) break
                    if (pm.isInteractive) {
                        // Awake again without our doing, after dropping off from the dark state: the person woke it. It's their screen now.
                        if (asleepSince != 0L && panelOff) { panelOff = false; runCatching { wakeLock?.takeIf { it.isHeld }?.release() }; wakeLock = null; android.util.Log.i("Autom8Hidden", "the phone was woken by hand: leaving the screen alone") }
                        asleepSince = 0
                        // Dark and awake: the lock screen's own few-second timeout would put it straight back to sleep (the wake lock
                        // doesn't hold it on this phone), so it's kept awake the way a key press would, every couple of seconds.
                        if (panelOff && ++beat % 2 == 0) runCatching { service?.perform("poke", "{}") }.onSuccess { if (beat == 2) android.util.Log.i("Autom8Hidden", "kept awake: $it") }
                        continue
                    }
                    val now = System.currentTimeMillis(); if (asleepSince == 0L) asleepSince = now
                    if (now - asleepSince < (if (panelOff) 6000 else 2500)) continue
                    panelOff = false; runCatching { darkWake(app) }; asleepSince = 0
                }
            } catch (_: Exception) {} finally { watching = false }
        }, "hidden-awake").start()
    }
    private fun restoreScreen() {
        if (!panelOff) return
        panelOff = false
        runCatching { service?.perform("setPanel", JSONObject().put("on", true).toString()) }
        runCatching { service?.perform("sleep", "{}") }
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }; wakeLock = null
    }

    /** Closes the hidden screen; apps on it are closed too. */
    @Synchronized fun stop(context: Context) {
        val s = session.value ?: return
        restoreScreen()
        runCatching { animations(context, off = false) }
        runCatching { service?.releaseDisplay(s.displayId) }
        synchronized(frameLock) {
            reader?.let { r -> runCatching { r.setOnImageAvailableListener(null, null) }; reader = null; runCatching { r.close() } }
        }
        thread?.quitSafely(); thread = null; latest = null
        connection?.let { c -> args?.let { a -> main.post { runCatching { Shizuku.unbindUserService(a, c, true) } } } }
        connection = null; service = null
        session.value = null
        main.post { session.value = null; frame.value = null; paused.value = false }
        AgentNotice.hide(context)
    }

    /** Ends the session if [run] owned it (called when a run finishes, however it ends). */
    fun finishRun(context: Context, run: String) {
        val s = session.value ?: return
        if (s.run != run) return
        if (s.keep) idleStop(context) else stop(context)
    }
    private var idleTask: Runnable? = null
    private fun cancelIdle() { idleTask?.let { main.removeCallbacks(it) }; idleTask = null }
    private fun idleStop(context: Context) {
        cancelIdle()
        val s = session.value
        idleTask = Runnable { Thread({ if (session.value === s) stop(context) }, "hidden-screen-idle").start() }.also { main.postDelayed(it, 120_000) }
    }

    /** The agent waits here while the person has taken over. */
    fun awaitControl(check: () -> Unit) { while (paused.value) { check(); Thread.sleep(150) } }

    /**
     * The agent asks for help: hands control to the person (as Take over does), notifies them with a link to the live view,
     * and waits until they hand back, stop, or [seconds] pass. Returns their note, or null.
     */
    fun askForHelp(context: Context, question: String, seconds: Int, check: () -> Unit): Map<String, Any?> {
        val s = session.value ?: error("No background screen is open")
        helpReply = null
        main.post { helpQuestion.value = question; paused.value = true }
        paused.value = true
        AgentNotice.help(context, s.automation, question)
        val end = System.currentTimeMillis() + seconds * 1000L
        try {
            while (paused.value) {
                check(); Thread.sleep(250)
                if (System.currentTimeMillis() > end) { main.post { paused.value = false }; paused.value = false; return mapOf("helped" to false, "timedOut" to true) }
                if (session.value == null) error("The background screen was closed")
            }
            return mapOf("helped" to true, "note" to helpReply)
        } finally {
            main.post { helpQuestion.value = null }
            AgentNotice.clearHelp(context)
        }
    }

    /**
     * Fingerprint/face sign-in. Android only lets the app that is in front on the real screen use the fingerprint sensor, so the app
     * comes to the real screen just for the check: [retap] re-opens the prompt there, the person is told (nothing to press), and as
     * soon as the check succeeds the app goes back to the background screen. Returns {done, timedOut}.
     */
    fun authenticate(context: Context, reason: String, retap: String?, seconds: Int, check: () -> Unit): Map<String, Any?> {
        val s = session.value ?: error("No background screen is open")
        val remote = service ?: error("Lost the Shizuku connection")
        val screen = ScreenAdapter.requireEnabled()
        // During a screen-off run the panel is dark: light it for the check, darken it again afterwards.
        val wasDark = panelOff
        if (wasDark) runCatching { remote.perform("setPanel", JSONObject().put("on", true).toString()) }
        val moved = JSONObject(remote.displayInput(s.displayId, "toScreen", "{}"))
        check(!moved.has("error")) { moved.optString("error") }
        val task = moved.getJSONObject("value").getInt("task")
        AgentNotice.biometric(context, s.automation, reason)
        val end = System.currentTimeMillis() + seconds * 1000L
        try {
            Thread.sleep(700)
            // Re-open the prompt now that the app is in front (it was cancelled while the app was hidden).
            if (screen.signInPrompt() == null) {
                val tapped = !retap.isNullOrBlank() && screen.clickLabel(null, retap)
                if (!tapped) screen.clickBiometricButton(null)
            }
            val start = screen.fingerprint(null)
            var seen = false; var gone = 0
            while (System.currentTimeMillis() < end) {
                check(); Thread.sleep(300)
                if (screen.signInPrompt() != null) { seen = true; gone = 0; continue }
                gone++
                // Done when the prompt has come and gone and the app has moved on from its sign-in screen.
                if (seen && gone >= 4 && screen.fingerprint(null) != start) return mapOf("done" to true)
                // No prompt at all after a while (e.g. the app signed in another way): carry on.
                if (!seen && gone >= 20 && screen.fingerprint(null) != start) return mapOf("done" to true)
            }
            return mapOf("done" to false, "timedOut" to true, "promptSeen" to seen)
        } finally {
            AgentNotice.clearBiometric(context)
            runCatching { remote.displayInput(s.displayId, "toBackground", JSONObject().put("task", task).toString()) }
            if (wasDark && panelOff) runCatching { remote.perform("setPanel", JSONObject().put("on", false).toString()) }
            Thread.sleep(500)
        }
    }

    fun log(line: String) = main.post { steps.add(0, line); while (steps.size > 50) steps.removeAt(steps.lastIndex) }

    /** PNG of what the hidden screen shows now. */
    fun screenshot(): ByteArray {
        val b = latest ?: run { Thread.sleep(500); latest } ?: error("The background screen hasn't drawn anything yet")
        return java.io.ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    fun input(operation: String, args: Map<String, Any?>) {
        val s = session.value ?: error("No background screen is open")
        val remote = service ?: error("Lost the Shizuku connection")
        val r = JSONObject(remote.displayInput(s.displayId, operation, JSONObject(args).toString()))
        check(!r.has("error")) { r.optString("error") }
    }

    /** Opens [pkg]'s launcher activity on the hidden screen. */
    fun launch(context: Context, pkg: String) {
        runCatching { screenOff(context) }           // a sleeping phone's background screen shows nothing until the phone is (darkly) awake
        val c = context.packageManager.getLaunchIntentForPackage(pkg)?.component ?: error("That app has no launcher screen")
        input("launch", mapOf("component" to c.flattenToString()))
    }

    private fun bind(context: Context): IPrivileged {
        service?.let { if (it.asBinder().isBinderAlive) return it }
        val ready = CountDownLatch(1); var failure: String? = null
        val a = Shizuku.UserServiceArgs(ComponentName(context, PrivilegedService::class.java)).daemon(false).processNameSuffix("system").debuggable(BuildConfig.DEBUG).version(19)
        val c = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) { service = IPrivileged.Stub.asInterface(binder); ready.countDown() }
            override fun onServiceDisconnected(name: ComponentName) { service = null; failure = "Shizuku disconnected"; ready.countDown(); main.post { session.value = null; frame.value = null } }
        }
        main.post { try { Shizuku.bindUserService(a, c) } catch (e: Exception) { failure = e.message; ready.countDown() } }
        check(ready.await(12, TimeUnit.SECONDS)) { "Shizuku didn't respond" }
        check(failure == null) { failure.orEmpty() }
        connection = c; args = a
        return service ?: error("Shizuku service unavailable")
    }
}

/** "Autom8 is using an app in the background" with Watch and Stop. */
object AgentNotice {
    private const val ID = 4107
    fun show(context: Context, automation: String) {
        val nm = context.getSystemService(android.app.NotificationManager::class.java)
        nm.createNotificationChannel(android.app.NotificationChannel("agent", "Background screen agent", android.app.NotificationManager.IMPORTANCE_LOW))
        val flags = android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
        val watch = android.app.PendingIntent.getActivity(context, ID, android.content.Intent(context, dev.autom8.MainActivity::class.java).putExtra("agent", true).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP), flags)
        val stop = android.app.PendingIntent.getBroadcast(context, ID, android.content.Intent(context, AgentStopReceiver::class.java), flags)
        nm.notify(ID, androidx.core.app.NotificationCompat.Builder(context, "agent").setSmallIcon(dev.autom8.R.drawable.ic_autom8)
            .setContentTitle("$automation is using an app in the background").setContentText("Tap to watch, take over or stop")
            .setOngoing(true).setContentIntent(watch).addAction(0, "Watch", watch).addAction(0, "Stop", stop).build())
    }
    fun hide(context: Context) { context.getSystemService(android.app.NotificationManager::class.java).apply { cancel(ID); cancel(HELP) } }

    private const val HELP = 4108
    /** "<automation> needs your help" — high priority; tapping it opens the live view to take over. */
    fun help(context: Context, automation: String, question: String) {
        val nm = context.getSystemService(android.app.NotificationManager::class.java)
        nm.createNotificationChannel(android.app.NotificationChannel("agent_help", "Screen agent needs help", android.app.NotificationManager.IMPORTANCE_HIGH))
        val watch = android.app.PendingIntent.getActivity(context, HELP, android.content.Intent(context, dev.autom8.MainActivity::class.java).putExtra("agent", true)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP), android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE)
        nm.notify(HELP, androidx.core.app.NotificationCompat.Builder(context, "agent_help").setSmallIcon(dev.autom8.R.drawable.ic_autom8)
            .setContentTitle("$automation needs your help").setContentText(question).setStyle(androidx.core.app.NotificationCompat.BigTextStyle().bigText("$question\n\nTap to see the screen, take over, then hand back."))
            .setPriority(androidx.core.app.NotificationCompat.PRIORITY_HIGH).setCategory(androidx.core.app.NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(watch).setAutoCancel(true).addAction(0, "Take over", watch).build())
    }
    /** "<automation> needs you to sign in" with Done: the app is on the real screen for a fingerprint/face/PIN check. */
    fun signIn(context: Context, automation: String, reason: String) {
        val nm = context.getSystemService(android.app.NotificationManager::class.java)
        nm.createNotificationChannel(android.app.NotificationChannel("agent_help", "Screen agent needs help", android.app.NotificationManager.IMPORTANCE_HIGH))
        val done = android.app.PendingIntent.getBroadcast(context, HELP + 1, android.content.Intent(context, AgentResumeReceiver::class.java), android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE)
        nm.notify(HELP, androidx.core.app.NotificationCompat.Builder(context, "agent_help").setSmallIcon(dev.autom8.R.drawable.ic_autom8)
            .setContentTitle("$automation needs you to sign in").setContentText(reason)
            .setStyle(androidx.core.app.NotificationCompat.BigTextStyle().bigText("$reason\n\nThe app is on your screen now. Complete the check, then tap Done and it goes back to working in the background."))
            .setPriority(androidx.core.app.NotificationCompat.PRIORITY_HIGH).setCategory(androidx.core.app.NotificationCompat.CATEGORY_REMINDER).setOngoing(true)
            .addAction(0, "Done", done).build())
    }
    /** Information only: the person needs to use their fingerprint/face; the agent resumes by itself afterwards. */
    fun biometric(context: Context, automation: String, app: String?) {
        val nm = context.getSystemService(android.app.NotificationManager::class.java)
        nm.createNotificationChannel(android.app.NotificationChannel("agent_signin", "Screen agent sign-in checks", android.app.NotificationManager.IMPORTANCE_HIGH))
        nm.notify(HELP + 2, androidx.core.app.NotificationCompat.Builder(context, "agent_signin").setSmallIcon(dev.autom8.R.drawable.ic_autom8)
            .setContentTitle("Use your fingerprint or face to continue").setContentText("$automation: ${app ?: "an app"} needs to verify it's you. It carries on in the background by itself afterwards.")
            .setPriority(androidx.core.app.NotificationCompat.PRIORITY_HIGH).setCategory(androidx.core.app.NotificationCompat.CATEGORY_STATUS).setOngoing(true).setOnlyAlertOnce(true).build())
    }
    fun clearBiometric(context: Context) = context.getSystemService(android.app.NotificationManager::class.java).cancel(HELP + 2)
    fun clearHelp(context: Context) = context.getSystemService(android.app.NotificationManager::class.java).cancel(HELP)
}

/** "Done" on the sign-in notification: hand control back to the agent. */
class AgentResumeReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: android.content.Intent) { HiddenScreen.paused.value = false }
}

class AgentStopReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: android.content.Intent) {
        HiddenScreen.active()?.let { dev.autom8.runtime.Scheduler.cancel(context, it.automationId) }
        HiddenScreen.paused.value = false
    }
}
