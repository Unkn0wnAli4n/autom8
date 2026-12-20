package dev.autom8.runtime

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Looper
import dev.autom8.data.Json
import dev.autom8.autom8
import dev.autom8.data.UserAddons
import dev.autom8.system.Inbox
import java.io.File

/**
 * When something goes wrong outside a run's own error handling:
 *  - an error on a background thread is written down and that thread ends; the app keeps going
 *  - an error on the main thread is written down before Android closes the app
 * The next start explains interrupted runs with why Autom8 stopped (an error, swiped away, closed by Android to save
 * memory, updated), adds a note to the bell, and switches off an add-on or automation that took the app down twice in
 * half an hour (saying so, so it can be switched back on).
 */
object Crashes {
    private val working = ThreadLocal<String?>()
    private fun file(c: Context) = File(c.filesDir, "last_error.json")

    /** Runs [block] with [id] (an automation) named as what this thread is working for, so an error can be put down to it. */
    fun <T> working(id: String?, block: () -> T): T {
        val prev = working.get(); working.set(id)
        try { return block() } catch (e: Throwable) { if (id != null) synchronized(blamed) { blamed[e] = id }; throw e } finally { working.set(prev) }
    }
    /** Errors that left a [working] block, with what it was working for (the block has ended by the time they're handled). */
    private val blamed = java.util.WeakHashMap<Throwable, String>()

