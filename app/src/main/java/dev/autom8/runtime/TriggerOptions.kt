package dev.autom8.runtime

import android.content.Context
import dev.autom8.autom8
import dev.autom8.data.Automation
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Per-automation trigger settings (stored as settings → trigger.<id>), and the filters that decide whether an event matches.
 * Keys by trigger:
 *   interval: every (number), unit ("minutes" | "hours" | "days")
 *   time.daily: time ("HH:MM"), days (list of 1=Mon … 7=Sun; empty = every day)
 *   calendar.before: minutes, match (text in the title; empty = any)    calendar.start: match
 *   sun.rise / sun.set: offset (minutes, may be negative)
 *   location.enter / location.exit: lat, lon, radius (metres), place (name)
 *   bluetooth.* : device (name contains; empty = any)    wifi.*: ssid (empty = any)
 *   screen.text: text, app (package, optional)    nfc.tag: tag (name; empty = any)    app.closed: app (package)
 *   webhook: topic (ntfy.sh topic)
 *   notification.received / notification.words: app (package or name), words (comma separated), ongoing (include ongoing ones)
 *   app.used: app, minutes    screentime.limit: minutes, app    steps.goal: steps    car.parked: device
 *   gesture.drawn: gesture (name)    qr.scanned / clipboard.changed: contains    fingerprint.swipe: direction
 *   automation.finished: automation (id), name (its name when picked), when ("success" | "failure" | "either"); see Chains
 */
object TriggerOptions {
    fun get(context: Context, id: String): Map<String, Any?> = (context.autom8.db.get("settings", "trigger.$id") as? Map<*, *>)?.entries?.associate { it.key.toString() to it.value } ?: emptyMap()
    fun set(context: Context, id: String, options: Map<String, Any?>) = context.autom8.db.set("settings", "trigger.$id", options.ifEmpty { null })

    fun num(o: Map<String, Any?>, k: String, d: Double) = (o[k] as? Number)?.toDouble() ?: o[k]?.toString()?.toDoubleOrNull() ?: d
    fun text(o: Map<String, Any?>, k: String) = o[k]?.toString()?.trim().orEmpty()

    /** Interval in milliseconds for the "every X" trigger (at least 1 minute). */
    fun intervalMs(o: Map<String, Any?>): Long {
        val every = num(o, "every", 15.0).coerceAtLeast(1.0)
        val unit = when (text(o, "unit")) { "hours" -> 3_600_000L; "days" -> 86_400_000L; else -> 60_000L }
        return (every * unit).toLong().coerceAtLeast(60_000L)
    }

