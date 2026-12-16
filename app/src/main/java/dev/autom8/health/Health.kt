package dev.autom8.health

import android.content.Context
import dev.autom8.autom8
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Health from the phone's health system (Health Connect): steps, heart rate, sleep, workouts and the rest, one small
 * record per day, kept on the phone. Read by automations and add-ons through health.today, health.week and
 * health.summary. None of it is medical advice.
 */
object Health {
    private const val NS = "health"
    private fun db(c: Context) = c.autom8.db
    private val zone get() = ZoneId.systemDefault()

    @Suppress("UNCHECKED_CAST")
    private fun record(c: Context, day: String): MutableMap<String, Any?> = ((db(c).get(NS, day) as? Map<String, Any?>) ?: emptyMap()).toMutableMap()
    private fun save(c: Context, day: String, r: Map<String, Any?>) = db(c).set(NS, day, r)
    private fun num(v: Any?) = (v as? Number)?.toDouble() ?: 0.0

    @Synchronized fun fromPhone(c: Context, day: String, data: Map<String, Any?>) {
        val r = record(c, day); r["phone"] = data + mapOf("at" to System.currentTimeMillis()); save(c, day, r)
    }

    data class Day(val date: String, val steps: Int, val calories: Int, val distanceKm: Double, val floors: Int, val resting: Int?, val hrMin: Int?, val hrMax: Int?, val hrAvg: Int?, val sleepMinutes: Int, val workoutMinutes: Int,
                   val hourly: List<Int?>, val hrLast: Int?, val hrAt: Long, val stages: Map<String, Int> = emptyMap(), val spo2: Int? = null, val spo2Min: Int? = null,
                   /** hrv, breathing, skinTempChange, bodyTemp, bloodPressure, glucose, weightKg, bodyFat, vo2max, waterMl, eatenKcal, activeKcal, when recorded. */
                   val more: Map<String, Any?> = emptyMap(),
                   /** 0–100 from heart-rate variability against the person's own usual; null without variability readings. */
                   val stress: Int? = null)

    private fun spans(r: Map<String, Any?>, key: String) = (r[key] as? List<*>).orEmpty().mapNotNull { it as? List<*> }.map { num(it[0]).toLong() to num(it[1]).toLong() }
    private val MORE = setOf("hrv", "hrvMin", "breathing", "skinTempChange", "bodyTemp", "bloodPressure", "glucose", "glucoseMax", "weightKg", "bodyFat", "vo2max", "waterMl", "eatenKcal", "activeKcal")

    fun day(c: Context, date: String): Day {
        @Suppress("UNCHECKED_CAST") val phone = (record(c, date)["phone"] as? Map<String, Any?>) ?: emptyMap()
        @Suppress("UNCHECKED_CAST") val hr = (phone["hr"] as? Map<String, Any?>) ?: emptyMap()
        val slots = hr.mapNotNull { (k, v) -> val l = v as? List<*> ?: return@mapNotNull null; val n = num(l.getOrNull(1)); if (n < 1) null else Triple(k.toIntOrNull() ?: 0, num(l[0]) / n, n) }
        // Resting heart rate: the health system's figure, else the calmest half hour of the day.
        val calm = slots.filter { it.third >= 2 }.map { it.second }.sorted().take(3)
        val resting = (phone["resting"] as? Number)?.toInt() ?: if (calm.size >= 3) Math.round(calm.average()).toInt() else null
        val hourly = (0 until 24).map { h -> slots.filter { it.first / 6 == h }.takeIf { it.isNotEmpty() }?.let { s -> Math.round(s.sumOf { it.second * it.third } / s.sumOf { it.third }).toInt() } }
        val all = slots.sumOf { it.third }
        @Suppress("UNCHECKED_CAST") val stages = ((phone["stages"] as? Map<String, Any?>) ?: emptyMap()).mapValues { num(it.value).toInt() }
        val sleep = (spans(phone, "sleep").sumOf { (a, b) -> (b - a) / 60_000 }.toInt() - (stages["awake"] ?: 0)).coerceAtLeast(0)
        val hrv = (phone["hrv"] as? Number)?.toDouble()
        return Day(date, num(phone["steps"]).toInt(), num(phone["calories"]).toInt(), Math.round(num(phone["distance"]) / 10.0) / 100.0, num(phone["floors"]).toInt(), resting,
            (phone["hrMin"] as? Number)?.toInt()?.takeIf { it > 0 }, (phone["hrMax"] as? Number)?.toInt()?.takeIf { it > 0 }, if (all > 0) Math.round(slots.sumOf { it.second * it.third } / all).toInt() else null,
            sleep, spans(phone, "workouts").sumOf { (a, b) -> (b - a) / 60_000 }.toInt(), hourly, (phone["hrLast"] as? Number)?.toInt(), num(phone["hrAt"]).toLong(),
            stages, (phone["spo2"] as? Number)?.toInt(), (phone["spo2Min"] as? Number)?.toInt(), phone.filterKeys { it in MORE }.filterValues { it != null },
            hrv?.let { now -> usualHrv(c)?.let { usual -> (40 + (usual - now) / usual * 120).toInt().coerceIn(0, 100) } })
    }

