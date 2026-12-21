package dev.autom8.system

import android.content.Context
import android.content.Intent
import dev.autom8.autom8
import dev.autom8.data.Automation

/**
 * Things switched by hand at about the same time on most days (Do Not Disturb, the sound mode), noticed so an
 * automation can be suggested for them. Only the setting and the time are kept, on this phone, for four weeks;
 * changes Autom8 made itself are left out. No model is involved.
 */
object Habits {
    private const val DAY = 86_400_000L
    private const val KEY = "habits.log"
    @Volatile private var ownChange = 0L

    /** Autom8 is about to change one of these itself: not a habit. */
    fun ours() { ownChange = System.currentTimeMillis() }

    fun enabled(c: Context) = c.autom8.db.get("settings", "habits") != false

    /** Called with the system's broadcasts for Do Not Disturb and sound mode changes. */
    fun onBroadcast(c: Context, intent: Intent) {
        if (!enabled(c) || System.currentTimeMillis() - ownChange < 8000) return
        val what = when (intent.action) {
            android.app.NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED -> when (c.getSystemService(android.app.NotificationManager::class.java).currentInterruptionFilter) {
                android.app.NotificationManager.INTERRUPTION_FILTER_PRIORITY -> "dnd:priority"; android.app.NotificationManager.INTERRUPTION_FILTER_ALARMS -> "dnd:alarms"
                android.app.NotificationManager.INTERRUPTION_FILTER_NONE -> "dnd:silent"; else -> "dnd:off" }
            android.media.AudioManager.RINGER_MODE_CHANGED_ACTION -> when (intent.getIntExtra(android.media.AudioManager.EXTRA_RINGER_MODE, -1)) {
                android.media.AudioManager.RINGER_MODE_SILENT -> "ringer:silent"; android.media.AudioManager.RINGER_MODE_VIBRATE -> "ringer:vibrate"; android.media.AudioManager.RINGER_MODE_NORMAL -> "ringer:normal"; else -> return }
            else -> return
        }
        Thread { runCatching { record(c, what, System.currentTimeMillis()) } }.start()
    }

    @Synchronized fun record(c: Context, what: String, at: Long) {
        val now = System.currentTimeMillis()
        val log = entries(c).filter { now - it.second < 28 * DAY }.toMutableList()
        // Silent mode also switches Do Not Disturb on some phones: one change a few seconds apart is one change.
        if (log.lastOrNull()?.let { it.first == what && at - it.second < 60_000 } == true) return
        // Do Not Disturb also moves the ringer on many phones: a ringer change within seconds of it is part of it.
        val last = log.lastOrNull()
        if (last != null && kotlin.math.abs(at - last.second) < 5000) {
            if (what.startsWith("ringer:") && last.first.startsWith("dnd:")) return
            if (what.startsWith("dnd:") && last.first.startsWith("ringer:")) log.removeAt(log.lastIndex)
        }
        log += what to at
        c.autom8.db.set("engine", KEY, log.takeLast(800).map { mapOf("what" to it.first, "at" to it.second) })
    }

    fun entries(c: Context): List<Pair<String, Long>> = (c.autom8.db.get("engine", KEY) as? List<*>).orEmpty().mapNotNull { m ->
        val x = m as? Map<*, *> ?: return@mapNotNull null
        (x["what"] as? String ?: return@mapNotNull null) to ((x["at"] as? Number)?.toLong() ?: return@mapNotNull null)
    }

    /** A suggested automation: what it does, when, and the script. */
    data class Suggestion(val key: String, val text: String, val name: String, val time: String, val days: List<Int>, val source: String, val grants: Set<String>)

    private val LABEL = mapOf("dnd:priority" to "switch on Do Not Disturb", "dnd:alarms" to "switch Do Not Disturb to alarms only", "dnd:silent" to "switch on total silence", "dnd:off" to "switch off Do Not Disturb",
        "ringer:silent" to "put the phone on silent", "ringer:vibrate" to "put the phone on vibrate", "ringer:normal" to "turn the ringer back on")
    private val NAME = mapOf("dnd:priority" to "Do Not Disturb on", "dnd:alarms" to "Alarms only", "dnd:silent" to "Total silence", "dnd:off" to "Do Not Disturb off",
        "ringer:silent" to "Silent", "ringer:vibrate" to "Vibrate", "ringer:normal" to "Ringer on")
    private fun script(what: String) = when {
        what.startsWith("dnd:") -> "device.doNotDisturb({mode = \"${what.removePrefix("dnd:")}\"})\n"
        else -> "audio.setRinger(audio.Ringer.${what.removePrefix("ringer:").replaceFirstChar { it.uppercase() }})\n"
    }

