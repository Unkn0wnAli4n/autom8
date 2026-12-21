package dev.autom8.system

import android.content.Context
import dev.autom8.autom8
import dev.autom8.data.Automation

/**
 * "By the way": small things worth knowing right now that nobody asked about. An automation that's on but hasn't run for
 * weeks, one you keep running by hand at the same hour, one that nearly ran out of time, AI spend that has jumped, a
 * phone battery that won't last the night, what's next on your day, and whatever your own automations add with btw.add("…").
 *
 * They're worked out from what the phone already knows (no model is asked) and shown on the Automations screen, where
 * each can be opened or waved away. Nothing here interrupts: it's what you'd be told if you happened to ask.
 */
object Btw {
    /** [open]: an automation's id, "settings", "insights", or null. [weight]: higher is more worth saying now. */
    data class Item(val id: String, val text: String, val kind: String, val open: String? = null, val weight: Int = 0, val from: String? = null,
        /** An automation (its id) that one tap can run again from here. */ val run: String? = null,
        /** For an automation run by hand at the same time: when it could start by itself (one tap sets it). */ val schedule: Habits.Typical? = null,
        /** A new automation for something done by hand at the same time (one tap makes it). */ val suggestion: Habits.Suggestion? = null)

    private const val DAY = 86_400_000L
    private fun db(c: Context) = c.autom8.db
    @Suppress("UNCHECKED_CAST") private fun map(c: Context, key: String): Map<String, Any?> = (db(c).get("engine", key) as? Map<String, Any?>).orEmpty()

    // ------------------------------------------------------------ The situation, for scripts

    /**
     * context.now(): the situation at this moment in one table, so a script can decide what's fitting without asking a
     * dozen things: the time of day, the phone, what's connected, where you are (a saved place, if a recent position is
     * known), and what's next. Everything comes from what's already known: nothing is
     * switched on to answer it.
     */
    fun situation(c: Context): Map<String, Any?> {
        val t = java.time.LocalDateTime.now(); val now = System.currentTimeMillis()
        val st = runCatching { PhoneFeatures.state(c) }.getOrDefault(emptyMap())
        val next = runCatching { NextUp.find(c) }.getOrNull()
        val place = runCatching { dev.autom8.runtime.TriggerOptions.lastFix(c)?.takeIf { it.ageMs < 30 * 60_000 }?.let { dev.autom8.runtime.Places.at(c, it.lat, it.lon)?.name } }.getOrNull()
        return mapOf(
            "partOfDay" to when (t.hour) { in 5..11 -> "morning"; in 12..16 -> "afternoon"; in 17..21 -> "evening"; else -> "night" },
            "hour" to t.hour, "minute" to t.minute, "weekday" to t.dayOfWeek.name.lowercase().replaceFirstChar { it.uppercase() }, "weekend" to (t.dayOfWeek.value >= 6),
            "screenOn" to st["screenOn"], "locked" to st["locked"], "battery" to st["battery"], "charging" to st["charging"], "powerSave" to st["powerSave"],
            "headphones" to st["headphones"], "musicPlaying" to st["musicPlaying"], "doNotDisturb" to st["doNotDisturb"], "wifiName" to st["wifiName"],
            "place" to place,
            "next" to next?.let { mapOf("what" to it.what, "time" to it.time, "minutes" to ((it.at - now) / 60_000).coerceAtLeast(0)) },
            "btw" to runCatching { now(c).firstOrNull()?.text }.getOrNull())
    }

    // ------------------------------------------------------------ Added by automations

