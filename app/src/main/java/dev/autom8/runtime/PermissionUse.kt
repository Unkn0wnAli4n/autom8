package dev.autom8.runtime

import android.content.Context
import dev.autom8.autom8
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * How often each automation or add-on actually used an access permission, per day. Counting is an in-memory increment;
 * the counts reach the database in one write every few minutes (stored as settings-like rows: permission_use → day →
 * {"owner|permission": count}), and only the last [DAYS] days are kept.
 * Owners are "a:<automation id>" or "x:<add-on id>".
 */
object PermissionUse {
    const val DAYS = 14
    private const val NS = "permission_use"
    private const val FLUSH_MS = 3 * 60_000L
    private val pending = ConcurrentHashMap<String, AtomicInteger>()
    @Volatile private var lastFlush = System.currentTimeMillis()
    private val flushing = AtomicBoolean(false)
    @Volatile private var today: String = ""
    @Volatile private var dayEnds = 0L

    data class Use(val owner: String, val permission: String, val today: Int, val total: Int)

    /** Access used by capabilities that don't carry their own grant (location is read with the phone's own permission). */
    fun extra(path: String): String? = if (path.startsWith("location.")) "location" else null

    private fun day(now: Long): String {
        if (now >= dayEnds) {
            val d = LocalDate.now(); today = d.toString()
            dayEnds = d.plusDays(1).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        }
        return today
    }

    fun count(context: Context, owner: String, permission: String) {
        val now = System.currentTimeMillis()
        pending.computeIfAbsent("${day(now)}|$owner|$permission") { AtomicInteger() }.incrementAndGet()
        if (now - lastFlush > FLUSH_MS && flushing.compareAndSet(false, true)) {
            val c = context.applicationContext
            Thread({ try { flush(c) } finally { flushing.set(false) } }, "permission-use").apply { isDaemon = true }.start()
        }
    }

    /** Writes what has been counted since the last time; also drops days older than [DAYS]. */
    @Synchronized fun flush(context: Context) {
        lastFlush = System.currentTimeMillis()
        val db = context.autom8.db
        val taken = HashMap<String, Int>()
        pending.keys.toList().forEach { k -> pending.remove(k)?.get()?.takeIf { it > 0 }?.let { taken[k] = it } }
        taken.entries.groupBy { it.key.substringBefore('|') }.forEach { (day, list) ->
            val row = (db.get(NS, day) as? Map<*, *>).orEmpty().entries.associate { it.key.toString() to ((it.value as? Number)?.toInt() ?: 0) }.toMutableMap()
            list.forEach { (k, n) -> val key = k.substringAfter('|'); row[key] = (row[key] ?: 0) + n }
            db.set(NS, day, row)
        }
        val keep = keptDays(LocalDate.now())
        db.values(NS).keys.filter { it !in keep }.forEach { db.removeValue(NS, it) }
    }

    /** The days (yyyy-mm-dd) that are kept, newest first. */
    fun keptDays(today: LocalDate): List<String> = (0 until DAYS).map { today.minusDays(it.toLong()).toString() }

    /** Counts for the kept days, stored and not yet stored, newest-used first. [owner] narrows it to one automation or add-on. */
    fun recent(context: Context, owner: String? = null): List<Use> {
        val stored = context.autom8.db.values(NS)
        val keep = keptDays(LocalDate.now()); val now = keep.first()
        val all = HashMap<Pair<String, String>, IntArray>()
        fun add(day: String, key: String, n: Int) {
            if (day !in keep) return
            val o = key.substringBefore('|'); val p = key.substringAfter('|')
            if (owner != null && o != owner) return
            val a = all.getOrPut(o to p) { IntArray(2) }; a[1] += n; if (day == now) a[0] += n
        }
        stored.forEach { (day, row) -> (row as? Map<*, *>)?.forEach { (k, v) -> add(day, k.toString(), (v as? Number)?.toInt() ?: 0) } }
        pending.forEach { (k, v) -> add(k.substringBefore('|'), k.substringAfter('|'), v.get()) }
        return all.map { (k, v) -> Use(k.first, k.second, v[0], v[1]) }.sortedWith(compareByDescending<Use> { it.today }.thenByDescending { it.total })
    }

    fun clear(context: Context) {
        pending.clear()
        val db = context.autom8.db
        db.values(NS).keys.forEach { db.removeValue(NS, it) }
    }

    fun ownerOf(automationId: String, addon: String?) = if (addon != null) "x:$addon" else "a:$automationId"
}
