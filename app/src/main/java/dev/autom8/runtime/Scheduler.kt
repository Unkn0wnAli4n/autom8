package dev.autom8.runtime

import android.content.Context
import androidx.work.*
import dev.autom8.autom8
import dev.autom8.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

object RuntimeControl {
    val active = ConcurrentHashMap<String,AtomicBoolean>()
}
object Scheduler {
    /**
     * Starts a run now, inside the app (the engine's foreground service keeps it alive, a wake lock keeps the CPU up with
     * the screen off). Android's job queue isn't used for this: it delays jobs when the phone is idle and drops ones that
     * arrive while another is waiting, which is how "screen off" and busy notification triggers used to get lost.
     */
    fun enqueue(context: Context,a: Automation,type: String="manual",payload: Map<String,Any?> = emptyMap(),delivery: String=UUID.randomUUID().toString()) {
        Runner.submit(context.applicationContext,a.id,type,Json.encode(event(context,type,payload)),delivery,0,false)
    }
    /** The event a run of [type] gets: its type, the time, and the trigger's details. */
    fun event(context: Context,type: String,payload: Map<String,Any?>): Map<String,Any?> =
        mapOf("type" to mapOf("__symbol" to (context.autom8.registry.symbols().firstOrNull {it.path.startsWith("events.types.") && it.canonical==type}?.path ?: "events.types.Manual")),"time" to System.currentTimeMillis())+payload
    /** "Only if still true after N minutes": looks again later with the same event. A newer firing replaces one still waiting. */
    fun recheck(context: Context,a: Automation,eventJson: String,minutes: Int) {
        val input=workDataOf("automation" to a.id,"event" to eventJson,"delivery" to UUID.randomUUID().toString(),"recheck" to true)
        WorkManager.getInstance(context).enqueueUniqueWork("recheck.${a.id}",ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<AutomationWorker>().setInputData(input).addTag("automation.${a.id}").setInitialDelay(minutes.toLong(),TimeUnit.MINUTES).build())
    }
    /**
     * Runs [a] once at [at] (ms since 1970) with [input] as event.input. A later call with the same [key] replaces the one
     * waiting. It counts as an automatic run: it doesn't happen while the automation is off.
     */
    fun later(context: Context,a: Automation,at: Long,input: Any?,key: String) {
        val ev=Json.encode(event(context,"manual",mapOf("input" to input,"later" to true)))
        val input2=workDataOf("automation" to a.id,"event" to ev,"delivery" to UUID.randomUUID().toString())
        WorkManager.getInstance(context).enqueueUniqueWork("later.${a.id}.${key.take(40)}",ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<AutomationWorker>().setInputData(input2).addTag("automation.${a.id}").setInitialDelay((at-System.currentTimeMillis()).coerceAtLeast(0),TimeUnit.MILLISECONDS).build())
    }
    /** A failed run tried again after [delayMs] with the same event (attempt counts up). */
    fun retry(context: Context,a: Automation,eventJson: String,attempt: Int,delayMs: Long) {
        val input=workDataOf("automation" to a.id,"event" to eventJson,"delivery" to UUID.randomUUID().toString(),"attempt" to attempt)
        WorkManager.getInstance(context).enqueueUniqueWork("retry.${a.id}",ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<AutomationWorker>().setInputData(input).addTag("automation.${a.id}").setInitialDelay(delayMs,TimeUnit.MILLISECONDS).build())
    }
    /**
     * Test run: optionally a different source (one step, from a step, up to a step) and a made-up event.
     * Runs even when the automation is off; replies and sends are simulated (see IntelligenceApi).
     */
    fun test(context: Context,a: Automation,source: String?=null,type: String="manual",payload: Map<String,Any?> = emptyMap()): String {
        val delivery=UUID.randomUUID().toString()
        if(source!=null)context.autom8.db.set("test_sources",delivery,source)
        enqueue(context,a,type,payload+mapOf("test" to true),delivery)
        return delivery
    }
    fun dispatch(context: Context,type: String,payload: Map<String,Any?> = emptyMap(),key: String=UUID.randomUUID().toString()) {
        val app=context.autom8
        if(!RuntimeService.enabled(context))return
        if(!app.db.acceptEvent("$type:$key")) return
        // One entry per trigger (TriggerSlots); an automation whose two triggers both match runs once.
        TriggerSlots.all(context).filter {it.enabled && it.trigger==type && (type!="messages.received" || payload["conversationId"] in app.integrations.targets(it.id)) && (type!="data.changed" && type!="custom" || payload["origin"]!=it.id) && (type!="notification.received" && type!="notification.words" || "notificationEvents" in it.grants) && TriggerOptions.matches(context,it,type,payload)}.distinctBy {it.id}.forEach { enqueue(context,it.copy(slot=null),type,payload,"$key:${it.id}") }
    }
    fun configure(context: Context,a: Automation) {
        val wm=WorkManager.getInstance(context)
        if(a.enabled && TriggerSlots.of(context,a).any {it.trigger=="scheduled"}) {
            val request=PeriodicWorkRequestBuilder<AutomationWorker>(15,TimeUnit.MINUTES).setInputData(workDataOf("automation" to a.id,"scheduled" to true)).addTag("automation.${a.id}").build()
            wm.enqueueUniquePeriodicWork("schedule.${a.id}",ExistingPeriodicWorkPolicy.KEEP,request)
        } else wm.cancelUniqueWork("schedule.${a.id}")
        // Its time triggers may now be due sooner (or not at all): the clock's one wake-up is set again, off the caller's thread.
        Thread { runCatching { Clock.schedule(context) } }.start()
    }
    fun cancel(context: Context,id: String) {Runner.clear(id);dev.autom8.system.Overlay.closeOwned(id);dev.autom8.system.Sound.stopOwned(context,id);RuntimeControl.active[id]?.set(true);WorkManager.getInstance(context).cancelUniqueWork("run.$id");WorkManager.getInstance(context).cancelUniqueWork("messages.$id");WorkManager.getInstance(context).cancelUniqueWork("recheck.$id")}
    fun delete(context: Context,id: String) {cancel(context,id);WorkManager.getInstance(context).cancelAllWorkByTag("automation.$id");context.autom8.db.delete(id);context.autom8.integrations.deleteAutomation(id)}
    fun restore(context: Context) {context.autom8.db.automations().forEach {configure(context,it)}}
}
/** Only for runs Android has to start later: the classic 15-minute schedule and retries after a failure. */
class AutomationWorker(context: Context,params: WorkerParameters): CoroutineWorker(context,params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val id=inputData.getString("automation") ?: return@withContext Result.failure()
        val scheduled=inputData.getBoolean("scheduled",false)
        Runner.execute(applicationContext,id,if(scheduled)"scheduled" else "",inputData.getString("event") ?: "{}",inputData.getString("delivery") ?: UUID.randomUUID().toString(),inputData.getInt("attempt",0),scheduled,inputData.getBoolean("recheck",false)) {isStopped}
        Result.success()
    }
}

