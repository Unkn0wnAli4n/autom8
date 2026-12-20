package dev.autom8.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

object Json {
    fun wrap(v: Any?): Any = when(v) {
        null -> JSONObject.NULL
        is Map<*,*> -> {
            if(v.isNotEmpty() && v.keys.all { it is Number } && v.keys.map { (it as Number).toInt() }.sorted()==(1..v.size).toList())
                JSONArray((1..v.size).map { i -> wrap(v.entries.find { (it.key as Number).toInt()==i }?.value) })
            else JSONObject().also { o -> v.forEach { (k,x) -> o.put(k.toString(),wrap(x)) } }
        }
        is Iterable<*> -> JSONArray(v.map { wrap(it) })
        else -> v
    }
    fun unwrap(v: Any?): Any? = when(v) {
        JSONObject.NULL, null -> null
        is JSONObject -> v.keys().asSequence().associateWith { unwrap(v.get(it)) }
        is JSONArray -> (0 until v.length()).map { unwrap(v.get(it)) }
        else -> v
    }
    fun encode(v: Any?) = when(val w=wrap(v)) { is String -> JSONObject.quote(w); else -> w.toString() }
    fun decode(s: String): Any? {
        val tokener=org.json.JSONTokener(s)
        val value=tokener.nextValue()
        require(tokener.nextClean()=='\u0000') { "Unexpected trailing JSON content" }
        return unwrap(value)
    }
}
data class Automation(val id: String = UUID.randomUUID().toString(), val name: String = "Untitled automation", val source: String = "log.info(\"Hello from Autom8\")", val enabled: Boolean = false, val trigger: String = "manual", val grants: Set<String> = emptySet(), val updated: Long = System.currentTimeMillis(), val timeoutSeconds: Int = 120, val group: String = "",
    /** Set on the copies [dev.autom8.runtime.TriggerSlots] makes for an automation's additional triggers; not stored. */
    val slot: String? = null) {
    /** Where this trigger's options live: trigger.<id> for the main trigger, trigger.<id>#<slot> for additional ones. */
    val optionsId: String get() = if (slot == null) id else "$id#$slot"
}
data class Run(val id: String, val automationId: String, val name: String, val state: String, val started: Long, val ended: Long, val error: String,
    /** What the run did, as JSON (see dev.autom8.ui.RunStory); empty for runs from before it was recorded. */
    val story: String = "")
