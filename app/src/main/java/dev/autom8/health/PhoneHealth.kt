package dev.autom8.health

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.BasalMetabolicRateRecord
import androidx.health.connect.client.records.BloodGlucoseRecord
import androidx.health.connect.client.records.BloodPressureRecord
import androidx.health.connect.client.records.BodyFatRecord
import androidx.health.connect.client.records.BodyTemperatureRecord
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.HydrationRecord
import androidx.health.connect.client.records.NutritionRecord
import androidx.health.connect.client.records.RespiratoryRateRecord
import androidx.health.connect.client.records.SkinTemperatureRecord
import androidx.health.connect.client.records.Vo2MaxRecord
import androidx.health.connect.client.records.WeightRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.FloorsClimbedRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import dev.autom8.autom8
import kotlinx.coroutines.runBlocking
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.reflect.KClass

/**
 * The phone's own health system (Health Connect): steps, heart rate, sleep with its stages, blood oxygen, workouts
 * and more, from whatever watch or app shares with it. Read only, at most every quarter of an hour, and kept on the
 * phone. It arrives in batches, minutes to hours behind.
 */
object PhoneHealth {
    private val zone: ZoneId get() = ZoneId.systemDefault()
    private val records: List<KClass<out androidx.health.connect.client.records.Record>> = listOf(StepsRecord::class, HeartRateRecord::class, RestingHeartRateRecord::class, SleepSessionRecord::class,
        ExerciseSessionRecord::class, DistanceRecord::class, FloorsClimbedRecord::class, TotalCaloriesBurnedRecord::class, OxygenSaturationRecord::class,
        // Everything else the phone's health system can hold. Each is optional: what isn't allowed, or isn't recorded, is simply left out.
        HeartRateVariabilityRmssdRecord::class, RespiratoryRateRecord::class, SkinTemperatureRecord::class, BodyTemperatureRecord::class, BloodPressureRecord::class, BloodGlucoseRecord::class,
        WeightRecord::class, BodyFatRecord::class, Vo2MaxRecord::class, ActiveCaloriesBurnedRecord::class, BasalMetabolicRateRecord::class, HydrationRecord::class, NutritionRecord::class)
    /** How many kinds of reading there are, and how many are allowed (for Settings). */
    fun coverage(c: Context): Pair<Int, Int> { val g = granted(c); return records.count { HealthPermission.getReadPermission(it) in g } to records.size }
    /** What's asked for: reading only, plus reading while the app isn't on screen. */
    val permissions: Set<String> = records.map { HealthPermission.getReadPermission(it) }.toSet() + HealthPermission.PERMISSION_READ_HEALTH_DATA_IN_BACKGROUND
    /** The ones it can't do without (the rest are extras: a missing one just leaves that figure out). */
    private val core = setOf(HealthPermission.getReadPermission(StepsRecord::class), HealthPermission.getReadPermission(HeartRateRecord::class), HealthPermission.getReadPermission(SleepSessionRecord::class))

    fun available(c: Context) = runCatching { HealthConnectClient.getSdkStatus(c) == HealthConnectClient.SDK_AVAILABLE }.getOrDefault(false)
    private fun client(c: Context) = HealthConnectClient.getOrCreate(c.applicationContext)
    fun granted(c: Context): Set<String> = if (!available(c)) emptySet() else runCatching { runBlocking { client(c).permissionController.getGrantedPermissions() } }.getOrDefault(emptySet())
    /** In use: switched on (it is by default) and allowed to read the essentials. Remembered between checks so it's cheap to ask. */
    fun on(c: Context): Boolean {
        if (c.autom8.db.get("settings", "health.fromPhone") == false) return false
        val now = System.currentTimeMillis(); if (now - checkedAt < 60_000) return ok
        ok = granted(c).containsAll(core); checkedAt = now; return ok
    }
    fun recheck() { checkedAt = 0 }
    /** Allowed to read the essentials right now (no caching, for the setup sheet). */
    fun ready(c: Context) = granted(c).containsAll(core)
    /** Health Connect is missing or needs an update from the Play Store. */
    fun needsInstall(c: Context) = runCatching { HealthConnectClient.getSdkStatus(c) == HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED }.getOrDefault(false)
    @Volatile private var ok = false; @Volatile private var checkedAt = 0L
    fun lastSync(c: Context) = (c.autom8.db.get("engine", "health.phoneSync") as? Number)?.toLong() ?: 0L
    fun lastError(c: Context) = c.autom8.db.get("engine", "health.phoneError") as? String

    /** Called every couple of minutes: reads at most every quarter of an hour (the first time, the last 30 days). */
    fun tick(c: Context) { if (on(c) && System.currentTimeMillis() - lastSync(c) > 15 * 60_000L) sync(c) }