    /**
     * Habits worth an automation: the same change on at least five different days in the last four weeks, within an
     * hour of the same time, that no automation already makes.
     */
    fun suggestions(c: Context, flows: List<Automation>, log: List<Pair<String, Long>> = entries(c), zone: java.util.TimeZone = java.util.TimeZone.getDefault()): List<Suggestion> {
        val out = ArrayList<Suggestion>()
        for ((what, times) in log.groupBy({ it.first }, { it.second })) {
            val label = LABEL[what] ?: continue
            val t = typical(times, zone) ?: continue
            val source = script(what)
            if (flows.any { it.source.contains(source.trim()) }) continue
            out += Suggestion("habit:$what:${t.time}", "You $label ${t.words} around ${t.time}. Do it automatically?", "${NAME[what]} at ${t.time}", t.time, t.days, source, setOf("deviceControl"))
        }
        return out
    }

    /** When something usually happens: a time (to 5 minutes), the days, and in words ("on weekdays", "most nights"). */
    data class Typical(val time: String, val days: List<Int>, val words: String, val count: Int)

    /** The usual time of [times], when at least [least] different days have one within the same hour; otherwise null. */
    fun typical(times: List<Long>, zone: java.util.TimeZone = java.util.TimeZone.getDefault(), least: Int = 5): Typical? {
        val cal = java.util.Calendar.getInstance(zone)
        val at = times.map { t -> cal.timeInMillis = t; Triple(cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE), (cal.get(java.util.Calendar.DAY_OF_WEEK) + 5) % 7 + 1, cal.get(java.util.Calendar.YEAR) * 400 + cal.get(java.util.Calendar.DAY_OF_YEAR)) }
        // The busiest hour-wide window (around midnight too), counting each day once.
        val best = (0 until 24 * 60 step 15).map { start -> start to at.filter { ((it.first - start + 1440) % 1440) < 60 }.distinctBy { it.third } }.maxByOrNull { it.second.size } ?: return null
        val hits = best.second
        if (hits.size < least) return null
        val minutes = hits.map { (it.first - best.first + 1440) % 1440 }.sorted().let { it[it.size / 2] } + best.first
        val rounded = ((minutes + 2) / 5 * 5) % 1440
        val weekdays = hits.count { it.second <= 5 }
        val days = when { weekdays >= hits.size * 0.85 -> listOf(1, 2, 3, 4, 5); hits.size - weekdays >= hits.size * 0.85 -> listOf(6, 7); else -> emptyList() }
        val words = when (days) { listOf(1, 2, 3, 4, 5) -> "on weekdays"; listOf(6, 7) -> "at weekends"; else -> if (rounded >= 18 * 60 || rounded < 4 * 60) "most nights" else "most days" }
        return Typical("%02d:%02d".format(rounded / 60, rounded % 60), days, words, hits.size)
    }

    /** Starts an automation that is run by hand at its usual time by itself instead. */
    fun schedule(c: Context, a: Automation, t: Typical): Automation {
        val app = c.autom8
        val next = a.copy(trigger = "time.daily", enabled = true)
        app.db.save(next)
        dev.autom8.runtime.TriggerOptions.set(c, a.id, mapOf("time" to t.time) + (if (t.days.isEmpty()) emptyMap() else mapOf("days" to t.days)))
        dev.autom8.runtime.Scheduler.configure(c, next); app.refreshRegistry()
        return next
    }

    /** Makes the suggested automation, switched on. */
    fun accept(c: Context, s: Suggestion): Automation {
        val app = c.autom8
        val a = Automation(name = s.name, source = s.source, trigger = "time.daily", grants = s.grants, enabled = true)
        app.db.save(a)
        dev.autom8.runtime.TriggerOptions.set(c, a.id, mapOf("time" to s.time) + (if (s.days.isEmpty()) emptyMap() else mapOf("days" to s.days)))
        app.db.set("settings", "description.${a.id}", "Suggested from what you did by hand: " + s.text.substringBefore(". Do it").removePrefix("You ").let { "you $it." })
        dev.autom8.runtime.Scheduler.configure(c, a); app.refreshRegistry()
        return a
    }
}