data class Entry(val level: String, val message: String, val time: Long, val id: Long = 0, val runId: String = "")
data class DataValue(val id: String, val name: String, val type: String, val value: Any?, val description: String, val updated: Long)
class Database(context: Context, name: String = "autom8.db"): SQLiteOpenHelper(context,name,null,4) {
    /** Told about every line a run writes (for live views of a run). */
    @Volatile var onLog: ((String,String,String)->Unit)? = null
    /** Told when a run ends (its id, how it ended, the error if any). */
    @Volatile var onFinish: ((String,String,String)->Unit)? = null
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE automations(id TEXT PRIMARY KEY,name TEXT NOT NULL,source TEXT NOT NULL,enabled INTEGER NOT NULL,trigger TEXT NOT NULL,grants TEXT NOT NULL,updated INTEGER NOT NULL,timeout_seconds INTEGER NOT NULL DEFAULT 120,group_name TEXT NOT NULL DEFAULT '')")
        db.execSQL("CREATE TABLE runs(id TEXT PRIMARY KEY,automation_id TEXT NOT NULL,name TEXT NOT NULL,state TEXT NOT NULL,started INTEGER NOT NULL,ended INTEGER NOT NULL DEFAULT 0,error TEXT NOT NULL DEFAULT '',story TEXT NOT NULL DEFAULT '')")
        db.execSQL("CREATE TABLE logs(id INTEGER PRIMARY KEY AUTOINCREMENT,run_id TEXT NOT NULL,level TEXT NOT NULL,message TEXT NOT NULL,time INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX logs_run ON logs(run_id)")
        db.execSQL("CREATE TABLE kv(namespace TEXT NOT NULL,key TEXT NOT NULL,value TEXT NOT NULL,PRIMARY KEY(namespace,key))")
        db.execSQL("CREATE TABLE profiles(name TEXT PRIMARY KEY,document TEXT NOT NULL)")
        db.execSQL("CREATE TABLE extensions(name TEXT PRIMARY KEY,document TEXT NOT NULL)")
        db.execSQL("CREATE TABLE event_receipts(id TEXT PRIMARY KEY,time INTEGER NOT NULL)")
        createV2Tables(db)
    }
    // Added without a version bump, so older builds still open this database.
    override fun onOpen(db: SQLiteDatabase) {
        super.onOpen(db)
        if (!db.isReadOnly) db.execSQL("CREATE TABLE IF NOT EXISTS energy(owner TEXT NOT NULL,at INTEGER NOT NULL,runs INTEGER NOT NULL,cpu_ms INTEGER NOT NULL,awake_ms INTEGER NOT NULL,gps_ms INTEGER NOT NULL,screen_ms INTEGER NOT NULL,bytes INTEGER NOT NULL)")
    }
    private fun createV2Tables(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS shared_data(id TEXT PRIMARY KEY,name TEXT NOT NULL UNIQUE,type TEXT NOT NULL,value TEXT NOT NULL,description TEXT NOT NULL,updated INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS deleted_automations(id TEXT PRIMARY KEY)")
    }
    override fun onUpgrade(db: SQLiteDatabase,old: Int,new: Int) {
        // Step-by-step, non-destructive migrations: 1 → 2 → 3 → 4.
        require(old in 1..3 && new==4) {"No migration from $old to $new; refusing destructive fallback"}
        if(old<2) {
            db.execSQL("ALTER TABLE automations ADD COLUMN timeout_seconds INTEGER NOT NULL DEFAULT 120")
            createV2Tables(db)
        }
        if(old<3) db.execSQL("ALTER TABLE automations ADD COLUMN group_name TEXT NOT NULL DEFAULT ''")
        if(old<4) db.execSQL("ALTER TABLE runs ADD COLUMN story TEXT NOT NULL DEFAULT ''")
    }
    /** Renames a group (or ungroups with an empty name) without touching anything else. */
    fun renameGroup(from: String, to: String) {writableDatabase.execSQL("UPDATE automations SET group_name=? WHERE group_name=?",arrayOf(to.trim().take(60),from)); changed()}
    fun isDeleted(id: String) = readableDatabase.rawQuery("SELECT id FROM deleted_automations WHERE id=?",arrayOf(id)).use {it.moveToFirst()}

    /** Goes up whenever automations or runs change; screens reload on it instead of polling. */
    val changes = kotlinx.coroutines.flow.MutableStateFlow(0L)
    private fun changed() { changes.value = changes.value + 1 }
    /** Saves [a]. A new automation, or a renamed one, whose name another automation already has is saved as "Name 2"; returns what was saved. */
    fun save(a0: Automation): Automation {
        val before=automation(a0.id)
        val a=if(before==null || !before.name.trim().equals(a0.name.trim(),true)) a0.copy(name=AutomationRefs.free(this,a0.name,a0.id)) else a0
        require(a.name.isNotBlank() && a.name.length<=120 && a.source.length<=200_000) {"Name must be 1–120 characters and script at most 200 KB"}
        require(a.timeoutSeconds in 1..600) {"Execution timeout must be 1–600 seconds"}
        if(automation(a.id)?.let {it.source!=a.source}==true)dev.autom8.system.Overlay.closeOwned(a.id)   // an edited script redraws what it left on screen
        val db=writableDatabase;db.beginTransaction()
        try {
            if(!isDeleted(a.id))db.insertWithOnConflict("automations",null,ContentValues().apply {
                put("id",a.id);put("name",a.name);put("source",a.source);put("enabled",if(a.enabled)1 else 0);put("trigger",a.trigger);put("grants",JSONArray(a.grants.toList()).toString());put("updated",System.currentTimeMillis());put("timeout_seconds",a.timeoutSeconds);put("group_name",a.group.trim().take(60))
            },SQLiteDatabase.CONFLICT_REPLACE)
            db.setTransactionSuccessful()
        } finally {db.endTransaction()}
        changed()
        return a
    }

    private fun automationRow(c: android.database.Cursor) = Automation(c.getString(0),c.getString(1),c.getString(2),c.getInt(3)==1,c.getString(4),(Json.decode(c.getString(5)) as List<*>).filterIsInstance<String>().toSet(),c.getLong(6),c.getInt(7),c.getString(c.getColumnIndexOrThrow("group_name")))
    fun automations(): List<Automation> = readableDatabase.rawQuery("SELECT * FROM automations ORDER BY updated DESC",null).use { c -> buildList { while(c.moveToNext()) add(automationRow(c)) } }
    fun automation(id: String): Automation? = readableDatabase.rawQuery("SELECT * FROM automations WHERE id=?",arrayOf(id)).use { c -> if(c.moveToFirst()) automationRow(c) else null }
    fun delete(id: String) {
        val db=writableDatabase;db.beginTransaction()
        try {
            db.insertWithOnConflict("deleted_automations",null,ContentValues().apply {put("id",id)},SQLiteDatabase.CONFLICT_IGNORE)
            db.delete("automations","id=?",arrayOf(id));db.delete("kv","namespace=?",arrayOf(id))
            db.setTransactionSuccessful()
        } finally {db.endTransaction()}
        changed()
    }
    fun start(a: Automation,id: String) { writableDatabase.insertOrThrow("runs",null,ContentValues().apply {put("id",id);put("automation_id",a.id);put("name",a.name);put("state","running");put("started",System.currentTimeMillis())}); changed() }
    fun finish(id: String,state: String,error: String="",story: String?=null) { runCatching {onFinish?.invoke(id,state,error)}; prune(); writableDatabase.update("runs",ContentValues().apply {put("state",state);put("ended",System.currentTimeMillis());put("error",error.take(4000));story?.let {put("story",it.take(8000))}},"id=?", arrayOf(id)); changed() }
    fun runs(): List<Run> = readableDatabase.rawQuery("SELECT id,automation_id,name,state,started,ended,error,story FROM runs ORDER BY started DESC LIMIT 150",null).use { c -> buildList {while(c.moveToNext()) add(Run(c.getString(0),c.getString(1),c.getString(2),c.getString(3),c.getLong(4),c.getLong(5),c.getString(6),c.getString(7) ?: "")) } }
    fun run(id: String): Run? = readableDatabase.rawQuery("SELECT id,automation_id,name,state,started,ended,error,story FROM runs WHERE id=?",arrayOf(id)).use { c -> if(c.moveToFirst()) Run(c.getString(0),c.getString(1),c.getString(2),c.getString(3),c.getLong(4),c.getLong(5),c.getString(6),c.getString(7) ?: "") else null }
    fun log(id: String,level: String,message: String) { runCatching {onLog?.invoke(id,level,message)}; writableDatabase.insertOrThrow("logs",null,ContentValues().apply { put("run_id",id);put("level",level);put("message",message.take(8000));put("time",System.currentTimeMillis()) }) }
    /** Per-automation run stats since [since]: counts by outcome, average duration and the last run. */
    data class RunStat(val automationId: String, val name: String, val runs: Int, val succeeded: Int, val failed: Int, val cancelled: Int, val skipped: Int, val avgMs: Long, val last: Long)
    fun runStats(since: Long, automationId: String? = null): List<RunStat> = readableDatabase.rawQuery(
        "SELECT automation_id, MAX(name), COUNT(*), SUM(state='succeeded'), SUM(state IN ('failed','interrupted')), SUM(state='cancelled'), SUM(state='skipped'), " +
        "AVG(CASE WHEN ended>started AND state='succeeded' THEN ended-started END), MAX(started) FROM runs WHERE started>=?" + (if (automationId != null) " AND automation_id=?" else "") + " GROUP BY automation_id ORDER BY COUNT(*) DESC",
        if (automationId != null) arrayOf(since.toString(), automationId) else arrayOf(since.toString())).use { c ->
        buildList { while (c.moveToNext()) add(RunStat(c.getString(0), c.getString(1) ?: "", c.getInt(2), c.getInt(3), c.getInt(4), c.getInt(5), c.getInt(6), c.getDouble(7).toLong(), c.getLong(8))) } }
    /** Runs per day (local days, oldest first) since [since]: (day start millis, runs, failed). */
    fun runsPerDay(since: Long, automationId: String? = null): List<Triple<Long, Int, Int>> {
        val zone = java.util.TimeZone.getDefault(); val offset = zone.getOffset(System.currentTimeMillis()).toLong()
        return readableDatabase.rawQuery("SELECT (started+$offset)/86400000 AS d, COUNT(*), SUM(state IN ('failed','interrupted')) FROM runs WHERE started>=?" + (if (automationId != null) " AND automation_id=?" else "") + " GROUP BY d ORDER BY d",
            if (automationId != null) arrayOf(since.toString(), automationId) else arrayOf(since.toString())).use { c ->
            buildList { while (c.moveToNext()) add(Triple(c.getLong(0) * 86400000 - offset, c.getInt(1), c.getInt(2))) } }
    }
    /** The most common errors of an automation since [since]: (error, times). */
    fun topErrors(automationId: String, since: Long, max: Int = 3): List<Pair<String, Int>> = readableDatabase.rawQuery(
        "SELECT error, COUNT(*) FROM runs WHERE automation_id=? AND started>=? AND state IN ('failed','interrupted') AND error!='' GROUP BY error ORDER BY 2 DESC LIMIT $max", arrayOf(automationId, since.toString())).use { c ->
        buildList { while (c.moveToNext()) add(c.getString(0) to c.getInt(1)) } }

    fun logs(id: String) = readableDatabase.rawQuery("SELECT level,message,time,id,run_id FROM logs WHERE run_id=? ORDER BY id LIMIT 1000", arrayOf(id)).use { c -> buildList { while(c.moveToNext()) add(Entry(c.getString(0),c.getString(1),c.getLong(2),c.getLong(3),c.getString(4))) } }
    fun deleteLog(id: Long) {writableDatabase.delete("logs","id=?",arrayOf(id.toString()))}
    fun clearLogs(runId: String? = null) {writableDatabase.delete("logs",if(runId==null)null else "run_id=?",runId?.let {arrayOf(it)})}
    fun deleteRun(id: String) {
        val db=writableDatabase;db.beginTransaction()
        try {val removed=db.delete("runs","id=? AND state!='running'",arrayOf(id));if(removed>0)db.delete("logs","run_id=?",arrayOf(id));db.setTransactionSuccessful()} finally {db.endTransaction()}
        changed()
    }
    /** How long finished runs and their logs are kept, in days; 0 keeps them. Logs go sooner than the runs they belong to. */
    fun keepRunsDays(): Int = (get("settings","history.runsDays") as? Number)?.toInt() ?: 30
    fun keepLogsDays(): Int = (get("settings","history.logsDays") as? Number)?.toInt() ?: 7
    @Volatile private var prunedAt=0L
    /** Removes what is past its keep time; at most every few hours (called as runs finish and when the app starts). */
    fun prune(force: Boolean=false) {
        val now=System.currentTimeMillis(); if(!force && now-prunedAt<6*3_600_000L) return; prunedAt=now
        runCatching {
            val db=writableDatabase
            keepLogsDays().takeIf {it>0}?.let {d->db.execSQL("DELETE FROM logs WHERE run_id IN (SELECT id FROM runs WHERE state!='running' AND started<?)",arrayOf(now-d*86_400_000L))}
            keepRunsDays().takeIf {it>0}?.let {d->val before=now-d*86_400_000L
                db.execSQL("DELETE FROM logs WHERE run_id IN (SELECT id FROM runs WHERE state!='running' AND started<?)",arrayOf(before))
                db.execSQL("DELETE FROM runs WHERE state!='running' AND started<?",arrayOf(before))}
            db.execSQL("DELETE FROM energy WHERE at<?",arrayOf(now-31*86_400_000L))
            // Values saved with storage.set(key, value, days) whose time is up.
            db.rawQuery("SELECT namespace,key,value FROM kv WHERE namespace LIKE 'expiry.%'",null).use {c->buildList {while(c.moveToNext()) add(Triple(c.getString(0),c.getString(1),c.getString(2)))}}
                .filter {(_,_,v)->(v.toDoubleOrNull() ?: Double.MAX_VALUE)<now}
                .forEach {(ns,k,_)->db.delete("kv","namespace=? AND key=?",arrayOf(ns.removePrefix("expiry."),k));db.delete("kv","namespace=? AND key=?",arrayOf(ns,k))}
        }
        changed()
    }
    /** Files the runs of [from] under [to] (an add-on's scripts that are being replaced, under the add-on). */
    fun moveRuns(from: Collection<String>, to: String) { if (from.isEmpty()) return; val db=writableDatabase
        from.forEach { db.execSQL("UPDATE runs SET automation_id=? WHERE automation_id=?", arrayOf(to, it)) }; changed() }
    /** Automation ids that runs point to but that no longer exist (removed, or replaced by an add-on update). */
    fun missingAutomations(): Set<String> = readableDatabase.rawQuery("SELECT DISTINCT automation_id FROM runs WHERE automation_id NOT IN (SELECT id FROM automations)", null).use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }
    fun clearHistory() {val db=writableDatabase;db.beginTransaction();try {db.execSQL("DELETE FROM logs WHERE run_id IN (SELECT id FROM runs WHERE state!='running')");db.delete("runs","state!='running'",null);db.setTransactionSuccessful()} finally {db.endTransaction()}; changed()}
    fun values(namespace: String): Map<String,Any?> = readableDatabase.rawQuery("SELECT key,value FROM kv WHERE namespace=? ORDER BY key",arrayOf(namespace)).use {c->buildMap {while(c.moveToNext())put(c.getString(0),Json.decode(c.getString(1)))}}
    fun removeValue(namespace: String,key: String) {writableDatabase.delete("kv","namespace=? AND key=?",arrayOf(namespace,key));writableDatabase.delete("kv","namespace=? AND key=?",arrayOf("expiry.$namespace",key))}
    /** A value that is forgotten [days] after it was saved (null or 0: kept until deleted). */
    fun setFor(namespace: String,key: String,value: Any?,days: Double?) {
        set(namespace,key,value)
        if(days!=null && days>0) set("expiry.$namespace",key,System.currentTimeMillis()+(days*86_400_000L).toLong())
        else writableDatabase.delete("kv","namespace=? AND key=?",arrayOf("expiry.$namespace",key))
    }
    /** The value unless its time is up (then it's removed). */
    fun getLive(namespace: String,key: String): Any? {
        val until=(get("expiry.$namespace",key) as? Number)?.toLong()
        if(until!=null && until<System.currentTimeMillis()) {removeValue(namespace,key);return null}
        return get(namespace,key)
    }
    fun liveKeys(namespace: String): List<String> {
        val now=System.currentTimeMillis(); val exp=values("expiry.$namespace")
        return values(namespace).keys.filter {k->((exp[k] as? Number)?.toLong() ?: Long.MAX_VALUE)>=now}
    }
    fun sharedData(): List<DataValue> = readableDatabase.rawQuery("SELECT id,name,type,value,description,updated FROM shared_data ORDER BY name COLLATE NOCASE",null).use {c->buildList {while(c.moveToNext())add(DataValue(c.getString(0),c.getString(1),c.getString(2),Json.decode(c.getString(3)),c.getString(4),c.getLong(5)))}}
    fun shared(id: String): DataValue = readableDatabase.rawQuery("SELECT id,name,type,value,description,updated FROM shared_data WHERE id=?",arrayOf(id)).use {c->
        check(c.moveToFirst()) {"Shared value was deleted. Choose another value in Data."}
        DataValue(c.getString(0),c.getString(1),c.getString(2),Json.decode(c.getString(3)),c.getString(4),c.getLong(5))
    }
    fun sharedDefinitions(): List<DataValue> = readableDatabase.rawQuery("SELECT id,name,type,description,updated FROM shared_data ORDER BY name",null).use {c->buildList {while(c.moveToNext())add(DataValue(c.getString(0),c.getString(1),c.getString(2),null,c.getString(3),c.getLong(4)))}}
    fun saveShared(v: DataValue) {
        require(v.name.matches(Regex("[A-Za-z_][A-Za-z0-9_]{0,63}"))) {"Use a Lua name with letters, numbers and underscores"}
        val valid=when(v.type) {"string"->v.value is String;"number"->v.value is Number && v.value.toDouble().isFinite();"boolean"->v.value is Boolean;"object"->v.value is Map<*,*>;"array"->v.value is List<*>;else->false}
        require(valid) {"Value must match type ${v.type}"}
        val encoded=Json.encode(v.value);require(encoded.length<=128_000) {"Value exceeds 128 KB"}
        val old=sharedData().firstOrNull {it.id==v.id};require(old==null || old.name==v.name) {"Reference names are stable; create a new value to use another name"}
        val fields=ContentValues().apply {put("id",v.id);put("name",v.name);put("type",v.type);put("value",encoded);put("description",v.description);put("updated",System.currentTimeMillis())}
        if(old==null) writableDatabase.insertOrThrow("shared_data",null,fields) else check(writableDatabase.update("shared_data",fields,"id=?",arrayOf(v.id))==1)
    }
    fun updateShared(id: String,value: Any?) {
        val old=shared(id);val encoded=Json.encode(value)
        // Reuse type validation without replacing the row or its stable identity.
        require(encoded.length<=128_000)
        val valid=when(old.type) {"string"->value is String;"number"->value is Number && value.toDouble().isFinite();"boolean"->value is Boolean;"object"->value is Map<*,*>;"array"->value is List<*>;else->false}
        require(valid) {"${old.name} expects ${old.type}"}
        check(writableDatabase.update("shared_data",ContentValues().apply {put("value",encoded);put("updated",System.currentTimeMillis())},"id=?",arrayOf(id))==1)
    }
    @Synchronized fun incrementShared(id: String,amount: Double): Double {
        require(amount.isFinite());val db=writableDatabase;db.beginTransaction()
        try {val old=shared(id);require(old.type=="number");val next=(old.value as Number).toDouble()+amount;updateShared(id,next);db.setTransactionSuccessful();return next} finally {db.endTransaction()}
    }
    fun deleteShared(id: String) {writableDatabase.delete("shared_data","id=?",arrayOf(id))}
    fun get(namespace: String,key: String): Any? = readableDatabase.rawQuery("SELECT value FROM kv WHERE namespace=? AND key=?", arrayOf(namespace,key)).use { if(it.moveToFirst()) Json.decode(it.getString(0)) else null }
    fun set(namespace: String,key: String,value: Any?) { val json=Json.encode(value); require(json.length<=128_000) { "Storage value exceeds 128 KB" }; writableDatabase.insertWithOnConflict("kv",null,ContentValues().apply {put("namespace",namespace);put("key",key);put("value",json)},SQLiteDatabase.CONFLICT_REPLACE) }
    fun documents(table: String): Map<String,String> { require(table in setOf("profiles","extensions")); return readableDatabase.rawQuery("SELECT name,document FROM $table",null).use { c -> buildMap {while(c.moveToNext()) put(c.getString(0),c.getString(1))} } }
    fun document(table: String,name: String,source: String) { require(table in setOf("profiles","extensions")); writableDatabase.insertWithOnConflict(table,null,ContentValues().apply {put("name",name);put("document",source)},SQLiteDatabase.CONFLICT_REPLACE) }
    /** Runs still marked running when the app starts were cut short: say why ([why], from Crashes.onStart) on each, and in its log. */
    fun recover(why: String = "Autom8 was closed before it finished.") {
        val note = "$why The run was not repeated by itself."
        val ids = readableDatabase.rawQuery("SELECT id FROM runs WHERE state='running'", null).use { q -> buildList { while (q.moveToNext()) add(q.getString(0)) } }
        writableDatabase.execSQL("UPDATE runs SET state='interrupted',error=?,ended=? WHERE state='running'", arrayOf<Any>(note, System.currentTimeMillis()))
        val detail = dev.autom8.runtime.Crashes.lastDetail
        ids.forEach { runCatching { log(it, "ERROR", note); if (detail != null) log(it, "INFO", "Details for whoever fixes it:\n$detail") } }
        changed()
    }
    fun acceptEvent(id: String): Boolean { writableDatabase.delete("event_receipts","time<?", arrayOf((System.currentTimeMillis()-86_400_000).toString())); return writableDatabase.insertWithOnConflict("event_receipts",null,ContentValues().apply {put("id",id);put("time",System.currentTimeMillis())},SQLiteDatabase.CONFLICT_IGNORE)!=-1L }
    fun export(a: Automation) = AutomationPack.one(this,a).toString(2)
    fun import(source: String): Automation = AutomationPack.add(this,source) ?: error("That automation is already here")
}