    /** From a script: btw.add("The boiler is due a service", {key = "boiler", hours = 48, open = true}). The same key replaces what was there. */
    fun add(c: Context, text: String, key: String?, hours: Double?, from: Automation?, open: Boolean): Map<String, Any?> {
        val t = text.trim().take(240); require(t.isNotEmpty()) { "btw.add needs some text" }
        val id = "own:" + (key?.trim()?.take(60)?.ifBlank { null } ?: t.lowercase().filter { it.isLetterOrDigit() }.take(40))
        val now = System.currentTimeMillis()
        val all = stored(c).filter { it["id"] != id && ((it["until"] as? Number)?.toLong() ?: 0) > now } +
            mapOf("id" to id, "text" to t, "from" to from?.name, "open" to (if (open) from?.id else null), "at" to now, "until" to now + ((hours ?: 24.0).coerceIn(0.1, 24.0 * 30) * 3_600_000).toLong())
        db(c).set("engine", "btw.items", all.takeLast(20))
        // Something new under the same key is said again even if the old one was waved away.
        db(c).set("engine", "btw.dismissed", map(c, "btw.dismissed") - id); db(c).set("engine", "btw.said", map(c, "btw.said") - id)
        return mapOf("id" to id.removePrefix("own:"), "added" to true)
    }
    fun remove(c: Context, key: String): Map<String, Any?> {
        val id = "own:" + key.trim(); val all = stored(c); val left = all.filter { it["id"] != id }
        db(c).set("engine", "btw.items", left); return mapOf("removed" to (left.size < all.size))
    }
    @Suppress("UNCHECKED_CAST") private fun stored(c: Context): List<Map<String, Any?>> = (db(c).get("engine", "btw.items") as? List<*>).orEmpty().mapNotNull { it as? Map<String, Any?> }

    // ------------------------------------------------------------ Waving one away

    /** Not shown or said again for a week (or until it changes: most ids carry the fact they're about). */
    fun dismiss(c: Context, id: String) {
        val now = System.currentTimeMillis()
        db(c).set("engine", "btw.dismissed", (map(c, "btw.dismissed").filterValues { ((it as? Number)?.toLong() ?: 0) > now } + (id to now + 7 * DAY)))
        if (id.startsWith("own:")) db(c).set("engine", "btw.items", stored(c).filter { it["id"] != id })
    }

    // ------------------------------------------------------------ What there is to say