    @Synchronized fun sync(c: Context, days: Int? = null): Int {
        if (!on(c)) return 0
        val db = c.autom8.db; val first = db.get("engine", "health.phoneFilled") != true
        val back = days ?: if (first) 30 else 1
        var read = 0
        val result = runCatching { runBlocking { for (i in back downTo 0) { val date = LocalDate.now().minusDays(i.toLong()); val got = readDay(c, date); if (got != null) { Health.fromPhone(c, date.toString(), got); read++ } } } }
        db.set("engine", "health.phoneError", result.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName })
        if (result.isSuccess) { db.set("engine", "health.phoneSync", System.currentTimeMillis()); if (first) db.set("engine", "health.phoneFilled", true) }
        return read
    }

    private suspend fun <T : androidx.health.connect.client.records.Record> all(c: Context, type: KClass<T>, from: Instant, to: Instant): List<T> {
        val out = ArrayList<T>(); var token: String? = null
        do { val r = client(c).readRecords(ReadRecordsRequest(type, TimeRangeFilter.between(from, to), pageSize = 1000, pageToken = token)); out += r.records; token = r.pageToken } while (token != null && out.size < 20_000)
        return out
    }
    /** One day as the phone's health system has it, or null when it holds nothing for that day. */
    private suspend fun readDay(c: Context, date: LocalDate): Map<String, Any?>? {
        val from = date.atStartOfDay(zone).toInstant(); val to = minOf(date.plusDays(1).atStartOfDay(zone).toInstant(), Instant.now()); if (!to.isAfter(from)) return null
        val have = granted(c); fun may(t: KClass<out androidx.health.connect.client.records.Record>) = HealthPermission.getReadPermission(t) in have
        val out = HashMap<String, Any?>()
        // Totals, with the same step never counted twice when the phone and the watch both saw it.
        val metrics = buildSet { if (may(StepsRecord::class)) add(StepsRecord.COUNT_TOTAL); if (may(DistanceRecord::class)) add(DistanceRecord.DISTANCE_TOTAL)
            if (may(FloorsClimbedRecord::class)) add(FloorsClimbedRecord.FLOORS_CLIMBED_TOTAL); if (may(TotalCaloriesBurnedRecord::class)) add(TotalCaloriesBurnedRecord.ENERGY_TOTAL) }
        if (metrics.isNotEmpty()) runCatching { client(c).aggregate(AggregateRequest(metrics, TimeRangeFilter.between(from, to))) }.getOrNull()?.let { a ->
            if (may(StepsRecord::class)) a[StepsRecord.COUNT_TOTAL]?.let { out["steps"] = it }
            if (may(DistanceRecord::class)) a[DistanceRecord.DISTANCE_TOTAL]?.let { out["distance"] = it.inMeters }
            if (may(FloorsClimbedRecord::class)) a[FloorsClimbedRecord.FLOORS_CLIMBED_TOTAL]?.let { out["floors"] = it }
            if (may(TotalCaloriesBurnedRecord::class)) a[TotalCaloriesBurnedRecord.ENERGY_TOTAL]?.let { out["calories"] = it.inKilocalories }
        }
        // Heart rate, in the same ten-minute slots the rest of Health uses.
        if (may(HeartRateRecord::class)) {
            val slots = HashMap<String, DoubleArray>(); var lo = 0; var hi = 0; var last = 0; var lastAt = 0L
            for (r in all(c, HeartRateRecord::class, from, to)) for (s in r.samples) { val bpm = s.beatsPerMinute.toInt(); if (bpm !in 30..230) continue
                val t = s.time.atZone(zone); val a = slots.getOrPut((t.hour * 6 + t.minute / 10).toString()) { DoubleArray(2) }; a[0] += bpm.toDouble(); a[1] += 1.0
                lo = if (lo == 0) bpm else minOf(lo, bpm); hi = maxOf(hi, bpm); if (s.time.toEpochMilli() > lastAt) { lastAt = s.time.toEpochMilli(); last = bpm } }
            if (slots.isNotEmpty()) { out["hr"] = slots.mapValues { listOf(it.value[0], it.value[1]) }; out["hrMin"] = lo; out["hrMax"] = hi; out["hrLast"] = last; out["hrAt"] = lastAt }
        }
        if (may(RestingHeartRateRecord::class)) all(c, RestingHeartRateRecord::class, from, to).map { it.beatsPerMinute }.takeIf { it.isNotEmpty() }?.let { out["resting"] = Math.round(it.average()).toInt() }
        if (may(OxygenSaturationRecord::class)) all(c, OxygenSaturationRecord::class, from, to).map { it.percentage.value }.filter { it in 60.0..100.0 }.takeIf { it.isNotEmpty() }?.let { out["spo2"] = Math.round(it.average()).toInt(); out["spo2Min"] = Math.round(it.min()).toInt() }
        // Sleep belongs to the day you woke up on: sessions that ended today, wherever they began.
        if (may(SleepSessionRecord::class)) {
            val nights = all(c, SleepSessionRecord::class, from.minusSeconds(20 * 3600), to).filter { !it.endTime.isBefore(from) && it.endTime.isBefore(to.plusSeconds(1)) }
            if (nights.isNotEmpty()) {
                out["sleep"] = nights.map { listOf(it.startTime.toEpochMilli(), it.endTime.toEpochMilli()) }
                val stages = HashMap<String, Long>()
                for (n in nights) for (s in n.stages) { val key = when (s.stage) { SleepSessionRecord.STAGE_TYPE_DEEP -> "deep"; SleepSessionRecord.STAGE_TYPE_REM -> "rem"; SleepSessionRecord.STAGE_TYPE_LIGHT, SleepSessionRecord.STAGE_TYPE_SLEEPING -> "light"
                    SleepSessionRecord.STAGE_TYPE_AWAKE, SleepSessionRecord.STAGE_TYPE_AWAKE_IN_BED, SleepSessionRecord.STAGE_TYPE_OUT_OF_BED -> "awake"; else -> continue }
                    stages[key] = (stages[key] ?: 0) + java.time.Duration.between(s.startTime, s.endTime).toMinutes() }
                if (stages.isNotEmpty()) out["stages"] = stages
            }
        }
        if (may(ExerciseSessionRecord::class)) all(c, ExerciseSessionRecord::class, from, to).takeIf { it.isNotEmpty() }?.let { w ->
            out["workouts"] = w.map { listOf(it.startTime.toEpochMilli(), it.endTime.toEpochMilli()) }; out["workoutNames"] = w.mapNotNull { it.title?.takeIf { t -> t.isNotBlank() } }.distinct().take(4) }
        // The rest: one figure per day each (the latest reading, or the day's average / total where that's what matters).
        suspend fun <T : androidx.health.connect.client.records.Record> each(t: KClass<T>, put: (List<T>) -> Unit) { if (may(t)) runCatching { all(c, t, from, to) }.getOrNull()?.takeIf { it.isNotEmpty() }?.let(put) }
        fun r1(v: Double) = Math.round(v * 10) / 10.0
        each(HeartRateVariabilityRmssdRecord::class) { l -> out["hrv"] = Math.round(l.map { it.heartRateVariabilityMillis }.average()).toInt(); out["hrvMin"] = Math.round(l.minOf { it.heartRateVariabilityMillis }).toInt() }
        each(RespiratoryRateRecord::class) { l -> out["breathing"] = r1(l.map { it.rate }.average()) }
        each(SkinTemperatureRecord::class) { l -> l.flatMap { it.deltas }.map { it.delta.inCelsius }.takeIf { it.isNotEmpty() }?.let { out["skinTempChange"] = r1(it.average()) } }
        each(BodyTemperatureRecord::class) { l -> out["bodyTemp"] = r1(l.last().temperature.inCelsius) }
        each(BloodPressureRecord::class) { l -> val b = l.last(); out["bloodPressure"] = "${Math.round(b.systolic.inMillimetersOfMercury)}/${Math.round(b.diastolic.inMillimetersOfMercury)}"; out["bloodPressureAt"] = b.time.toEpochMilli() }
        each(BloodGlucoseRecord::class) { l -> out["glucose"] = r1(l.last().level.inMillimolesPerLiter); out["glucoseMax"] = r1(l.maxOf { it.level.inMillimolesPerLiter }) }
        each(WeightRecord::class) { l -> out["weightKg"] = r1(l.last().weight.inKilograms) }
        each(BodyFatRecord::class) { l -> out["bodyFat"] = r1(l.last().percentage.value) }
        each(Vo2MaxRecord::class) { l -> out["vo2max"] = r1(l.last().vo2MillilitersPerMinuteKilogram) }
        each(HydrationRecord::class) { l -> out["waterMl"] = Math.round(l.sumOf { it.volume.inMilliliters }).toInt() }
        each(NutritionRecord::class) { l -> l.mapNotNull { it.energy?.inKilocalories }.takeIf { it.isNotEmpty() }?.let { out["eatenKcal"] = Math.round(it.sum()).toInt() } }
        if (may(ActiveCaloriesBurnedRecord::class)) runCatching { client(c).aggregate(AggregateRequest(setOf(ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL), TimeRangeFilter.between(from, to)))[ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL]?.let { out["activeKcal"] = Math.round(it.inKilocalories).toInt() } }
        return out.takeIf { it.isNotEmpty() }
    }
}