    fun install(c: Context) {
        val app = c.applicationContext
        val fallback = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            val main = t === Looper.getMainLooper().thread
            runCatching { record(app, t, e, main) }.onFailure { android.util.Log.e("Autom8", "Couldn't write the error down", it) }
            if (main) fallback?.uncaughtException(t, e)
            else android.util.Log.e("Autom8", "Error on ${t.name}, the app keeps running", e)
        }
    }

    private fun suspects(c: Context, t: Thread, e: Throwable): List<String> {
        synchronized(blamed) { blamed[e] }?.let { return listOf(it) }
        working.get()?.let { return listOf(it) }
        if (t !== Looper.getMainLooper().thread) return emptyList()
        return (dev.autom8.system.Overlay.showing() + RuntimeControl.active.keys).distinct()
    }

    /** The add-on an automation belongs to, or the automation; with its name. */
    private fun owner(c: Context, id: String): Pair<String, String>? = runCatching {
        val db = c.autom8.db
        UserAddons.owner(db, id)?.let { a -> UserAddons.get(db, a)?.let { return@runCatching a to it.name } }
        db.automation(id)?.let { id to it.name }
    }.getOrNull()

    private fun record(c: Context, t: Thread, e: Throwable, fatal: Boolean) {
        val root = generateSequence(e) { it.cause }.last()
        // In words for the notes (the message), and in full for the run's log (kind of error and where).
        val what = root.message?.take(300)?.takeIf { it.isNotBlank() } ?: "an unexpected ${root.javaClass.simpleName}"
        val detail = root.javaClass.name + (root.message?.let { ": " + it.take(300) } ?: "")
        val frames = root.stackTrace.take(14).joinToString("\n") { "  at $it" }
        val sure = synchronized(blamed) { blamed[e] } != null || working.get() != null
        val who = suspects(c, t, e).mapNotNull { owner(c, it) }.distinctBy { it.first }
        val m = mapOf("at" to System.currentTimeMillis(), "thread" to t.name, "error" to what, "frames" to frames, "detail" to detail, "who" to who.map { it.first }, "names" to who.map { it.second }, "fatal" to fatal, "sure" to sure)
        file(c).writeText(Json.encode(m))
        if (!fatal) runCatching { explain(c, m, interrupted = 0) ; file(c).delete() }
    }

    /** The technical side of the last error (kind, message, where), for the log of runs it cut short; null when there was none. */
    var lastDetail: String? = null; private set

    /** At start: why the last run of the app ended, written onto runs it cut short. Call before Database.recover. */
    fun onStart(c: Context): String {
        val db = c.autom8.db
        val saved = runCatching { Json.decode(file(c).readText()) as? Map<*, *> }.getOrNull()
        runCatching { file(c).delete() }
        val running = runCatching { db.readableDatabase.rawQuery("SELECT COUNT(*) FROM runs WHERE state='running'", null).use { q -> if (q.moveToFirst()) q.getInt(0) else 0 } }.getOrDefault(0)
        if (saved != null && saved["fatal"] == true) {
            lastDetail = "${saved["detail"] ?: saved["error"]}\n${saved["frames"] ?: ""}".trim()
            runCatching { explain(c, saved, running) }.onFailure { android.util.Log.e("Autom8", "Couldn't explain the last error", it) }; return because(saved) }
        val exit = lastExit(c) ?: return "Autom8 was closed before it finished."
        if (Reliability.selfClosed(c, exit.timestamp)) return "Autom8 restarted to apply a change."
        val reason = when (exit.reason) {
            ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE -> "Autom8 stopped because of an error."
            ApplicationExitInfo.REASON_ANR -> "Autom8 stopped responding and Android closed it."
            ApplicationExitInfo.REASON_LOW_MEMORY -> "Android closed Autom8 to free up memory."
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "Android closed Autom8 for using too much of the phone."
            ApplicationExitInfo.REASON_PACKAGE_UPDATED -> "Autom8 was updated."
            ApplicationExitInfo.REASON_USER_REQUESTED, ApplicationExitInfo.REASON_USER_STOPPED -> "Autom8 was stopped from the phone's settings or recent apps."
            ApplicationExitInfo.REASON_SIGNALED -> "Autom8 was closed: swiped away in recent apps, or stopped by the phone to save battery or memory."
            else -> "Autom8 was closed before it finished."
        }
        if (exit.reason in setOf(ApplicationExitInfo.REASON_SIGNALED, ApplicationExitInfo.REASON_LOW_MEMORY, ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE))
            runCatching { Reliability.afterClosure(c) }
        if (exit.reason == ApplicationExitInfo.REASON_ANR || exit.reason == ApplicationExitInfo.REASON_CRASH || exit.reason == ApplicationExitInfo.REASON_CRASH_NATIVE)
            Inbox.add(c, "exit:${exit.timestamp}", "problem", "Autom8 stopped unexpectedly", "$reason ${java.text.SimpleDateFormat("EEE HH:mm", java.util.Locale.getDefault()).format(java.util.Date(exit.timestamp))}." +
                if (running > 0) " $running run${if (running == 1) " was" else "s were"} cut short." else "", "activity")
        return reason
    }

    private fun lastExit(c: Context): ApplicationExitInfo? {
        if (Build.VERSION.SDK_INT < 30) return null
        val e = runCatching { c.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(c.packageName, 0, 4) }.getOrNull()
            ?.firstOrNull { it.processName == c.packageName } ?: return null
        // Only an exit this start hasn't explained already.
        val seen = (c.autom8.db.get("engine", "lastExitSeen") as? Number)?.toLong() ?: 0L
        if (e.timestamp <= seen) return null
        c.autom8.db.set("engine", "lastExitSeen", e.timestamp)
        return e
    }

    private fun because(m: Map<*, *>): String {
        val names = (m["names"] as? List<*>).orEmpty().map { it.toString() }
        return "Autom8 stopped because of an error" + (if (names.isNotEmpty()) " while ${names.joinToString(" and ")} ${if (names.size == 1) "was" else "were"} running" else "") + ": ${m["error"].toString().trimEnd().let { if (it.endsWith('.') || it.endsWith('!') || it.endsWith('?')) it else "$it." }}"
    }

    /** A note in the bell, the details on the blamed item's run log, and switching it off after a second time in 30 minutes. */
    private fun explain(c: Context, m: Map<*, *>, interrupted: Int) {
        val db = c.autom8.db
        val at = (m["at"] as? Number)?.toLong() ?: System.currentTimeMillis()
        val who = (m["who"] as? List<*>).orEmpty().map { it.toString() }
        val names = (m["names"] as? List<*>).orEmpty().map { it.toString() }
        val fatal = m["fatal"] == true
        val time = java.text.SimpleDateFormat("EEE HH:mm", java.util.Locale.getDefault()).format(java.util.Date(at))
        Inbox.add(c, "error:$at", "problem", if (fatal) "Autom8 stopped unexpectedly" else "${names.firstOrNull() ?: "Part of Autom8"} ran into an error",
            (if (fatal) "At $time" else "At $time, it was stopped and the rest of Autom8 kept going") + (if (names.isNotEmpty() && fatal) ", while ${names.joinToString(" and ")} ${if (names.size == 1) "was" else "were"} running" else "") +
                ".\n${m["error"]}" + if (interrupted > 0) "\n$interrupted run${if (interrupted == 1) " was" else "s were"} cut short." else "", "activity")
        // Only an error traced to one automation or add-on counts against it; being on screen at the time isn't enough.
        if (m["sure"] != true) return
        val id = who.singleOrNull() ?: return
        val key = "crashes.$id"
        val times = ((db.get("engine", key) as? List<*>).orEmpty().mapNotNull { (it as? Number)?.toLong() } + at).filter { at - it < 30 * 60_000L }
        db.set("engine", key, times)
        if (times.size < 2) return
        db.removeValue("engine", key)
        val addon = UserAddons.get(db, id)
        if (addon != null) {
            runCatching { UserAddons.setOn(c, addon, false) { emptySet() } }
            Inbox.add(c, "off:$id:$at", "problem", "${addon.name} was switched off", "It caused errors twice in half an hour, so it was switched off to keep Autom8 running. You can switch it back on in Add-ons; check for an update first.\n${m["error"]}", "addons")
        } else db.automation(id)?.let { a ->
            db.save(a.copy(enabled = false)); runCatching { Scheduler.cancel(c, a.id) }
            Inbox.add(c, "off:$id:$at", "problem", "${a.name} was switched off", "It caused errors twice in half an hour, so it was switched off to keep Autom8 running. Switch it back on when it's fixed.\n${m["error"]}", "automation:${a.id}")
        }
    }
}