/** Runs automations in the app's own process: one at a time per automation, events that arrive meanwhile wait their turn. */
object Runner {
    private val pool=java.util.concurrent.Executors.newCachedThreadPool {r->Thread(r,"automation-run").apply {isDaemon=true}}
    private class Lane {val waiting=ArrayDeque<()->Unit>();var busy=false}
    private val lanes=HashMap<String,Lane>()
    private const val MAX_WAITING=12

    fun running(id: String)=synchronized(lanes) {lanes[id]?.busy==true}
    /** Drops what's waiting for this automation (Stop). */
    fun clear(id: String) {synchronized(lanes) {lanes[id]?.waiting?.clear()}}

    fun submit(context: Context,id: String,type: String,eventJson: String,delivery: String,attempt: Int,scheduled: Boolean) {
        val job={Crashes.working(id) {execute(context,id,type,eventJson,delivery,attempt,scheduled) {false}}}
        synchronized(lanes) {
            val lane=lanes.getOrPut(id) {Lane()}
            if(lane.busy) {
                // Run pressed again while it's running: once is enough. Other events queue up (a few).
                if(type=="manual" && !eventJson.contains("\"button\"") && !eventJson.contains("\"test\":true")) return
                if(lane.waiting.size>=MAX_WAITING) lane.waiting.removeFirst()
                lane.waiting.addLast(job);return
            }
            lane.busy=true
        }
        pool.execute {drain(id,job)}
    }
    private fun drain(id: String,first: ()->Unit) {
        var job: (()->Unit)?=first
        while(job!=null) {
            runCatching(job)
            job=synchronized(lanes) {val lane=lanes[id];val next=lane?.waiting?.removeFirstOrNull();if(next==null) lanes.remove(id);next}
        }
    }