    /** Everything worth a mention at this moment, most worth saying first. Reads the database: call off the main thread. */
    fun now(c: Context): List<Item> {
        val now = System.currentTimeMillis(); val out = ArrayList<Item>()
        val app = c.autom8; val flows = runCatching { app.db.automations() }.getOrDefault(emptyList()).filter { !dev.autom8.runtime.Modules.isModule(it) }
        // What an add-on runs for itself is the add-on working, not something done by hand.
        val addons = runCatching { dev.autom8.data.UserAddons.hidden(app.db) }.getOrDefault(emptySet())
        val date = java.text.SimpleDateFormat("d MMM", java.util.Locale.getDefault())

        // Your own automations' asides.
        stored(c).filter { ((it["until"] as? Number)?.toLong() ?: 0) > now }.forEach { m ->
            out += Item(m["id"].toString(), m["text"].toString(), "own", m["open"] as? String, 60, m["from"] as? String) }

        // What each automation has been doing: one pass over the last five weeks of runs.
        class Seen(var last: Long = 0, var lastState: String = "", var lastTook: Long = 0, val hours: ArrayList<Int> = ArrayList(), var week: Int = 0, var lately: Int = 0, val errors: ArrayList<String> = ArrayList())
        val seen = HashMap<String, Seen>()
        runCatching {
            app.db.readableDatabase.rawQuery("SELECT automation_id,state,started,ended,error,(SELECT COUNT(*) FROM logs WHERE run_id=runs.id AND message LIKE 'Started by %') FROM runs WHERE started>? ORDER BY started DESC", arrayOf((now - 35 * DAY).toString())).use { q ->
                val cal = java.util.Calendar.getInstance()
                while (q.moveToNext()) {
                    val s = seen.getOrPut(q.getString(0)) { Seen() }; val started = q.getLong(2)
                    if (s.last == 0L) { s.last = started; s.lastState = q.getString(1); s.lastTook = (q.getLong(3) - started).coerceAtLeast(0) }
                    // The last three days: how many runs, and what stopped the ones that didn't finish (being cancelled by hand isn't a fault).
                    if (now - started < 3 * DAY && q.getString(1) != "running") { s.lately++; if (q.getString(1) in setOf("failed", "interrupted")) s.errors += plain(q.getString(4)) }
                    if (now - started < 7 * DAY && q.getInt(5) == 0) { s.week++; cal.timeInMillis = started; s.hours += cal.get(java.util.Calendar.HOUR_OF_DAY) }
                }
            }
        }
        // When each automation was run by hand, over four weeks.
        val byHand = HashMap<String, MutableList<Long>>()
        runCatching {
            app.db.readableDatabase.rawQuery("SELECT automation_id,started FROM runs WHERE started>? AND NOT EXISTS (SELECT 1 FROM logs WHERE run_id=runs.id AND message LIKE 'Started by %')", arrayOf((now - 28 * DAY).toString())).use { q ->
                while (q.moveToNext()) byHand.getOrPut(q.getString(0)) { ArrayList() } += q.getLong(1) }
        }
        val everRan = runCatching { app.db.readableDatabase.rawQuery("SELECT automation_id,MAX(started) FROM runs GROUP BY automation_id", null).use { q -> buildMap { while (q.moveToNext()) put(q.getString(0), q.getLong(1)) } } }.getOrDefault(emptyMap())
        for (a in flows) {
            val s = seen[a.id]; val last = everRan[a.id] ?: 0L
            // Not finishing a lot lately: how often, and the usual reason. Or just the last run, if that's all it is.
            if (s != null && s.lately >= 4 && s.errors.size * 10 >= s.lately * 3) {
                val (why, n) = s.errors.groupingBy { it }.eachCount().maxByOrNull { it.value }!!.toPair()
                out += Item("struggling:${a.id}:${s.errors.size / 3}", "“${a.name}” didn't finish ${s.errors.size} of its last ${s.lately} runs" + (if (why.isNotBlank()) ", mostly: $why" + (if (n < s.errors.size) " ($n times)" else "") else "") + ".", "failed", a.id, 55)
            } else if (s != null && s.lastState in setOf("failed", "interrupted") && now - s.last < DAY)
                out += Item("failed:${a.id}:${s.last}", "“${a.name}” didn't finish at ${java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(s.last))}" + (s.errors.firstOrNull()?.takeIf { it.isNotBlank() }?.let { ": $it" } ?: "") + ".", "failed", a.id, 50, run = a.id)
            // On, waiting for something, and nothing has set it off for a month.
            if (a.id !in addons && a.enabled && a.trigger != "manual" && now - a.updated > 30 * DAY && last > 0 && now - last > 30 * DAY)
                out += Item("stale:${a.id}:${last / DAY}", "“${a.name}” is on but hasn't run since ${date.format(java.util.Date(last))}. Still needed?", "stale", a.id, 20)
            // Run by hand again and again at the same time of day: it could start itself then.
            if (a.id !in addons && a.trigger == "manual" && s != null && s.week >= 3) byHand[a.id]?.let { times -> Habits.typical(times, least = 4) }?.let { t ->
                out += Item("byhand:${a.id}:${t.time}", "You run “${a.name}” by hand ${t.words} around ${t.time}. It could start itself then.", "habit", a.id, 40, schedule = t) }
            // The last run came close to the time it's allowed.
            if (s != null && s.lastState == "succeeded" && a.timeoutSeconds >= 20 && s.lastTook > a.timeoutSeconds * 800L && now - s.last < 3 * DAY)
                out += Item("slow:${a.id}:${s.last / DAY}", "“${a.name}” took ${s.lastTook / 1000} s of the ${a.timeoutSeconds} s it's allowed. One slow day and it gets cut off.", "slow", a.id, 35)
        }
        // Switched by hand at about the same time on most days: an automation could do it.
        runCatching { Habits.suggestions(c, flows).forEach { out += Item(it.key, it.text, "habit", null, 42, suggestion = it) } }

        // Off for a long time, and several of them: tidy up?
        flows.filter { it.id !in addons && !it.enabled && now - it.updated > 60 * DAY && (everRan[it.id] ?: 0L) < now - 60 * DAY }.takeIf { it.size >= 3 }?.let { old ->
            out += Item("unused:${old.size}", "${old.size} automations have been off and untouched for two months (${old.take(2).joinToString { it.name }}…).", "tidy", null, 5) }

        // AI spend this week against the week before.
        runCatching {
            val week = dev.autom8.ai.Spend.owners(c, 7).sumOf { it.second.usd }; val before = dev.autom8.ai.Spend.owners(c, 14).sumOf { it.second.usd } - week
            if (week >= 2.0 && before > 0.2 && week > before * 1.6)
                out += Item("spend:${java.time.LocalDate.now().get(java.time.temporal.IsoFields.WEEK_OF_WEEK_BASED_YEAR)}", "AI spend is up: ${dev.autom8.ai.Spend.usd(week)} this week, ${dev.autom8.ai.Spend.usd(before)} the week before.", "spend", "insights", 30)
        }

        // A newer Autom8 that hasn't gone in by itself (updates switched to manual, or waiting for a yes).
        runCatching { Updater.state(c).latest?.let { out += Item("update:${it.version}", "Autom8 ${it.version} is available (you have ${dev.autom8.BuildConfig.VERSION_NAME}).", "update", "settings", 25) } }

        // What's about to happen, and what won't last.
        runCatching { NextUp.find(c)?.takeIf { it.at - now in 0..90 * 60_000L }?.let { n -> val mins = (n.at - now) / 60_000
            out += Item("next:${n.at / 60_000}", "${n.what} at ${n.time}, in ${if (mins < 1) "under a minute" else "$mins min"}.", "next", null, 80) } }
        runCatching { val st = PhoneFeatures.state(c); val pct = (st["battery"] as? Number)?.toInt()
            if (pct != null && pct < 25 && st["charging"] != true && java.time.LocalTime.now().hour >= 20)
                out += Item("low:phone:" + java.time.LocalDate.now(), "The phone is at $pct% and not charging.", "battery", null, 70) }

        val gone = map(c, "btw.dismissed").filterValues { ((it as? Number)?.toLong() ?: 0) > now }.keys
        return out.filter { it.id !in gone }.distinctBy { it.id }.sortedByDescending { it.weight }
    }