    /** Short description shown under the trigger, e.g. "Every 2 hours". */
    fun summary(trigger: String, o: Map<String, Any?>): String? = when (trigger) {
        "interval" -> "Every ${num(o, "every", 15.0).let { if (it % 1.0 == 0.0) it.toLong().toString() else it.toString() }} ${text(o, "unit").ifEmpty { "minutes" }}"
        "time.daily" -> "At ${text(o, "time").ifEmpty { "08:00" }}" + daysText(o)
        "calendar.before" -> "${num(o, "minutes", 30.0).toInt()} min before " + (text(o, "match").ifEmpty { null }?.let { "“$it” events" } ?: "any event")
        "calendar.start" -> "When " + (text(o, "match").ifEmpty { null }?.let { "“$it” events" } ?: "any event") + " start"
        "sun.rise", "sun.set" -> num(o, "offset", 0.0).toInt().let { if (it == 0) null else (if (it > 0) "$it min after" else "${-it} min before") }
        "location.enter", "location.exit" -> text(o, "place").ifEmpty { if (o["lat"] != null) "a place" else "No place set" } + " · ${num(o, "radius", 150.0).toInt()} m"
        "bluetooth.connected", "bluetooth.disconnected" -> text(o, "device").ifEmpty { "Any device" }
        "bluetooth.battery" -> text(o, "device").ifEmpty { "Any device" } + (text(o, "below").ifEmpty { null }?.let { " · below $it%" } ?: "")
        "wifi.connected", "wifi.disconnected" -> text(o, "ssid").ifEmpty { "Any Wi-Fi" }
        "screen.text" -> text(o, "text").ifEmpty { null }?.let { "“$it”" } ?: "No text set"
        "nfc.tag" -> text(o, "tag").ifEmpty { "Any Autom8 tag" }
        "webhook" -> text(o, "topic").ifEmpty { null }?.let { "ntfy.sh/$it" }
        "android.broadcast" -> text(o, "action").ifEmpty { "Choose a broadcast" }.split(',').joinToString(", ") { it.trim().substringAfterLast('.') }
        "setting.changed" -> text(o, "name").ifEmpty { "Choose a setting" } + (text(o, "value").ifEmpty { null }?.let { " → $it" } ?: "")
        "content.changed" -> text(o, "uri").ifEmpty { "Choose what to watch" }
        "notification.received" -> listOfNotNull(text(o, "app").ifEmpty { null }, text(o, "words").ifEmpty { null }?.let { "“$it”" }).joinToString(" · ").ifEmpty { null }
        "notification.words" -> (text(o, "words").ifEmpty { null }?.let { "“$it”" } ?: "No words set") + (text(o, "app").ifEmpty { null }?.let { " · $it" } ?: "")
        "app.used" -> "${text(o, "app").ifEmpty { "No app set" }} for ${num(o, "minutes", 20.0).toInt()} min"
        "screentime.limit" -> "${num(o, "minutes", 120.0).toInt()} min a day" + (text(o, "app").ifEmpty { null }?.let { " in $it" } ?: " on the phone")
        "steps.goal" -> "${num(o, "steps", 8000.0).toInt()} steps"
        "watch.steps" -> "${num(o, "steps", 8000.0).toInt()} steps on the watch"
        "watch.battery" -> "Below ${num(o, "below", 20.0).toInt()}%"
        "watch.button" -> text(o, "button").ifEmpty { null }?.let { "“$it”" } ?: "No button name set"
        "watch.heartRate" -> listOfNotNull(num(o, "above", 0.0).toInt().takeIf { it > 0 }?.let { "above $it" }, num(o, "below", 0.0).toInt().takeIf { it > 0 }?.let { "below $it" }).joinToString(" or ").ifEmpty { null }?.let { "$it bpm" } ?: "No limit set"
        "car.parked" -> text(o, "device").ifEmpty { "No car Bluetooth set" }
        "gesture.drawn" -> text(o, "gesture").ifEmpty { "Any saved gesture" }
        "qr.scanned", "clipboard.changed" -> text(o, "contains").ifEmpty { null }?.let { "Containing “$it”" }
        "fingerprint.swipe" -> text(o, "direction").ifEmpty { "Any direction" }
        "custom" -> text(o, "name").ifEmpty { null }?.let { "“$it”" + if (o["external"] == true) " · other apps allowed" else "" } ?: "No name set"
        Chains.TRIGGER -> if (text(o, "automation").isEmpty()) "No automation picked" else "Runs after ${text(o, "name").ifEmpty { "another automation" }}" + when (text(o, "when")) { "failure" -> " fails"; "either" -> " finishes"; else -> " succeeds" }
        else -> null
    }
    /** [summary] with names looked up now (an automation that was renamed after it was picked). */
    fun summaryFor(context: Context, trigger: String, optionsId: String): String? {
        val o = get(context, optionsId)
        if (trigger != Chains.TRIGGER) return summary(trigger, o)
        val source = text(o, "automation").ifEmpty { null }?.let { context.autom8.db.automation(it) }
        return summary(trigger, if (source != null) o + ("name" to source.name) else if (text(o, "automation").isNotEmpty()) o + ("name" to "a deleted automation") else o)
    }
    private fun daysText(o: Map<String, Any?>): String {
        val d = days(o); if (d.isEmpty() || d.size == 7) return ""
        val names = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
        return " · " + d.sorted().joinToString(" ") { names[it - 1] }
    }
    fun days(o: Map<String, Any?>): Set<Int> = ((o["days"] as? Map<*, *>)?.values ?: (o["days"] as? List<*>) ?: emptyList<Any>()).mapNotNull { (it as? Number)?.toInt() }.filter { it in 1..7 }.toSet()

