package dev.autom8.runtime

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import androidx.core.app.NotificationCompat
import dev.autom8.R
import dev.autom8.autom8
import dev.autom8.system.AndroidCapabilities
import dev.autom8.core.Registry
import dev.autom8.data.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import party.iroiro.luajava.JFunction
import party.iroiro.luajava.Lua
import party.iroiro.luajava.lua54.Lua54
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class LuaEngine(private val context: Context,private val db: Database,private val registry: Registry,private val secrets: Secrets,private val httpBuilder: () -> OkHttpClient.Builder = {OkHttpClient.Builder()}) {
    fun syntax(source: String): String? = try { Lua54().use { it.load(dev.autom8.workflow.LuaDialect.translate(source)) };null } catch(e: Exception) {e.message ?: "Lua syntax error"}
    fun execute(a: Automation,run: String,event: Map<String,Any?>,cancelled: ()->Boolean = {false},timeoutMillis: Long=30_000,debugger: Debugger?=null) {
        this.debugger=debugger
        val deadline=System.nanoTime()+timeoutMillis*1_000_000
        fun check() { check(!cancelled()) { "Execution cancelled" };check(System.nanoTime()<deadline) { "Execution timeout" } }
        var logs=0
        val outer=RunContext.run.get()
        val outerAutomation=RunContext.automation.get()
        RunContext.run.set(run);RunContext.automation.set(a.id)
        try { runLua(a,run,event,cancelled,deadline,::check) } finally { if(outer!=null) RunContext.run.set(outer) else RunContext.run.remove();if(outerAutomation!=null) RunContext.automation.set(outerAutomation) else RunContext.automation.remove(); dev.autom8.system.HiddenScreen.finishRun(context,run);dev.autom8.system.Overlay.finishRun(run);if(outer==null) dev.autom8.system.AgentControls.end(context,a.id) }
    }
    private var debugger: Debugger?=null
    /** Set for a try: calls with an effect are written down and answered here instead of done, storage writes stay in it. */
    var trial: TryLayer?=null
    /** What this run called (path, short arguments), for its plain-language history. */
    val trace=CallTrace()
    /** The run's story for its history: the trigger, a few details of the event, and the calls it made (JSON). */
    fun story(trigger: String,event: Map<String,Any?>): String = runCatching {
        val details=event.filterKeys {it!="type" && it!="test"}.entries.mapNotNull {(k,v)->when(v) {is String->k to v.take(60);is Number,is Boolean->k to v;else->null}}.take(10).toMap()
        Json.encode(mapOf("t" to trigger,"e" to details,"c" to trace.calls.map {listOf(it.first,secrets.redact(it.second))},"n" to trace.more,"test" to (event["test"]==true)))
    }.getOrDefault("")
    /** Set to get what the script returns handed back instead of written to a run's history (the app calling an add-on's function to fill a place). Its logs are dropped: there is no run to show them in. */
    var capture: ((String) -> Unit)?=null
    /** Step-through debugging: [pause] is called before each script line and returns "step" or "continue". */
    interface Debugger { fun pause(line: Int,locals: Map<String,Any?>): String }
    private fun runLua(a: Automation,run: String,event: Map<String,Any?>,cancelled: ()->Boolean,deadline: Long,check: ()->Unit) {
        var logs=0
        val addonOwner=dev.autom8.data.UserAddons.owner(db,a.id)
        val useOwner=PermissionUse.ownerOf(a.id,addonOwner)
        // Set by the screen agent just before a tool it chose: the task it was given. Used once, by the next call.
        var aiTask: String?=null
        val who by lazy {addonOwner?.let {dev.autom8.data.UserAddons.get(db,it)?.name} ?: a.name}
        val t=trial
        // A try may call what the automation hasn't been given yet: it is noted, so the result can say so.
        val tryGrants=if(t!=null) a.grants+registry.capabilities().mapNotNull {it.permission} else a.grants
        Lua54().use { lua ->
            listOf("base","table","string","math","utf8","debug").forEach {lua.openLibrary(it)}
            lua.push(JFunction { l ->
                try {
                    check()
                    val name=l.toString(1) ?: error("Missing operation")
                    @Suppress("UNCHECKED_CAST") val args=l.toObject(2) as? Map<String,Any?> ?: emptyMap()
                    val value=when(name) {
                        "__check" -> null
                        "__ai" -> {aiTask=args["task"]?.toString().orEmpty();null}
                        "__agent" -> if(t!=null) null else when(args["op"]) {
                            "begin" -> {dev.autom8.system.AgentControls.begin(context,a.id,who,args["task"]?.toString().orEmpty());null}
                            "end" -> {dev.autom8.system.AgentControls.end(context,a.id);null}
                            "wait" -> {dev.autom8.system.AgentControls.awaitControl(check);dev.autom8.system.AgentControls.refresh(context);null}
                            "rails" -> dev.autom8.safety.Guard.railsOn(context)
                            "ai" -> dev.autom8.Edition.aiScreenAgent
                            "check" -> dev.autom8.safety.Guard.screenCheck(context,useOwner,who,args["task"]?.toString().orEmpty(),args["action"]?.toString().orEmpty(),args["label"]?.toString().orEmpty(),args["text"] as? String,check)
                            else -> error("Unknown agent operation")
                        }
                        "__debug" -> {@Suppress("UNCHECKED_CAST") debugger?.pause((args["line"] as Number).toInt(),(args["locals"] as? Map<String,Any?>).orEmpty()) ?: "continue"}
                        "__result" -> {capture?.invoke(args["value"].toString()) ?: db.log(run,"RESULT",secrets.redact(args["value"].toString()));null}
                        "__addon_emit" -> if(t!=null) {t.effects.record("addons.emit",args["event"].toString());0} else dev.autom8.data.UserAddons.emit(context,args["name"].toString(),args["event"].toString(),args["data"],(event["addonHops"] as? Number)?.toInt() ?: 0)
                        "__addon_data" -> if(t!=null) t.addonData(args["name"].toString(),args["op"].toString(),args["key"] as? String,args["value"]) {dev.autom8.data.UserAddons.data(db,args["name"].toString(),args["op"].toString(),args["key"] as? String,null)}
                            else dev.autom8.data.UserAddons.data(db,args["name"].toString(),args["op"].toString(),args["key"] as? String,args["value"])
                        "__addon_show" -> if(t!=null) {t.effects.record("addons.show",args["page"].toString());null} else {dev.autom8.data.UserAddons.get(db,args["name"].toString())?.takeIf {a->a.on && a.pages.any {it.id==args["page"]}} ?: error("No page called ${args["page"]}");@Suppress("UNCHECKED_CAST") dev.autom8.ui.AddonNav.open(context,args["name"].toString(),args["page"].toString(),(args["args"] as? Map<String,Any?>).orEmpty());null}
                        "__addon_settings" -> dev.autom8.data.UserAddons.settingsFor(db,args["name"].toString(),secrets,args["own"]==true)
                        "__addon" -> dev.autom8.data.UserAddons.source(db,args["name"].toString())?.let {dev.autom8.workflow.LuaDialect.translate(it)}
                        "__module" -> (db.get("modules",args["name"].toString()) as? String ?: Modules.source(db,args["name"].toString()))?.let {dev.autom8.workflow.LuaDialect.translate(it)}
                        else -> {
                            val cap=registry.validate(name,args,tryGrants)
                            if(t!=null) cap.permission?.let {if(it !in a.grants)t.needs+=it}
                            else {
                                val chosenBy=aiTask;aiTask=null
                                dev.autom8.safety.Guard.before(context,useOwner,who,name,args,chosenBy,check) {db.log(run,"WARN",it)}
                                trace.record(name,args,cap);(cap.permission ?: PermissionUse.extra(name))?.let {PermissionUse.count(context,useOwner,it)}
                            }
                            if(t!=null && (Effects.hasEffect(name) || name in Effects.LAYERED)) t.call(name,args,cap) {p,x->real(p,x,a)}
                            else when(name) {
                                "log.info","log.debug","log.error","log.warn" -> {require(++logs<=500) {"Log limit reached"}; if(capture==null) db.log(run,name.substringAfter('.').uppercase(),secrets.redact(if(args["message"] is String) args["message"].toString() else Json.encode(args["message"])));null}
                                "events.current" -> event
                                "storage.get" -> db.getLive(a.id,args["key"].toString())
                                "storage.set" -> {db.setFor(a.id,args["key"].toString(),args["value"],(args["days"] as? Number)?.toDouble());null}
                                "json.encode" -> Json.encode(args["value"])
                                "json.decode" -> Json.decode(args["text"].toString())
                                "secrets.get" -> secrets.forScript(args["name"].toString())
                                "device.battery" -> {
                                    val b=context.registerReceiver(null,android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                                    val state=when(b?.getIntExtra(BatteryManager.EXTRA_STATUS,-1)) {BatteryManager.BATTERY_STATUS_CHARGING->"Charging";BatteryManager.BATTERY_STATUS_FULL->"Full";BatteryManager.BATTERY_STATUS_DISCHARGING,BatteryManager.BATTERY_STATUS_NOT_CHARGING->"Discharging";else->"Unknown"}
                                    val level=b?.getIntExtra(BatteryManager.EXTRA_LEVEL,-1) ?: -1;val scale=b?.getIntExtra(BatteryManager.EXTRA_SCALE,100) ?: 100
                                    mapOf("percent" to if(level>=0 && scale>0)level*100/scale else -1,"charging" to mapOf("__symbol" to "device.Charging.$state"))
                                }
                                "device.connectivity" -> {
                                    val cm=context.getSystemService(ConnectivityManager::class.java);val net=cm.getNetworkCapabilities(cm.activeNetwork)
                                    val state=when {net==null->"Offline";net.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)->"WiFi";net.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)->"Cellular";else->"Other"}
                                    mapOf("__symbol" to "device.Connectivity.$state")
                                }
                                "apps.resolve" -> {
                                    val q=args["name"].toString().trim()
                                    val apps=registry.symbols().filter {it.path.startsWith("apps.") && it.path.count {c->c=='.'}==1}
                                    fun norm(t: String)=t.lowercase().replace(Regex("[^a-z0-9]"),"")
                                    val n=norm(q.removePrefix("apps."))
                                    // Exact name or package, then the same ignoring spaces/case, then a name that contains it (installed apps first).
                                    val s=apps.find {it.path==q || it.path=="apps.$q" || it.canonical==q}
                                        ?: apps.filter {norm(it.path.removePrefix("apps."))==n || norm(it.description)==n}.maxByOrNull {it.available}
                                        ?: apps.filter {n.length>=3 && (norm(it.description).contains(n) || norm(it.path.removePrefix("apps.")).contains(n))}.sortedWith(compareByDescending<dev.autom8.core.Symbol> {it.available}.thenBy {it.description.length}).firstOrNull()
                                        ?: error("No app called “$q”. Similar: " + apps.filter {it.available}.sortedByDescending {a->norm(a.description).commonPrefixWith(n).length + n.count {c->c in norm(a.description)}}.take(5).joinToString {"“${it.description}”"})
                                    mapOf("app" to mapOf("__symbol" to s.path),"package" to s.canonical,"installed" to s.available,"name" to s.description)
                                }
                                "apps.launch" -> { val pkg=symbol(args["app"]); if(dev.autom8.system.HiddenScreen.active()?.run==run) { dev.autom8.system.HiddenScreen.awaitControl(check); dev.autom8.system.HiddenScreen.launch(context,pkg); return@JFunction run { l.push(mapOf("value" to mapOf("requested" to true,"background" to true)),Lua.Conversion.FULL);1 } };val intent=context.packageManager.getLaunchIntentForPackage(pkg) ?: error("Application is unavailable or has no launcher");context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));mapOf("requested" to true) }
                                "notifications.post" -> {
                                    db.log(run,"NOTIFICATION",listOfNotNull(args["title"]?.toString(),args["message"]?.toString()).joinToString(": ").take(2000))
                                    require(Build.VERSION.SDK_INT<33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED) { "Android notification permission required. Open Settings → Notification permission." }
                                    val manager=context.getSystemService(NotificationManager::class.java);require(manager.areNotificationsEnabled()) {"Notifications are disabled in Android settings"}
                                    val p=args["priority"]?.let {symbol(it)} ?: "default"
                                    val importance=when(p) {"high"->NotificationManager.IMPORTANCE_HIGH;"low"->NotificationManager.IMPORTANCE_LOW;else->NotificationManager.IMPORTANCE_DEFAULT}
                                    manager.createNotificationChannel(NotificationChannel("automation.$p","Automation · $p",importance))
                                    val id=(args["id"]?.toString() ?: (a.id+args["title"])).let {(a.id+":"+it).hashCode()}
                                    val buttons=dev.autom8.system.NotificationButtons.parse(args["buttons"]) {v->symbol(v)}
                                    manager.notify(id,NotificationCompat.Builder(context,"automation.$p").setSmallIcon(R.drawable.ic_autom8).setContentTitle(args["title"].toString()).setContentText(args["message"].toString()).setStyle(NotificationCompat.BigTextStyle().bigText(args["message"].toString())).setAutoCancel(buttons.isEmpty()).setOngoing(args["ongoing"]==true).setOnlyAlertOnce(args["id"]!=null).apply {
                                        dev.autom8.system.NotificationButtons.attach(context,this,id,a.id,args["title"].toString(),buttons)
                                        dev.autom8.system.NotificationIcons.small(context,args["icon"],registry)?.let {setSmallIcon(it)}
                                        dev.autom8.system.NotificationIcons.large(context,args["largeIcon"],registry)?.let {setLargeIcon(it)}
                                        args["color"]?.let {setColor(dev.autom8.system.Renderer.color(it));setColorized(args["colorized"]==true)}
                                        args["image"]?.let {v->val asset=context.autom8.assets.resolve(registry,v);require(asset.kind=="image") {"${asset.name} is not an image"}
                                            val opts=android.graphics.BitmapFactory.Options().apply {inSampleSize=4.takeIf {asset.size>3_000_000} ?: 1}
                                            context.autom8.assets.bitmap(asset,opts)?.let {bmp->setLargeIcon(bmp);setStyle(NotificationCompat.BigPictureStyle().bigPicture(bmp).setSummaryText(args["message"].toString()))}}
                                    }.build())
                                    (args["wait"] as? Number)?.toInt()?.let {secs->
                                        require(buttons.isNotEmpty()) {"wait needs buttons"}
                                        val pressed=dev.autom8.system.NotificationButtons.await(id,secs.coerceIn(1,3600),check)
                                        return@JFunction run {l.push(mapOf("value" to mapOf("posted" to true,"id" to id,"button" to pressed?.get("button"),"text" to pressed?.get("text"),"timedOut" to (pressed==null))),Lua.Conversion.FULL);1}
                                    }
                                    mapOf("posted" to true,"id" to id)
                                }
                                "automations.run" -> {
                                    val target=db.automation(symbol(args["automation"])) ?: error("That automation no longer exists")
                                    val depth=RunContext.depth.get();require(depth<5) {"Automations can call each other at most 5 deep (is something calling itself?)"}
                                    val child=java.util.UUID.randomUUID().toString()
                                    val ev=mapOf("type" to mapOf("__symbol" to "events.types.Manual"),"time" to System.currentTimeMillis(),"input" to args["input"],"caller" to a.name,"fromAssistant" to (event["fromAssistant"]==true))
                                    db.start(target,child);db.log(child,"INFO","Started by ${a.name}")
                                    val left=((deadline-System.nanoTime())/1_000_000).coerceAtLeast(1000)
                                    RunContext.depth.set(depth+1)
                                    // Its own Stop button (Activity, agent viewer) cancels it by automation id, so register it.
                                    val stop=java.util.concurrent.atomic.AtomicBoolean(false)
                                    val prior=RuntimeControl.active.putIfAbsent(target.id,stop)
                                    val own=prior ?: stop
                                    try {
                                        val inner=LuaEngine(context,db,registry,secrets,httpBuilder)
                                        inner.execute(target,child,ev,{cancelled() || own.get()},minOf(left,target.timeoutSeconds*1000L))
                                        db.finish(child,"succeeded","",inner.story("manual",ev))
                                        val result=db.logs(child).lastOrNull {it.level=="RESULT"}?.message
                                        mapOf("ok" to true,"result" to result?.let {r->if(r.startsWith("{") || r.startsWith("["))runCatching {Json.decode(r)}.getOrDefault(r) else r},"run" to child)
                                    } catch(e: Exception) {
                                        val msg=secrets.redact(e.message ?: "failed")
                                        val stopped=own.get() || msg.contains("cancelled",true)
                                        db.log(child,"ERROR",if(stopped)"Cancelled" else msg);db.finish(child,if(stopped)"cancelled" else "failed",if(stopped)"Cancelled" else msg)
                                        if(stopped && !cancelled()) {
                                            // Only the child was stopped: tell the caller (the assistant shouldn't just start it again).
                                            mapOf("ok" to false,"cancelled" to true,"error" to "Cancelled by the user","run" to child)
                                        } else if(args["stopOnError"]==false && !stopped) mapOf("ok" to false,"error" to msg,"run" to child) else error(if(stopped)"Execution cancelled" else "${target.name} failed: $msg")
                                    } finally {RunContext.depth.set(depth);if(prior==null)RuntimeControl.active.remove(target.id,stop)}
                                }
                                "automations.start" -> {val target=db.automation(symbol(args["automation"])) ?: error("That automation no longer exists");dev.autom8.runtime.Scheduler.enqueue(context,target,"manual",mapOf("input" to args["input"],"caller" to a.name));mapOf("started" to true)}
                                "automations.self" -> registry.symbols().firstOrNull {it.canonical==a.id && it.path.startsWith("automations.")}?.let {mapOf("__symbol" to it.path)} ?: error("This automation has no reference yet; save it first")
                                "automations.later" -> {
                                    val target=args["automation"]?.let {db.automation(symbol(it)) ?: error("That automation no longer exists")} ?: a
                                    val now=System.currentTimeMillis()
                                    val at=(args["at"] as? Number)?.toLong() ?: (args["minutes"] as? Number)?.let {now+(it.toDouble()*60_000).toLong()} ?: error("Say when: at (ms since 1970) or minutes")
                                    require(at-now<=8*86_400_000L) {"At most 8 days ahead"}
                                    dev.autom8.runtime.Scheduler.later(context,target,at,args["input"],args["key"]?.toString() ?: "later");mapOf("at" to maxOf(at,now))
                                }
                                "automations.list" -> db.automations().map {mapOf("name" to it.name,"enabled" to it.enabled,"group" to it.group)}
                                "notifications.cancel" -> {val raw=args["id"];val id=(raw as? Number)?.toInt() ?: (a.id+":"+raw).hashCode();context.getSystemService(NotificationManager::class.java).cancel(id);null}
                                "audio.play" -> {
                                    val sound:Any=args["asset"].let {v->if(v is String && !v.startsWith("assets.") && java.io.File(context.filesDir,"speech/$v.wav").isFile)java.io.File(context.filesDir,"speech/$v.wav") else context.autom8.assets.resolve(registry,v).also {require(it.kind=="audio" || it.kind=="video") {"${it.name} is not a sound"}}}
                                    val player=android.media.MediaPlayer().apply {
                                        setAudioAttributes(android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA).setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC).build())
                                        if(sound is java.io.File)setDataSource(sound.path) else context.autom8.assets.source(this,sound as dev.autom8.data.Asset);prepare()
                                        (args["volume"] as? Number)?.toFloat()?.let {v->require(v in 0f..100f) {"Volume must be 0–100"};setVolume(v/100f,v/100f)}
                                    }
                                    Players.replace(player);player.start()
                                    val seconds=player.duration/1000.0
                                    if(args["wait"]!=false) {try {while(player.isPlaying) {check();Thread.sleep(50)}} finally {Players.stop(player)}}
                                    mapOf("played" to true,"seconds" to seconds)
                                }
                                "audio.stop" -> {Players.stop(null);null}
                                "input.ask" -> {
                                    val kind=args["kind"]?.let {symbol(it)} ?: "text"
                                    val choices=(args["choices"] as? Map<*,*>)?.entries?.sortedBy {(it.key as? Number)?.toInt() ?: 0}?.map {it.value.toString()} ?: (args["choices"] as? List<*>)?.map {it.toString()} ?: emptyList()
                                    val waitMs=((args["timeout"] as? Number)?.toDouble()?.times(1000))?.toLong()?.coerceIn(1000,600_000) ?: 600_000L
                                    dev.autom8.system.InputRequests.ask(context,a.name,args["prompt"].toString(),kind,choices,args["placeholder"] as? String,waitMs) {check()}
                                }
                                "time.sleep" -> {val seconds=(args["seconds"] as Number).toDouble();require(seconds.isFinite() && seconds in 0.0..300.0) {"Delay must be 0–300 seconds"};val end=System.nanoTime()+(seconds*1e9).toLong();while(System.nanoTime()<end) {check();Thread.sleep(50)};null}
                                "http.request" -> http(args,deadline,cancelled,a.grants)
                                else -> if(name.substringBefore('.') in setOf("messages","whatsapp","discord","sms","memory","ai","assistant","needle","tts","people","stt","phone"))dev.autom8.ai.IntelligenceApi(context,registry,a,event,cancelled,deadline).invoke(name,args) else AndroidCapabilities(context,db,registry).invoke(name,args,a)
                            }
                        }
                    }
                    l.push(mapOf("value" to (if(t!=null && !name.startsWith("__")) t.read(name,value) else value)),Lua.Conversion.FULL);1
                } catch(e: Exception) {l.push(mapOf("error" to secrets.redact(e.message ?: e.javaClass.simpleName)),Lua.Conversion.FULL);1}
            });lua.setGlobal("__host")
            val config=mapOf("symbols" to registry.symbols().map {mapOf("path" to it.path,"canonical" to it.canonical,"available" to it.available,"aliases" to it.aliases)},"addons" to dev.autom8.data.UserAddons.namespaces(db),"addonApi" to dev.autom8.data.UserAddons.API,"addonOwner" to addonOwner,"capabilities" to registry.capabilities().filter {it.addon==null}.map {mapOf("path" to it.path,"positional" to it.positional,"parameters" to it.parameters.map {p->mapOf("name" to p.name,"type" to p.type)})})
            lua.push(config,Lua.Conversion.FULL);lua.setGlobal("__config")
            lua.push(dev.autom8.workflow.LuaDialect.translate(a.source));lua.setGlobal("__source")
            lua.push(event,Lua.Conversion.FULL);lua.setGlobal("__event")
            lua.push(libraries(context),Lua.Conversion.FULL);lua.setGlobal("__libraries")
            lua.push(debugger!=null);lua.setGlobal("__debugMode")
            lua.run(context.assets.open("sandbox.lua").bufferedReader().use {it.readText()})
            check()
        }
    }
    /** The run executing on this thread, for features that belong to a run (the background screen). */
    object RunContext { val run=ThreadLocal<String>(); val depth=ThreadLocal.withInitial {0}; /** The automation whose code is running on this thread (AI spending is charged to it). */ val automation=ThreadLocal<String>() }
    companion object {
        @Volatile private var libs: Map<String,String>?=null
        /** Built-in Lua libraries from assets/lib, translated once (they use Autom8's `text {value}` strings). */
        fun libraries(context: Context): Map<String,String> = libs ?: context.assets.list("lib").orEmpty().filter {it.endsWith(".lua")}
            .associate {it.removeSuffix(".lua") to dev.autom8.workflow.LuaDialect.translate(context.assets.open("lib/$it").bufferedReader().use {r->r.readText()})}.also {libs=it}
    }
    /** A read-only call done for real during a try (storage and shared values the try hasn't changed). */
    private fun real(path: String,args: Map<String,Any?>,a: Automation): Any? = when(path) {
        "storage.get" -> db.getLive(a.id,args["key"].toString())
        "automations.self" -> registry.symbols().firstOrNull {it.canonical==a.id && it.path.startsWith("automations.")}?.let {mapOf("__symbol" to it.path)}
        else -> AndroidCapabilities(context,db,registry).invoke(path,args,a)
    }
    private fun symbol(value: Any?): String {val p=(value as? Map<*,*>)?.get("__symbol") as? String ?: error("Expected symbolic value");return registry.symbol(p).canonical}
    private fun http(args: Map<String,Any?>,deadline: Long,cancelled: ()->Boolean,grants: Set<String>): Map<String,Any?> {
        val profile=args["endpoint"]?.let { val name=symbol(it);Profiles.validate(db.documents("profiles")[name] ?: error("Saved endpoint missing")) }
        val url=(args["url"] as? String ?: profile?.getString("url") ?: error("Provide url or endpoint")).toHttpUrl()
        require(url.isHttps && url.username.isEmpty() && url.password.isEmpty()) { "Only HTTPS URLs without embedded credentials are supported" }
        val builder=url.newBuilder()
        (args["query"] as? Map<*,*>)?.forEach { (k,v)->builder.addQueryParameter(k.toString(),v.toString()) }
        val method=args["method"]?.let {symbol(it)} ?: profile?.optString("method","GET") ?: "GET"
        val type=args["contentType"]?.let {symbol(it)} ?: "application/json"
        val fileBody=args["file"]?.let {v->val asset=context.autom8.assets.resolve(registry,v);require(asset.size<=10_000_000) {"Uploads are limited to 10 MB"};context.autom8.assets.bytes(asset).toRequestBody(asset.mime.toMediaType())}
        require(fileBody==null || args["body"]==null) {"Send either body or file, not both"}
        val body=fileBody ?: args["body"]?.let { v ->
            val text=when(type) { "application/json" -> Json.encode(v);"application/x-www-form-urlencoded" -> (v as? Map<*,*> ?: error("Form body expects table")).entries.joinToString("&") { java.net.URLEncoder.encode(it.key.toString(),"UTF-8")+"="+java.net.URLEncoder.encode(it.value.toString(),"UTF-8") };else -> v.toString() }
            require(text.length<=1_048_576) {"Request body exceeds 1 MB"};text.toRequestBody(type.toMediaType())
        }
        require(method !in listOf("GET","HEAD") || body==null) {"GET requests cannot have a body"}
        val request=Request.Builder().url(builder.build()).method(method,if(method in listOf("POST","PUT","PATCH") && body==null) ByteArray(0).toRequestBody(type.toMediaType()) else body)
        profile?.optJSONObject("headers")?.let {o->o.keys().forEach {request.header(it,o.getString(it))}}
        (args["headers"] as? Map<*,*>)?.forEach { (k,v)->request.header(k.toString(),v.toString()) }
        val secret=args["secret"] as? String ?: profile?.optString("secret")?.takeIf {it.isNotBlank()}
        secret?.let {require("secrets" in grants) {"Permission required: secrets. Authenticated requests require Secrets access."};request.header("Authorization","Bearer "+secrets.forScript(it))}
        val timeout=((args["timeout"] as? Number)?.toLong() ?: 15).coerceIn(1,20)*1000
        val remaining=((deadline-System.nanoTime())/1_000_000).coerceAtLeast(1)
        val client=httpBuilder().followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).callTimeout(minOf(timeout,remaining),TimeUnit.MILLISECONDS).build()
        val call=client.newCall(request.build())
        val watchdog=Executors.newSingleThreadScheduledExecutor()
        val task=watchdog.scheduleWithFixedDelay({if(cancelled() || System.nanoTime()>=deadline) call.cancel()},0,50,TimeUnit.MILLISECONDS)
        try {return call.execute().use {response ->
            val input=response.body.byteStream();val bytes=input.readBounded(1_048_576)
            val isJson=response.header("Content-Type").orEmpty().contains("json",true)
            // Web pages can be bigger than 1 MB; the first megabyte is kept (it holds the title, price and such). Data can't be cut, so that still fails.
            require(bytes.size<=1_048_576 || !isJson) {"Response exceeds 1 MB"}
            val cut=bytes.size>1_048_576
            val text=String(if(cut) bytes.copyOf(1_048_576) else bytes,Charsets.UTF_8)
            val data=if(isJson && text.isNotBlank()) try {Json.decode(text)} catch(e: Exception) {error("Invalid JSON response (HTTP ${response.code})")} else text
            mapOf("ok" to response.isSuccessful,"status" to response.code,"body" to text,"data" to data,"truncated" to cut)
        }} finally {task.cancel(true);watchdog.shutdownNow();client.connectionPool.evictAll();client.dispatcher.executorService.shutdown()}
    }
}

/** The sound started by audio.play, so a later audio.stop (or a new sound) can stop it. */
internal object Players {
    private var current: android.media.MediaPlayer?=null
    @Synchronized fun replace(p: android.media.MediaPlayer) {current?.let {runCatching {it.stop();it.release()}};current=p}
    @Synchronized fun stop(p: android.media.MediaPlayer?) {val target=p ?: current ?: return;runCatching {target.stop()};runCatching {target.release()};if(current===target)current=null}
}