    @Volatile private var hrvAt = 0L; @Volatile private var hrvWas: Double? = null
    private fun usualHrv(c: Context): Double? { val now = System.currentTimeMillis(); if (now - hrvAt < 3_600_000L) return hrvWas
        @Suppress("UNCHECKED_CAST") val v = (1..14).mapNotNull { ((record(c, LocalDate.now().minusDays(it.toLong()).toString())["phone"] as? Map<String, Any?>)?.get("hrv") as? Number)?.toDouble() }
        hrvWas = if (v.size < 3) null else v.sorted()[v.size / 2]; hrvAt = now; return hrvWas }

    fun today(c: Context) = day(c, LocalDate.now().toString())
    fun week(c: Context, days: Int = 7): List<Day> = (days - 1 downTo 0).map { day(c, LocalDate.now().minusDays(it.toLong()).toString()) }
    /** The usual resting heart rate: the middle of the last two weeks' values, today left out. */
    fun usualResting(c: Context): Int? = (1..14).mapNotNull { day(c, LocalDate.now().minusDays(it.toLong()).toString()).resting }.sorted().let { if (it.size < 3) null else it[it.size / 2] }

    private fun hm(minutes: Int) = if (minutes <= 0) "no sleep recorded" else "${minutes / 60} h ${minutes % 60} min"
    private fun line(d: Day) = listOfNotNull("${d.steps} steps", d.distanceKm.takeIf { it > 0 }?.let { "$it km" }, d.resting?.let { "resting heart rate $it" },
        if (d.hrMin != null && d.hrMax != null) "heart rate ${d.hrMin}–${d.hrMax}" else null, d.sleepMinutes.takeIf { it > 0 }?.let { "slept ${hm(it)}" }, d.spo2?.let { "blood oxygen $it%" }).joinToString(", ")

    /** A sentence or two: today, yesterday, week or sleep. */
    fun summary(c: Context, period: String): String {
        val days = week(c, 7); val t = days.last(); val usual = usualResting(c)
        if (days.all { it.steps == 0 && it.hrAvg == null && it.sleepMinutes == 0 }) return "No health data yet."
        return when {
            period.contains("sleep") -> "Last night: ${hm(t.sleepMinutes)}" + (t.stages.filterKeys { it != "awake" }.filterValues { it > 0 }.takeIf { it.isNotEmpty() }?.let { st -> " (" + listOf("deep", "rem", "light").mapNotNull { k -> st[k]?.let { "${if (k == "rem") "REM" else k} ${hm(it)}" } }.joinToString(", ") + ")" } ?: "") + "."
            period.contains("week") -> { val active = days.filter { it.steps > 0 }; val slept = days.filter { it.sleepMinutes > 0 }
                "Last 7 days: " + (if (active.isEmpty()) "no steps recorded" else "average ${active.map { it.steps }.average().toInt()} steps a day") +
                    (slept.takeIf { it.isNotEmpty() }?.let { s -> ", sleep averaging ${hm(s.map { it.sleepMinutes }.average().toInt())}" } ?: "") + "." }
            period.contains("yesterday") -> "Yesterday: ${line(days[days.size - 2])}."
            else -> "Today so far: ${line(t)}." + (if (t.resting != null && usual != null) " Usual resting heart rate is $usual." else "")
        }
    }

    @Volatile private var wantedAt = 0L; @Volatile private var wantedWas = false
    /** Whether anything switched on reads health (looked up at most every ten minutes), so nothing is read for nobody. */
    fun wanted(c: Context): Boolean { val now = System.currentTimeMillis(); if (now - wantedAt < 600_000L) return wantedWas
        wantedWas = runCatching { db(c).automations().any { it.enabled && Regex("(^|[^\\w.])health\\.(today|week|summary)\\s*\\(").containsMatchIn(it.source) } }.getOrDefault(false); wantedAt = now; return wantedWas }

    /** From the engine's tick: read the health system when something uses it, and thin out days older than three months. */
    fun tick(c: Context) {
        if (wanted(c)) runCatching { PhoneHealth.tick(c) }
        val d = db(c); val now = System.currentTimeMillis()
        if (now - ((d.get("engine", "health.tidied") as? Number)?.toLong() ?: 0) > 24 * 3_600_000L) { d.set("engine", "health.tidied", now)
            val cutoff = LocalDate.now().minusDays(92).toString(); runCatching { d.values(NS).keys.filter { it < cutoff }.forEach { d.removeValue(NS, it) } } }
    }
}