    /** Whether an event of [type] with [payload] should start [a], given its options. */
    fun matches(context: Context, a: Automation, type: String, payload: Map<String, Any?>): Boolean {
        val o = get(context, a.optionsId)
        fun contains(field: String, key: String) = text(o, key).isEmpty() || payload[field]?.toString()?.contains(text(o, key), true) == true
        return when (type) {
            "bluetooth.connected", "bluetooth.disconnected" -> contains("device", "device")
            // With "below": once when it drops to that level or under (not again on every report while it stays there).
            "bluetooth.battery" -> contains("device", "device") && text(o, "below").toIntOrNull().let { below ->
                below == null || ((payload["percent"] as? Number)?.toInt() ?: 101) <= below && ((payload["before"] as? Number)?.toInt() ?: 101) > below }
            "wifi.connected", "wifi.disconnected" -> contains("ssid", "ssid")
            "nfc.tag" -> text(o, "tag").isEmpty() || payload["tag"]?.toString().equals(text(o, "tag"), true)
            "app.closed", "app.foreground" -> text(o, "app").isEmpty() || payload["package"] == text(o, "app")
            // Notifications: optionally only one app's (package, or part of its name) and only ones with certain words.
            "notification.received", "notification.words" -> {
                val app = text(o, "app")
                val words = text(o, "words").split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }
                val body = (payload["title"].toString() + " " + payload["text"]).lowercase()
                (app.isEmpty() || payload["package"] == app || payload["appName"]?.toString()?.contains(app, true) == true) &&
                    (if (type == "notification.words") words.isNotEmpty() && words.any { it in body } else words.isEmpty() || words.any { it in body }) &&
                    (o["ongoing"] == true || payload["ongoing"] != true)
            }
            "notification.removed", "media.changed" -> text(o, "app").let { app -> app.isEmpty() || payload["package"] == app || payload["appName"]?.toString()?.contains(app, true) == true }
            "gesture.drawn" -> text(o, "gesture").isEmpty() || payload["gesture"]?.toString().equals(text(o, "gesture"), true)
            "qr.scanned", "clipboard.changed" -> text(o, "contains").isEmpty() || payload["text"]?.toString()?.contains(text(o, "contains"), true) == true
            "fingerprint.swipe" -> text(o, "direction").isEmpty() || payload["direction"] == text(o, "direction")
            "car.parked" -> text(o, "device").isEmpty() || payload["device"]?.toString()?.contains(text(o, "device"), true) == true
            "watch.button" -> text(o, "button").isNotEmpty() && payload["button"]?.toString().equals(text(o, "button"), true)
            // These are dispatched per automation by the engine (it already checked the options).
            "interval", "time.daily", "calendar.before", "calendar.start", "sun.rise", "sun.set", "location.enter", "location.exit", "screen.text", "webhook", "android.broadcast", "setting.changed", "content.changed", "app.used", "screentime.limit", "steps.goal", "watch.battery", "watch.heartRate", "watch.steps" -> (payload["slot"] ?: payload["automation"]) == a.optionsId
            // triggers.fire / the FIRE broadcast: the name must match; other apps only reach triggers that allow them.
            "custom" -> payload["name"]?.toString().equals(text(o, "name"), true) && (payload["external"] != true || o["external"] == true)
            // Never after itself; only after the one it follows, and only for the outcome it asked for.
            Chains.TRIGGER -> payload["id"] != a.id && text(o, "automation").isNotEmpty() && payload["id"] == text(o, "automation") &&
                Chains.wanted(text(o, "when"), if (payload["succeeded"] == true) "succeeded" else "failed")
            else -> true
        }
    }

    // ------------------------------------------------------------ Time-based triggers (checked by the engine clock)

    /** Fires time-based triggers that are due. Called by the engine about once a minute (and by a wake-up alarm). */
    fun tick(context: Context) {
        val db = context.autom8.db
        val now = System.currentTimeMillis()
        val autos = TriggerSlots.all(context).filter { it.enabled }
        for (a in autos) {
            val o = get(context, a.optionsId)
            val stateKey = "trigger.${a.optionsId}"
            fun last() = (db.get("trigger_state", stateKey) as? Number)?.toLong() ?: 0L
            fun mark(v: Long = now) = db.set("trigger_state", stateKey, v)
            when (a.trigger) {
                "interval" -> {
                    val every = intervalMs(o)
                    if (last() == 0L) mark() // the first run is one interval after turning it on
                    else if (now - last() >= every - 20_000) { mark(); fire(context, a, "interval", mapOf("every" to every / 60_000.0)) }
                }
                "time.daily" -> {
                    val t = text(o, "time").ifEmpty { "08:00" }.split(":").let { (it.getOrNull(0)?.toIntOrNull() ?: 8) to (it.getOrNull(1)?.toIntOrNull() ?: 0) }
                    val today = LocalDate.now(); val dow = today.dayOfWeek.value
                    val due = today.atTime(t.first, t.second).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                    val days = days(o)
                    if ((days.isEmpty() || dow in days) && now >= due && now - due < 3 * 3_600_000L && last() < due) { mark(); fire(context, a, "time.daily", mapOf("time" to text(o, "time"))) }
                }
                "sun.rise", "sun.set" -> {
                    val loc = lastLocation(context) ?: continue
                    val sun = Sun.times(LocalDate.now(), loc.first, loc.second) ?: continue
                    val due = (if (a.trigger == "sun.rise") sun.first else sun.second) + (num(o, "offset", 0.0) * 60_000).toLong()
                    if (now >= due && now - due < 3 * 3_600_000L && last() < due) { mark(); fire(context, a, a.trigger, mapOf("at" to due)) }
                }
                "calendar.before", "calendar.start" -> {
                    val lead = if (a.trigger == "calendar.before") (num(o, "minutes", 30.0) * 60_000).toLong() else 0L
                    val events = runCatching { dev.autom8.system.CalendarAccess.events(context, now - 120_000 + lead, now + 120_000 + lead, text(o, "match").ifEmpty { null }) }.getOrDefault(emptyList())
                    for (e in events) {
                        val begin = (e["start"] as Number).toLong()
                        val key = "${a.optionsId}:${e["id"]}:$begin:${a.trigger}"
                        if (now >= begin - lead && db.acceptEvent("calendar:$key")) fire(context, a, a.trigger, mapOf("event" to e, "title" to e["title"], "start" to begin))
                    }
                }
            }
        }
    }

    /**
     * When the next time-based trigger is due (epoch millis), so the clock can sleep until then; null when none is set up.
     * Calendar triggers look a day ahead and otherwise ask to be checked again in 30 minutes (events can be added).
     */
    fun nextDue(context: Context): Long? {
        val db = context.autom8.db
        val now = System.currentTimeMillis(); val zone = ZoneId.systemDefault()
        var best: Long? = null
        fun at(t: Long) { if (best == null || t < best!!) best = t }
        for (a in TriggerSlots.all(context).filter { it.enabled }) {
            val o = get(context, a.optionsId)
            val last = (db.get("trigger_state", "trigger.${a.optionsId}") as? Number)?.toLong() ?: 0L
            when (a.trigger) {
                "interval" -> at(if (last == 0L) now else last + intervalMs(o) - 20_000)
                "time.daily" -> {
                    val t = text(o, "time").ifEmpty { "08:00" }.split(":").let { (it.getOrNull(0)?.toIntOrNull() ?: 8) to (it.getOrNull(1)?.toIntOrNull() ?: 0) }
                    val days = days(o)
                    for (d in 0..7) {
                        val date = LocalDate.now().plusDays(d.toLong())
                        if (days.isNotEmpty() && date.dayOfWeek.value !in days) continue
                        val due = date.atTime(t.first, t.second).atZone(zone).toInstant().toEpochMilli()
                        if (last < due && (due > now || now - due < 3 * 3_600_000L)) { at(due); break }
                    }
                }
                "sun.rise", "sun.set" -> {
                    val loc = lastLocation(context) ?: continue
                    for (d in 0..1) {
                        val sun = Sun.times(LocalDate.now().plusDays(d.toLong()), loc.first, loc.second) ?: continue
                        val due = (if (a.trigger == "sun.rise") sun.first else sun.second) + (num(o, "offset", 0.0) * 60_000).toLong()
                        if (last < due && (due > now || now - due < 3 * 3_600_000L)) { at(due); break }
                    }
                }
                "calendar.before", "calendar.start" -> {
                    val lead = if (a.trigger == "calendar.before") (num(o, "minutes", 30.0) * 60_000).toLong() else 0L
                    val soonest = runCatching { dev.autom8.system.CalendarAccess.events(context, now + lead, now + lead + 86_400_000L, text(o, "match").ifEmpty { null }) }.getOrDefault(emptyList())
                        .mapNotNull { (it["start"] as? Number)?.toLong()?.minus(lead) }.filter { it >= now }.minOrNull()
                    at(minOf(soonest ?: Long.MAX_VALUE, now + 30 * 60_000L))
                }
            }
        }
        return best
    }

    fun fire(context: Context, a: Automation, type: String, payload: Map<String, Any?>) = Scheduler.dispatch(context, type, payload + mapOf("automation" to a.id, "slot" to a.optionsId))

    data class Fix(val lat: Double, val lon: Double, val accuracy: Float, val time: Long) { val ageMs: Long get() = (System.currentTimeMillis() - time).coerceAtLeast(0) }

    /** The newest position anyone knows without asking for a new one: the engine's tracking or Android's last fixes. May be old. */
    fun lastFix(context: Context): Fix? {
        val engine = (context.autom8.db.get("engine", "location") as? Map<*, *>)?.let { m ->
            val lat = (m["lat"] as? Number)?.toDouble(); val lon = (m["lon"] as? Number)?.toDouble()
            if (lat != null && lon != null) Fix(lat, lon, (m["accuracy"] as? Number)?.toFloat() ?: 100f, (m["time"] as? Number)?.toLong() ?: 0L) else null }
        val known = runCatching {
            val lm = context.getSystemService(android.location.LocationManager::class.java)
            lm.getProviders(true).mapNotNull { @Suppress("MissingPermission") lm.getLastKnownLocation(it) }.map { Fix(it.latitude, it.longitude, it.accuracy, it.time) }
        }.getOrDefault(emptyList())
        return (known + listOfNotNull(engine)).maxByOrNull { it.time }
    }

    /**
     * Where the phone is NOW: a position under [freshMs] old if there is one, else Android is asked for a new fix (up to
     * [waitMs]); only if that fails, the newest known one (check ageMs). Don't call on the main thread.
     */
    @Suppress("MissingPermission")
    fun currentLocation(context: Context, waitMs: Long = 12_000, freshMs: Long = 60_000, precise: Boolean = true): Fix? {
        lastFix(context)?.takeIf { it.ageMs < freshMs }?.let { return it }
        val fine = context.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val coarse = context.checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) return null
        val lm = context.getSystemService(android.location.LocationManager::class.java)
        val got = java.util.concurrent.LinkedBlockingQueue<android.location.Location>()
        val cancel = android.os.CancellationSignal()
        val providers = listOf(android.location.LocationManager.FUSED_PROVIDER, android.location.LocationManager.NETWORK_PROVIDER, android.location.LocationManager.GPS_PROVIDER)
            .filter { p -> runCatching { lm.isProviderEnabled(p) }.getOrDefault(false) }
            .let { all -> if (precise) all else all.filter { it != android.location.LocationManager.GPS_PROVIDER }.ifEmpty { all } }
        if (android.os.Build.VERSION.SDK_INT >= 30) providers.forEach { p -> runCatching { lm.getCurrentLocation(p, cancel, context.mainExecutor) { l -> if (l != null) got.offer(l) } } }
        var best: android.location.Location? = null
        val end = System.currentTimeMillis() + waitMs
        // Take the first fix; give a better one (GPS / fused) a moment more if the first is rough.
        while (System.currentTimeMillis() < end) {
            val l = got.poll(250, java.util.concurrent.TimeUnit.MILLISECONDS) ?: continue
            if (best == null || l.accuracy < best!!.accuracy) best = l
            if (best!!.accuracy <= 60f) break
            if (System.currentTimeMillis() > end - waitMs + 5000) break
        }
        runCatching { cancel.cancel() }
        Energy.gps(waitMs - (end - System.currentTimeMillis()).coerceAtLeast(0))
        best?.let { l ->
            context.autom8.db.set("engine", "location", mapOf("lat" to l.latitude, "lon" to l.longitude, "accuracy" to l.accuracy.toDouble(), "time" to l.time))
            return Fix(l.latitude, l.longitude, l.accuracy, l.time)
        }
        return lastFix(context)
    }

    /** Last known location (lat, lon): quick, may be old. Prefer [currentLocation] when it matters where the phone is now. */
    fun lastLocation(context: Context): Pair<Double, Double>? = lastFix(context)?.let { it.lat to it.lon }

    /** A street address for a position (needs internet on most phones), or null. */
    fun address(context: Context, lat: Double, lon: Double): String? = runCatching { @Suppress("DEPRECATION") android.location.Geocoder(context).getFromLocation(lat, lon, 1)?.firstOrNull()?.getAddressLine(0) }.getOrNull()

    /** All automations using [trigger]s, enabled. */
    fun using(context: Context, vararg triggers: String) = TriggerSlots.all(context).filter { it.enabled && it.trigger in triggers }
}