    /** An error as a person would put it: no file and line, no stack, one short sentence. */
    private fun plain(e: String): String = e.lineSequence().firstOrNull().orEmpty().replace(Regex("^(\\[string \"[^\"]*\"\\]|[\\w.]+):\\d+:\\s*"), "").replace(Regex("^Line \\d+:\\s*"), "")
        .let { when { it.startsWith("Execution timeout") -> "it ran out of time"; it.startsWith("Process ended") -> "the app was restarted while it ran"; else -> it.trim().trimEnd('.').let { t -> if (t.startsWith("Autom8")) t else t.replaceFirstChar { c -> c.lowercase() } }.removeSuffix(" The run was not repeated by itself").let { t -> if (t.length <= 110) t else t.take(110).substringBeforeLast(' ') + "…" } } }
}

/** What's next on your day: the next alarm or calendar event, whichever is sooner. */
object NextUp {
    data class Next(val at: Long, val time: String, val what: String)
    fun find(c: Context): Next? {
        val now = System.currentTimeMillis(); val fmt = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
        val alarm = runCatching { c.getSystemService(android.app.AlarmManager::class.java).nextAlarmClock?.triggerTime }.getOrNull()?.takeIf { it - now < 20 * 3_600_000L }?.let { Next(it, fmt.format(java.util.Date(it)), "Alarm") }
        val event = runCatching { CalendarAccess.events(c, now, now + 18 * 3_600_000L, null, 6) }.getOrNull()?.filter { it["allDay"] != true }?.minByOrNull { (it["start"] as Number).toLong() }
            ?.let { e -> val t = (e["start"] as Number).toLong(); Next(t, fmt.format(java.util.Date(t)), e["title"].toString().take(24)) }
        return listOfNotNull(alarm, event).minByOrNull { it.at }
    }
}