    /** One run, start to finish, on the calling thread. */
    fun execute(context: Context,id: String,type: String,eventJson: String,run: String,attempt: Int,scheduled: Boolean,recheck: Boolean=false,stopped: ()->Boolean) {
        val app=context.autom8
        val saved=app.db.automation(id) ?: return
        val override=app.db.get("test_sources",run) as? String
        if(override!=null)app.db.removeValue("test_sources",run)
        val event=if(scheduled) mapOf("type" to mapOf("__symbol" to "events.types.Scheduled"),"time" to System.currentTimeMillis()) else {
            @Suppress("UNCHECKED_CAST") (Json.decode(eventJson) as Map<String,Any?>)
        }
        val isTest=event["test"]==true
        val a=if(isTest)saved.copy(source=override ?: saved.source,name=saved.name+" · test") else saved
        val manual=(event["type"] as? Map<*,*>)?.get("__symbol")=="events.types.Manual" && event["later"]!=true
        if(!isTest && (scheduled || !manual) && (!a.enabled || !RuntimeService.enabled(context))) return
        val seen=app.db.readableDatabase.rawQuery("SELECT id FROM runs WHERE id=?", arrayOf(run)).use {it.moveToFirst()}
        if(seen) return // interrupted deliveries are never replayed blindly
        val cancelled=AtomicBoolean(false)
        // Battery/data budgets apply to automatic runs; ones you start yourself always go ahead.
        val automatic=scheduled || !manual
        // "Only when…" conditions: quietly not run (no Activity entry: a trigger like screen-on fires all day).
        // With "only if still true after N minutes" a run that may go ahead first waits, then looks again.
        if(!isTest && automatic) {
            val conditions=Conditions.get(context,a.id)
            when(Conditions.decide(conditions,conditions.list.isEmpty() || Conditions.blocked(context,conditions)==null,recheck)) {
                Conditions.Decision.Skip -> return
                Conditions.Decision.Wait -> {Scheduler.recheck(context,saved,Json.encode(event),conditions.wait);return}
                Conditions.Decision.Run -> {}
            }
        }
        // Battery saver: a heavy automation waits while the battery is low. A scheduled one is noted and runs once on charge; an event-started one quietly doesn't run.
        if(!isTest && automatic && BatterySaver.holds(context,a,dev.autom8.data.UserAddons.owner(app.db,a.id))) {
            BatterySaver.told(context)
            if(scheduled || type in BatterySaver.CLOCK) {BatterySaver.missed(context,a.id);app.db.start(a,run);app.db.log(run,"INFO","Paused by the battery saver: still on, runs when you plug in");app.db.finish(run,"skipped","Waiting for the charger (battery saver). It is still on.")}
            return
        }
        if(!isTest && automatic) RunPolicy.blocked(context,a)?.let {why->
            app.db.start(a,run);app.db.log(run,"INFO","Skipped: $why");app.db.finish(run,"skipped","Skipped: $why");return
        }
        // The CPU must stay up for the whole run, screen on or off.
        val wake=runCatching {context.getSystemService(android.os.PowerManager::class.java).newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK,"autom8:run").apply {setReferenceCounted(false);acquire(a.timeoutSeconds*1000L+15_000)}}.getOrNull()
        RuntimeControl.active[a.id]=cancelled
        // What this run costs in battery (Energy): CPU on this thread, time it kept a dark phone awake, fixes it waited for, data.
        val cpu0=android.os.SystemClock.currentThreadTimeMillis();val wall0=android.os.SystemClock.elapsedRealtime()
        val dark=runCatching {!context.getSystemService(android.os.PowerManager::class.java).isInteractive}.getOrDefault(false)
        val sample=Energy.begin()
        val bytes0=android.net.TrafficStats.getUidRxBytes(android.os.Process.myUid())+android.net.TrafficStats.getUidTxBytes(android.os.Process.myUid())
        try {
            app.db.start(a,run)
            if(attempt>0)app.db.log(run,"INFO","Retry ${attempt}")
            val uid=android.os.Process.myUid();val bytesBefore=android.net.TrafficStats.getUidRxBytes(uid)+android.net.TrafficStats.getUidTxBytes(uid)
            fun used()=(android.net.TrafficStats.getUidRxBytes(uid)+android.net.TrafficStats.getUidTxBytes(uid)-bytesBefore).coerceAtLeast(0)
            val started=System.nanoTime()
            val registry=app.refreshRegistry()
            val engine=LuaEngine(context,app.db,registry,app.secrets)
            // Reading notifications (the trigger hands their contents over) counts as using notification access.
            val trigger=(event["type"] as? Map<*,*>)?.get("__symbol")?.toString()?.let {p->runCatching {registry.symbol(p).canonical}.getOrNull()} ?: if(scheduled)"scheduled" else type
            if(!isTest && (trigger.startsWith("notification.") || trigger=="messages.received")) PermissionUse.count(context,PermissionUse.ownerOf(a.id,dev.autom8.data.UserAddons.owner(app.db,a.id)),"notificationEvents")
            Undo.begin()
            try {
                engine.execute(a,run,event,{stopped() || cancelled.get()},a.timeoutSeconds*1000L)
                app.db.log(run,"INFO","Completed in ${(System.nanoTime()-started)/1_000_000} ms")
                app.db.finish(run,"succeeded","",engine.story(trigger,event))
                if(!isTest)runCatching {Chains.finished(context,saved,run,"succeeded","",event)}
                if(!isTest)RunPolicy.record(context,a.id,used())
                if(!isTest)runCatching {dev.autom8.system.ValuesWidget.refresh(context)}
            } catch(e: Exception) {
                val state=if(stopped() || cancelled.get() || e.message.orEmpty().contains("cancelled",true)) "cancelled" else "failed"
                val message=friendlyError(app.secrets.redact(e.message ?: e.javaClass.simpleName))
                app.db.log(run,"ERROR",message);app.db.finish(run,state,message,engine.story(trigger,event))
                if(!isTest) {
                    runCatching {Chains.finished(context,saved,run,state,message,event)}
                    RunPolicy.record(context,a.id,used())
                    val policy=RunPolicy.get(context,a.id)
                    if(state=="failed") {
                        if(attempt<policy.retries) {
                            val delay=policy.retryDelay*1000L*(1L shl attempt)
                            app.db.log(run,"INFO","Will try again in ${delay/1000} s (${attempt+1} of ${policy.retries})")
                            Scheduler.retry(context,saved,Json.encode(event),attempt+1,delay)
                        } else if(policy.notifyOnFailure) RunPolicy.notifyFailure(context,a,message,attempt+1)
                    }
                }
            }
        } finally {
            RuntimeControl.active.remove(a.id,cancelled);runCatching {wake?.release()}
            // Undo for what it changed: offered after automatic runs of your own automations (not tests, not add-ons' scripts).
            runCatching {Undo.finish(context,a,!isTest && automatic && dev.autom8.data.UserAddons.owner(app.db,a.id)==null)}
            Energy.end()
            if(!isTest) {val uid=android.os.Process.myUid()
                Energy.record(context,a.id,1,android.os.SystemClock.currentThreadTimeMillis()-cpu0,if(dark)android.os.SystemClock.elapsedRealtime()-wall0 else 0L,sample.gpsMs,0L,
                    (android.net.TrafficStats.getUidRxBytes(uid)+android.net.TrafficStats.getUidTxBytes(uid)-bytes0).coerceAtLeast(0))
                runCatching {Energy.check(context)}}
        }
    }
}

/** Turns Lua locations into "Line N:" and hides sandbox-internal chunk names. */
internal fun friendlyError(raw: String): String = raw
    .replace(Regex("""(?:^|\s)(?:@?automation|\[string "automation"\]):(\d+):\s*""")) { " Line ${it.groupValues[1]}: " }
    .replace(Regex("""\[string "[^"]*"\]:\d+:\s*"""), "")
    .replace(Regex("""@?module/([\w.-]+):(\d+):\s*"""), "Module $1, line $2: ")
    .replace(Regex("""^(?:\S*LuaException:\s*|\S*Exception:\s*)"""), "")
    .trim()