/** Sunrise and sunset (NOAA approximation), as epoch millis in local time. Null near the poles when the sun doesn't rise/set. */
object Sun {
    fun times(date: LocalDate, lat: Double, lon: Double): Pair<Long, Long>? {
        val n = date.dayOfYear
        val zenith = 90.833
        fun calc(rising: Boolean): Long? {
            val lngHour = lon / 15
            val t = n + ((if (rising) 6 else 18) - lngHour) / 24
            val m = 0.9856 * t - 3.289
            var l = m + 1.916 * Math.sin(Math.toRadians(m)) + 0.020 * Math.sin(Math.toRadians(2 * m)) + 282.634
            l = (l + 360) % 360
            var ra = Math.toDegrees(Math.atan(0.91764 * Math.tan(Math.toRadians(l))))
            ra = (ra + 360) % 360
            ra += (Math.floor(l / 90) * 90 - Math.floor(ra / 90) * 90)
            ra /= 15
            val sinDec = 0.39782 * Math.sin(Math.toRadians(l)); val cosDec = Math.cos(Math.asin(sinDec))
            val cosH = (Math.cos(Math.toRadians(zenith)) - sinDec * Math.sin(Math.toRadians(lat))) / (cosDec * Math.cos(Math.toRadians(lat)))
            if (cosH > 1 || cosH < -1) return null
            var h = if (rising) 360 - Math.toDegrees(Math.acos(cosH)) else Math.toDegrees(Math.acos(cosH))
            h /= 15
            val localT = h + ra - 0.06571 * t - 6.622
            val ut = ((localT - lngHour) % 24 + 24) % 24
            return date.atStartOfDay(ZoneId.of("UTC")).toInstant().toEpochMilli() + (ut * 3_600_000).toLong()
        }
        val rise = calc(true) ?: return null; val set = calc(false) ?: return null
        return rise to (if (set < rise) set + 86_400_000L else set)
    }
}

/** Wakes the engine clock even when the phone dozes (inexact, Android may batch it by a few minutes). */
class TickReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: android.content.Intent) {
        runCatching { TriggerOptions.tick(context) }
        Clock.schedule(context)
    }
}

object Clock {
    fun schedule(context: Context) {
        val am = context.getSystemService(android.app.AlarmManager::class.java)
        val pi = android.app.PendingIntent.getBroadcast(context, 77, android.content.Intent(context, TickReceiver::class.java), android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
        // One wake-up, for the next trigger that is due (at most once a minute), instead of checking every minute.
        val due = runCatching { TriggerOptions.nextDue(context) }.getOrElse { System.currentTimeMillis() + 60_000 } ?: run { am.cancel(pi); return }
        val at = maxOf(due, System.currentTimeMillis() + 60_000)
        if (android.os.Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, at, pi)
        else am.setAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, at, pi)
    }
}
