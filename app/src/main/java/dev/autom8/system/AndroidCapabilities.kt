package dev.autom8.system

import android.Manifest
import android.content.*
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.os.*
import android.provider.Settings
import android.net.Uri
import dev.autom8.core.Registry
import dev.autom8.autom8
import dev.autom8.data.*
import dev.autom8.runtime.Scheduler
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File

class AndroidCapabilities(private val context: Context,private val db: Database,private val registry: Registry) {
    /** Listening belongs to the add-on (any of its scripts can pause or stop it), or else to the automation. */
    private fun soundOwner(automationId: String) = dev.autom8.data.UserAddons.owner(db,automationId) ?: automationId
    private fun symbol(v: Any?)=registry.symbol((v as? Map<*,*>)?.get("__symbol") as? String ?: error("Expected symbolic value")).canonical
    private fun stream(v: Any?)=when(symbol(v)) {"music"->AudioManager.STREAM_MUSIC;"ring"->AudioManager.STREAM_RING;"alarm"->AudioManager.STREAM_ALARM;"notification"->AudioManager.STREAM_NOTIFICATION;"call"->AudioManager.STREAM_VOICE_CALL;else->error("Unknown stream")}
    private val audio get()=context.getSystemService(AudioManager::class.java)
    private fun volume(id: Int): Map<String,Any?> {val max=audio.getStreamMaxVolume(id);val value=audio.getStreamVolume(id);return mapOf("value" to value,"max" to max,"percent" to if(max>0)value*100/max else 0)}
    /** The background screen's display if this automation opened one; waits while the person has taken over. */
    private fun hidden(automation: Automation): Int? {
        val s=HiddenScreen.active()?.takeIf {it.automationId==automation.id} ?: run {
            if(AgentControls.active.value?.automationId==automation.id) AgentControls.awaitControl {check(dev.autom8.runtime.RuntimeControl.active[automation.id]?.get()!=true) {"Execution cancelled"}}
            return null
        }
        HiddenScreen.awaitControl {check(HiddenScreen.active()!=null) {"The background screen was closed"}}
        return s.displayId
    }
    private fun kind(v: Any?) = v.toString().also {require(it in setOf("skills","notes","checks")) {"kind is skills, notes or checks"}}
    /** A time from epoch millis, or text like "2026-11-16 11:00" / "2026-11-16" (local time). */
    private fun time(v: Any?): Long? = when (v) {
        null -> null
        is Number -> v.toLong()
        else -> v.toString().trim().let { t -> runCatching { java.time.LocalDateTime.parse(t.replace(' ', 'T').let { if (it.length == 16) "$it:00" else it }).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli() }.getOrNull()
            ?: runCatching { java.time.LocalDate.parse(t).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli() }.getOrNull() ?: error("Couldn't read the time “$t” (use 2026-11-16 11:00)") }
    }
    /** Runs one call; a change it noted for Undo only counts once the call has succeeded. */
    fun invoke(name: String,args: Map<String,Any?>,automation: Automation): Any? {
        val outer=dev.autom8.runtime.Undo.stage()
        return try {call(name,args,automation).also {dev.autom8.runtime.Undo.commit(outer)}} catch(e: Throwable) {dev.autom8.runtime.Undo.drop(outer);throw e}
    }
    private fun call(name: String,args: Map<String,Any?>,automation: Automation): Any? = when(name) {
        "data.get"->db.shared(symbol(args["key"])).value
        "data.set"->{
            val id=symbol(args["key"]);val original=args["value"]
            val value=if(db.shared(id).type=="array" && original is Map<*,*> && original.isEmpty())emptyList<Any>() else Json.decode(Json.encode(original))
            db.updateShared(id,value);notifyData(mapOf("key" to args["key"],"origin" to automation.id));null
        }
        "data.increment"->{val id=symbol(args["key"]);val value=db.incrementShared(id,(args["amount"] as Number).toDouble());notifyData(mapOf("key" to args["key"],"origin" to automation.id));value}
        "storage.keys"->db.liveKeys(automation.id)
        "storage.delete"->{db.removeValue(automation.id,args["key"].toString());null}
        "storage.increment"->{val database=db.writableDatabase;database.beginTransaction();try {val key=args["key"].toString();val current=db.get(automation.id,key);require(current==null || current is Number);val next=(current as? Number)?.toDouble().orZero()+(args["amount"] as Number).toDouble();require(next.isFinite());db.set(automation.id,key,next);database.setTransactionSuccessful();next} finally {database.endTransaction()}}
        "time.now"->System.currentTimeMillis()
        "time.date"->java.time.LocalDateTime.now().let {t->mapOf("year" to t.year,"month" to t.monthValue,"day" to t.dayOfMonth,"hour" to t.hour,"minute" to t.minute,"second" to t.second,"weekday" to t.dayOfWeek.value)}
        "audio.volume"->volume(stream(args["stream"]))
        "audio.setVolume"->{val id=stream(args["stream"]);audio.getStreamVolume(id).let {v->dev.autom8.runtime.Undo.note("volume:$id","Volume") {audio.setStreamVolume(id,v,0)}};val percent=(args["percent"] as Number).toDouble();require(percent.isFinite() && percent in 0.0..100.0);audio.setStreamVolume(id,(audio.getStreamMaxVolume(id)*percent/100).toInt(),0);volume(id)}
        "audio.ringer"->mapOf("__symbol" to "audio.Ringer.${when(audio.ringerMode) {AudioManager.RINGER_MODE_NORMAL->"Normal";AudioManager.RINGER_MODE_VIBRATE->"Vibrate";else->"Silent"}}")
        "audio.setRinger"->{Habits.ours();audio.ringerMode.let {m->dev.autom8.runtime.Undo.note("ringer","Sound mode") {audio.ringerMode=m}};audio.ringerMode=when(symbol(args["mode"])) {"normal"->AudioManager.RINGER_MODE_NORMAL;"vibrate"->AudioManager.RINGER_MODE_VIBRATE;else->AudioManager.RINGER_MODE_SILENT};invoke("audio.ringer",emptyMap(),automation)}
        "device.vibrate"->PhoneFeatures.vibrate(context,args)
        "device.flashlight"->{PhoneFeatures.watchTorch(context);PhoneFeatures.torchOn.let {on->dev.autom8.runtime.Undo.note("torch","Torch") {PhoneFeatures.torch(context,on,null)}};PhoneFeatures.torch(context,(args["enabled"] as? Boolean) ?: !PhoneFeatures.torchOn,(args["level"] as? Number)?.toDouble())}
        "device.openSettings"->{context.startActivity(Intent(symbol(args["page"])).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));mapOf("requested" to true)}
        "system.get"->{val (namespace,key)=SystemSettings.setting(symbol(args["setting"]));if(namespace=="system")Settings.System.getString(context.contentResolver,key) else Settings.Global.getString(context.contentResolver,key)}
        "system.set"->{val id=symbol(args["setting"]);runCatching {SystemSettings.setting(id)}.getOrNull()?.let {(ns,key)->
                val before=if(ns=="system")Settings.System.getString(context.contentResolver,key) else Settings.Global.getString(context.contentResolver,key)
                if(before!=null && ns=="system")dev.autom8.runtime.Undo.note("system:$key",key.replace('_',' ').replaceFirstChar {it.uppercase()}) {Settings.System.putString(context.contentResolver,key,before)}};val value=(args["value"] as Number).toDouble();require(value.isFinite() && value==value.toInt().toDouble());SystemSettings.validate(id,value.toInt());require(Settings.System.canWrite(context)) {"Allow Modify system settings in Connections, or use shizuku.setSetting"};val key=SystemSettings.setting(id).second;check(Settings.System.putInt(context.contentResolver,key,value.toInt())) {"Android rejected the setting"};val actual=Settings.System.getInt(context.contentResolver,key);check(actual==value.toInt()) {"Setting did not match the requested value"};mapOf("verified" to true,"value" to actual)}
        "apps.openLink"->{val uri=Uri.parse(args["url"].toString());require(!uri.scheme.isNullOrBlank() && uri.scheme!!.lowercase() !in setOf("file","content","intent","javascript","autom8")) {"Use a supported app or HTTPS link"};context.startActivity(Intent(Intent.ACTION_VIEW,uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));mapOf("requested" to true)}
        "notifications.cancel"->{context.getSystemService(android.app.NotificationManager::class.java).cancel((args["id"] as Number).toInt());null}
        "shizuku.status"->ShizukuClient.status()
        "shizuku.identity"->ShizukuClient.call(context,"identity")
        "shizuku.getSetting"->ShizukuClient.call(context,"getSetting",mapOf("setting" to symbol(args["setting"])))
        "shizuku.setSetting"->{val value=(args["value"] as Number).toDouble();require(value.isFinite() && value==value.toInt().toDouble());ShizukuClient.call(context,"setSetting",mapOf("setting" to symbol(args["setting"]),"value" to value.toInt()))}
        "shizuku.setWiFi","shizuku.setBluetooth"->ShizukuClient.call(context,name.substringAfter('.'),args)
        "shizuku.launchApp"->{val pkg=symbol(args["app"]);val launch=context.packageManager.getLaunchIntentForPackage(pkg) ?: error("Application has no visible launcher");val component=launch.component?.flattenToShortString() ?: error("Launcher component is unavailable");ShizukuClient.call(context,"launchApp",mapOf("component" to component))}
        "shizuku.forceStop"->ShizukuClient.call(context,"forceStop",mapOf("package" to symbol(args["app"])))
        "assets.info"->context.autom8.assets.resolve(registry,args["asset"]).view()
        "assets.read"->{val a=context.autom8.assets.resolve(registry,args["asset"]);require(a.kind=="text") {"${a.name} is a ${a.label.lowercase()}, not text"};require(a.size<=1_048_576) {"Text assets are read up to 1 MB"};context.autom8.assets.text(a)}
        "assets.list"->context.autom8.assets.all().filter {k->(args["kind"] as? String).let {it==null || it==k.kind}}.map {mapOf("name" to it.name,"kind" to it.kind,"id" to it.id)}
        "system.setWallpaper"->{
            val a=context.autom8.assets.resolve(registry,args["image"]);require(a.kind=="image") {"${a.name} is not an image"}
            val which=when(args["screen"]?.let {symbol(it)} ?: "both") {"home"->android.app.WallpaperManager.FLAG_SYSTEM;"lock"->android.app.WallpaperManager.FLAG_LOCK;else->android.app.WallpaperManager.FLAG_SYSTEM or android.app.WallpaperManager.FLAG_LOCK}
            context.autom8.assets.open(a).use {android.app.WallpaperManager.getInstance(context).setStream(it,null,true,which)};mapOf("set" to true)
        }
        "assets.save"->{
            val store=context.autom8.assets;val name=args["name"]?.toString()?.trim().orEmpty();require(name.isNotEmpty()) {"Give the asset a name"}
            val value=args["value"];val m=value as? Map<*,*>
            val speech=(m?.get("artifact") as? String ?: (value as? String)?.takeIf {it.matches(Regex("[A-Fa-f0-9-]{36}"))})?.let {File(context.filesDir,"speech/$it.wav")}?.takeIf {it.isFile}
            val existing=if(args["replace"]==true)store.byName(dev.autom8.data.AssetStore.identifier(name)) else null
            val format=(args["format"] as? String)?.lowercase()?.takeIf {it in setOf("txt","md","json","csv","lua","html")}
            val (fileName,mime,bytes)=when {
                speech!=null->Triple("$name.wav","audio/wav",speech.readBytes())
                m!=null && (m["id"] is String || m["__symbol"] is String)->{val a=store.resolve(registry,value);Triple(name+"."+a.fileName.substringAfterLast('.',"bin"),a.mime,store.bytes(a))}
                value is String->{val ext=format ?: "txt";Triple("$name.$ext",when(ext) {"json"->"application/json";"md"->"text/markdown";"csv"->"text/csv";"html"->"text/html";else->"text/plain"},value.toByteArray())}
                m!=null || value is List<*>->Triple("$name.json","application/json",Json.encode(value).toByteArray())
                value is Number || value is Boolean->Triple("$name.txt","text/plain",value.toString().toByteArray())
                else->error("Nothing to save: pass a speech result, an asset, text or a table")
            }
            existing?.let {store.delete(it.id)}
            store.create(name,fileName.replace(Regex("[^A-Za-z0-9._ -]"),"_"),mime,bytes,"saved").also {context.autom8.refreshRegistry()}.view()
        }
        "assets.append"->{
            val store=context.autom8.assets;val name=dev.autom8.data.AssetStore.identifier(args["name"].toString())
            val line=args["text"].toString().removeSuffix("\n")+"\n"
            val a=store.byName(name)
            if(a==null) store.create(name,"$name.txt","text/plain",line.toByteArray(),"saved").also {context.autom8.refreshRegistry()}.let {mapOf("name" to it.name,"size" to it.size)}
            else {require(a.kind=="text") {"${a.name} isn't a text asset"};val own=store.own(a);val f=store.file(own);require(f.length()+line.length<=dev.autom8.data.AssetStore.MAX_BYTES);f.appendText(line);store.save(own.copy(size=f.length()));mapOf("name" to a.name,"size" to f.length())}
        }
        "assets.download"->{
            val url=args["url"].toString();require(url.startsWith("https://")) {"Use an https:// address"}
            val client=okhttp3.OkHttpClient.Builder().callTimeout(90,java.util.concurrent.TimeUnit.SECONDS).build()
            client.newCall(okhttp3.Request.Builder().url(url).header("User-Agent","Autom8").build()).execute().use {r->
                check(r.isSuccessful) {"Download failed: HTTP ${r.code}"}
                val bytes=r.body.byteStream().use {it.readNBytes((dev.autom8.data.AssetStore.MAX_BYTES+1).toInt())};require(bytes.size<=dev.autom8.data.AssetStore.MAX_BYTES) {"File is larger than 100 MB"}
                val mime=r.body.contentType()?.let {"${it.type}/${it.subtype}"} ?: "application/octet-stream"
                val last=android.net.Uri.parse(url).lastPathSegment.orEmpty().replace(Regex("[^A-Za-z0-9._ -]"),"_").take(60)
                val ext=android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: last.substringAfterLast('.',"bin")
                val name=(args["name"] as? String) ?: last.substringBeforeLast('.').ifBlank {"Download"}
                context.autom8.assets.create(name,if(last.contains('.'))last else "$name.$ext",mime,bytes,"download").also {context.autom8.refreshRegistry()}.view()
            }
        }
        "assets.export"->{
            val store=context.autom8.assets;val a=store.resolve(registry,args["asset"])
            val folder=args["folder"]?.let {symbol(it)} ?: "Download"
            val fileName=(args["fileName"] as? String)?.replace(Regex("[/\\\\:*?\"<>|]"),"_")?.take(100) ?: a.fileName
            check(Build.VERSION.SDK_INT>=29) {"Exporting needs Android 10 or newer"}
            val collection=when(folder) {"Music","Recordings"->android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;"Pictures"->android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI;"Movies"->android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI;"Download"->android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI;else->android.provider.MediaStore.Files.getContentUri("external")}
            val values=ContentValues().apply {put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME,fileName);put(android.provider.MediaStore.MediaColumns.MIME_TYPE,a.mime);put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH,"$folder/Autom8");put(android.provider.MediaStore.MediaColumns.IS_PENDING,1)}
            val uri=try {context.contentResolver.insert(collection,values)} catch(e:Exception) {error("${a.kind.replaceFirstChar {it.uppercase()}} files can't go in $folder; try assets.Folder.Downloads")} ?: error("Android refused to create the file")
            context.contentResolver.openOutputStream(uri)!!.use {o->store.open(a).use {it.copyTo(o)}}
            context.contentResolver.update(uri,ContentValues().apply {put(android.provider.MediaStore.MediaColumns.IS_PENDING,0)},null,null)
            mapOf("uri" to uri.toString(),"path" to "$folder/Autom8/$fileName")
        }
        "assets.rename"->{val a=context.autom8.assets.resolve(registry,args["asset"]);context.autom8.assets.rename(a.id,args["name"].toString()).also {context.autom8.refreshRegistry()}.let {mapOf("name" to it.name)}}
        "assets.delete"->{val a=context.autom8.assets.resolve(registry,args["asset"]);context.autom8.assets.delete(a.id);context.autom8.refreshRegistry();null}
        "apps.share"->{
            val asset=args["asset"]?.let {context.autom8.assets.resolve(registry,it)}
            require(asset!=null || args["text"]!=null) {"Share an asset, some text, or both"}
            val intent=Intent(Intent.ACTION_SEND).apply {
                type=asset?.mime ?: "text/plain"
                (args["text"] as? String)?.let {putExtra(Intent.EXTRA_TEXT,it)}
                asset?.let {putExtra(Intent.EXTRA_STREAM,context.autom8.assets.shareUri(it));addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)}
                args["app"]?.let {setPackage(symbol(it))}
            }
            context.startActivity((if(args["app"]==null)Intent.createChooser(intent,"Share").apply {addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)} else intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));mapOf("requested" to true)
        }
        "ui.stepShot"->{val run=dev.autom8.runtime.LuaEngine.RunContext.run.get() ?: error("Only in a run")
            val png=ScreenOcr.recent() ?: (if(hidden(automation)!=null)HiddenScreen.screenshot() else ScreenAdapter.requireEnabled().screenshot()).also {ScreenOcr.remember(it)}
            ScreenOcr.stepShot(context,run,(args["step"] as? Number)?.toInt() ?: 0,png);null}
        "ui.ocr"->ScreenOcr.lines(ScreenOcr.recent() ?: (if(hidden(automation)!=null)HiddenScreen.screenshot() else ScreenAdapter.requireEnabled().screenshot()))
        "ui.screenshot"->{
            val bytes=if(hidden(automation)!=null)HiddenScreen.screenshot() else ScreenAdapter.requireEnabled().screenshot()
            ScreenOcr.remember(bytes)
            val store=context.autom8.assets
            if(args["keep"]==false)store.byName("AgentScreen")?.let {store.delete(it.id)}
            store.create(if(args["keep"]==false)"AgentScreen" else "Screenshot",if(args["keep"]==false)"agent-screen.png" else "screenshot.png","image/png",bytes,"screenshot").also {context.autom8.refreshRegistry()}.view()
        }
        "ui.perform"->{val action=symbol(args["action"])
            if(hidden(automation)!=null) {HiddenScreen.input("key",mapOf("key" to when(action) {"back"->"BACK";"home"->"HOME";"recents"->"APP_SWITCH";else->error("$action isn't available on the background screen")}));mapOf("performed" to true)}
            else ScreenAdapter.requireEnabled().perform(action)}
        "ui.findText"->ScreenAdapter.requireEnabled().matches(args["text"].toString())
        "ui.clickText"->ScreenAdapter.requireEnabled().click(args["text"].toString())
        "notifications.list"->NotificationActions.list(context,(args["app"] as? Map<*,*>)?.let {symbol(it)} ?: args["app"]?.toString())
        "notifications.reply"->NotificationActions.reply(context,args["key"].toString(),args["text"].toString(),args["action"]?.toString())
        "notifications.press"->NotificationActions.press(context,args["key"].toString(),args["button"].toString())
        "notifications.open"->{NotificationActions.open(args["key"].toString());null}
        "notifications.dismiss"->{NotificationActions.dismiss(args["key"].toString());null}
        "notifications.dismissAll"->{NotificationActions.dismissAll((args["app"] as? Map<*,*>)?.let {symbol(it)} ?: args["app"]?.toString());null}
        "notifications.snooze"->{NotificationActions.snooze(args["key"].toString(),(args["minutes"] as? Number)?.toInt() ?: 30);null}
        "vpn.status"->Vpn.status(context)
        "vpn.send"->Vpn.send(context,(args["app"] as? Map<*,*>)?.let {symbol(it)} ?: args["app"].toString(),args["on"]!=false,args["profile"]?.toString())
        "vpn.openSettings"->{Vpn.openSettings(context);null}
        "vpn.supported"->((args["app"] as? Map<*,*>)?.let {symbol(it)} ?: args["app"].toString()).let {Vpn.kind(it)!=null}
        "alarms.next"->context.getSystemService(android.app.AlarmManager::class.java).nextAlarmClock?.let {a->mapOf("time" to a.triggerTime,"text" to java.text.SimpleDateFormat("EEE d MMM HH:mm",java.util.Locale.getDefault()).format(java.util.Date(a.triggerTime)),"app" to a.showIntent?.creatorPackage)}
        "device.edgeLight"->PhoneFeatures.edgeLight(context,args)
        "overlay.effect"->mapOf("id" to Overlay.show(context,mapOf("effect" to args["kind"].toString(),"options" to args["options"],"seconds" to ((args["seconds"] as? Number)?.toDouble() ?: 5.0),"keep" to true,"sensors" to ((args["options"] as? Map<*,*>)?.get("tilt")==true)),null))
        "overlay.mood"->mapOf("id" to Overlay.show(context,mapOf("effect" to "mood","options" to ((args["options"] as? Map<*,*>).orEmpty()+mapOf("mood" to args["emotion"].toString(),"intensity" to ((args["intensity"] as? Number)?.toInt() ?: 2))),"seconds" to ((args["seconds"] as? Number)?.toDouble() ?: 4.5),"keep" to true,"id" to "mood"),null))
        "sensors.list"->Sensors.list(context)
        "sensors.read"->Sensors.read(context,args["type"].toString())
        "sensors.sample"->Sensors.sample(context,args["type"].toString(),(args["seconds"] as? Number)?.toDouble() ?: 1.0,(args["max"] as? Number)?.toInt() ?: 600) {check(dev.autom8.runtime.RuntimeControl.active[automation.id]?.get()!=true) {"Execution cancelled"}}
        "sensors.waitFor"->Sensors.waitFor(context,args["type"].toString(),args["field"]?.toString() ?: "magnitude",(args["above"] as? Number)?.toDouble(),(args["below"] as? Number)?.toDouble(),(args["seconds"] as? Number)?.toDouble() ?: 30.0) {check(dev.autom8.runtime.RuntimeControl.active[automation.id]?.get()!=true) {"Execution cancelled"}}
        "overlay.show"->mapOf("id" to Overlay.show(context,args,dev.autom8.runtime.LuaEngine.RunContext.run.get(),automation.id))
        "overlay.wait"->Overlay.waitEvent(args["id"].toString(),(args["seconds"] as? Number)?.toDouble()) {dev.autom8.runtime.RuntimeControl.active[automation.id]?.get()==true}
        "overlay.send"->{Overlay.send(args["id"].toString(),args["data"]);null}
        "live.send"->{Live.publish(args["channel"]?.toString()?.take(60) ?: error("Say which channel"),args["data"]);null}
        "sound.listen"->Sound.listen(context,soundOwner(automation.id),args)
        "sound.pause"->Sound.pause(context,soundOwner(automation.id),args["id"] as? String,true)
        "sound.resume"->Sound.pause(context,soundOwner(automation.id),args["id"] as? String,false)
        "sound.stop"->{Sound.stop(context,soundOwner(automation.id),args["id"] as? String);null}
        "sound.state"->Sound.state(soundOwner(automation.id),args["id"] as? String)
        "sound.play"->Sound.play(context,registry,args) {dev.autom8.runtime.RuntimeControl.active[automation.id]?.get()==true}
        "sound.stopPlaying"->{Sound.stopPlaying();null}
        "overlay.close"->{(args["id"] as? String)?.let {Overlay.close(it)} ?: Overlay.closeAll();null}
        "device.flash"->PhoneFeatures.flash(context,args) {check(dev.autom8.runtime.RuntimeControl.active[automation.id]?.get()!=true) {"Execution cancelled"}}
        "device.wake"->PhoneFeatures.wake(context,(args["seconds"] as? Number)?.toDouble() ?: 10.0)
        "device.toast"->{PhoneFeatures.toast(context,args["text"].toString(),args["long"]==true);null}
        "device.state"->PhoneFeatures.state(context)
        "addons.get"->dev.autom8.data.UserAddons.get(db,args["id"].toString())?.let {dev.autom8.data.UserAddons.info(db,it)}
        "addons.list"->dev.autom8.data.UserAddons.all(db).map {dev.autom8.data.UserAddons.info(db,it)}
        "usage.ai"->{
            val days=((args["days"] as? Number)?.toInt() ?: 7).coerceIn(1,90);val names=db.automations().associate {it.id to it.name}
            val owners=dev.autom8.ai.Spend.owners(context,days);val total=owners.fold(dev.autom8.ai.Spend.Total()) {acc,o->acc+o.second}
            mapOf("days" to days,"usd" to total.usd,"text" to dev.autom8.ai.Spend.usd(total.usd),"calls" to total.calls,"tokens" to total.input+total.output,
                "owners" to owners.sortedByDescending {it.second.usd}.map {(id,t)->mapOf("id" to id,"name" to (names[id] ?: if(id==dev.autom8.ai.Spend.APP)"Autom8 itself" else "Deleted automation"),"usd" to t.usd,"text" to dev.autom8.ai.Spend.usd(t.usd),"calls" to t.calls,"tokens" to t.input+t.output)})
        }
        "device.doNotDisturb"->{
            context.getSystemService(android.app.NotificationManager::class.java).currentInterruptionFilter.let {f->
                val mode=when(f) {android.app.NotificationManager.INTERRUPTION_FILTER_PRIORITY->"priority";android.app.NotificationManager.INTERRUPTION_FILTER_ALARMS->"alarms";android.app.NotificationManager.INTERRUPTION_FILTER_NONE->"silent";else->"off"}
                dev.autom8.runtime.Undo.note("dnd","Do not disturb") {PhoneFeatures.dnd(context,mode)}}
            PhoneFeatures.dnd(context,args["mode"].toString().lowercase())}
        "clipboard.set"->{PhoneFeatures.setClipboard(context,args["text"].toString());null}
        "clipboard.get"->PhoneFeatures.getClipboard(context) ?: runCatching {(ShizukuClient.call(context,"clipboard") as? Map<*,*>)?.get("text") as? String}.getOrNull()
        "media.play","media.pause","media.toggle","media.next","media.previous","media.stop"->PhoneFeatures.media(context,name.substringAfter('.'))
        "media.nowPlaying"->PhoneFeatures.nowPlaying(context)
        "android.open"->AndroidBridge.open(context,args,automation.grants)
        "android.request"->AndroidBridge.request(context,args,automation.grants) {dev.autom8.runtime.RuntimeControl.active[automation.id]?.get()==true}
        "android.service"->AndroidBridge.service(context,args,automation.grants)
        "android.broadcast"->AndroidBridge.broadcast(context,args,automation.grants) {dev.autom8.runtime.RuntimeControl.active[automation.id]?.get()==true}
        "android.resolve"->AndroidBridge.resolve(context,args,automation.grants)
        "android.packages"->AndroidBridge.packages(context,args)
        "android.permissions"->AndroidBridge.permissions(context,args)
        "android.requestPermissions"->AndroidBridge.requestPermissions(context,args) {dev.autom8.runtime.RuntimeControl.active[automation.id]?.get()==true}
        "android.query"->AndroidBridge.query(context,args,automation.grants)
        "android.insert"->AndroidBridge.insert(context,args,automation.grants)
        "android.update"->AndroidBridge.update(context,args,automation.grants)
        "android.delete"->AndroidBridge.delete(context,args,automation.grants)
        "android.call"->AndroidBridge.call(context,args,automation.grants)
        "android.read"->AndroidBridge.read(context,args,automation.grants)
        "android.setting"->AndroidBridge.setting(context,args["table"]?.toString(),args["name"].toString())
        "bluetooth.scan"->BluetoothLe.scan(context,args) {dev.autom8.runtime.RuntimeControl.active[automation.id]?.get()==true}
        "bluetooth.gatt"->BluetoothLe.gatt(context,args) {dev.autom8.runtime.RuntimeControl.active[automation.id]?.get()==true}
        "usb.devices"->UsbBridge.devices(context)
        "usb.request"->UsbBridge.request(context,args) {dev.autom8.runtime.RuntimeControl.active[automation.id]?.get()==true}
        "usb.exchange"->UsbBridge.exchange(context,args) {dev.autom8.runtime.RuntimeControl.active[automation.id]?.get()==true}
        "nfc.read"->BridgeActivity.run(context,"nfcRead",Intent(),((args["timeout"] as? Number)?.toLong() ?: 30L).coerceIn(3,300)*1000,{dev.autom8.runtime.RuntimeControl.active[automation.id]?.get()==true}).also {r->(r["error"] as? String)?.let {error(it)};check(r["cancelled"]!=true) {"Cancelled"}}
        "nfc.write"->BridgeActivity.run(context,"nfcWrite",Intent(),((args["timeout"] as? Number)?.toLong() ?: 30L).coerceIn(3,300)*1000,{dev.autom8.runtime.RuntimeControl.active[automation.id]?.get()==true},args).also {r->(r["error"] as? String)?.let {error(it)};check(r["cancelled"]!=true) {"Cancelled"}}
        "net.tcp"->NetBridge.tcp(args) {dev.autom8.runtime.RuntimeControl.active[automation.id]?.get()==true}
        "net.udp"->NetBridge.udp(context,args) {dev.autom8.runtime.RuntimeControl.active[automation.id]?.get()==true}
        "net.websocket"->NetBridge.websocket(args) {dev.autom8.runtime.RuntimeControl.active[automation.id]?.get()==true}
        "net.discover"->NetBridge.discover(context,args) {dev.autom8.runtime.RuntimeControl.active[automation.id]?.get()==true}
        "app.info"->mapOf("version" to dev.autom8.BuildConfig.VERSION_NAME,"versionCode" to dev.autom8.BuildConfig.VERSION_CODE,"api" to dev.autom8.data.UserAddons.API,"android" to Build.VERSION.SDK_INT,"release" to Build.VERSION.RELEASE,"manufacturer" to Build.MANUFACTURER,"brand" to Build.BRAND,"model" to Build.MODEL,"device" to Build.DEVICE,"abis" to Build.SUPPORTED_ABIS.toList())
        "app.has"->args["name"].toString().let {n->registry.capabilities().any {it.addon==null && it.path==n} || dev.autom8.ui.Triggers.any {it.canonical==n} || registry.symbols().any {it.canonical==n || it.path==n}}
        "app.functions"->registry.capabilities().filter {it.addon==null && it.path.startsWith(args["prefix"]?.toString() ?: "")}.map {it.path}.sorted()
        "bluetooth.devices"->BluetoothDevices.list(context)
        "bluetooth.exchange"->BluetoothDevices.exchange(context,args) {dev.autom8.runtime.RuntimeControl.active[automation.id]?.get()==true}
        "audio.output"->BluetoothDevices.output(context)
        "media.seek"->PhoneFeatures.seek(context,(args["seconds"] as? Number)?.toDouble(),(args["by"] as? Number)?.toDouble())
        "media.open"->PhoneFeatures.openPlayer(context)
        "media.art"->PhoneFeatures.art(context,(args["size"] as? Number)?.toInt() ?: 160)
        "apps.installed"->Home.installed(context)
        "apps.icon"->PhoneFeatures.appIcon(context,(args["package"] ?: args["app"] ?: error("Give the app's package")).toString(),(args["size"] as? Number)?.toInt() ?: 96)
        "alarms.set","alarms.timer"->PhoneFeatures.alarm(context,args)
        "health.today"->{dev.autom8.health.PhoneHealth.tick(context);healthMap(dev.autom8.health.Health.today(context))}
        "health.week"->{dev.autom8.health.PhoneHealth.tick(context);dev.autom8.health.Health.week(context,((args["days"] as? Number)?.toInt() ?: 7).coerceIn(1,90)).map {healthMap(it)}}
        "health.summary"->{dev.autom8.health.PhoneHealth.tick(context);dev.autom8.health.Health.summary(context,args["period"]?.toString() ?: "today")}
        "calendar.events"->{
            val from=time(args["from"]) ?: System.currentTimeMillis()
            val to=time(args["to"]) ?: (from+((args["days"] as? Number)?.toDouble() ?: 7.0).times(86_400_000).toLong())
            CalendarAccess.events(context,from,to,(args["match"] as? String)?.ifBlank {null},((args["limit"] as? Number)?.toInt() ?: 50).coerceIn(1,500))
        }
        "calendar.add"->{
            val start=time(args["start"]) ?: error("Give a start time, e.g. \"2026-11-16 11:00\" or a number from time.now()")
            val end=time(args["end"]) ?: (start+((args["minutes"] as? Number)?.toLong() ?: 60L)*60_000)
            require(end>start) {"The end must be after the start"}
            mapOf("id" to CalendarAccess.add(context,args["title"]?.toString() ?: error("Give the event a title"),start,end,args["location"] as? String,args["description"] as? String,args["calendar"],args["allDay"]==true))
        }
        "calendar.delete"->mapOf("deleted" to CalendarAccess.delete(context,(args["id"] as Number).toLong()))
        "calendar.list"->CalendarAccess.calendars(context)
        "contacts.find"->CalendarAccess.contacts(context,args["name"].toString(),((args["limit"] as? Number)?.toInt() ?: 20).coerceIn(1,100))
        "triggers.fire"->{
            val name=args["name"].toString().trim();require(name.isNotEmpty()) {"triggers.fire needs a name"}
            val targets=dev.autom8.runtime.TriggerSlots.all(context).filter {it.enabled && it.trigger=="custom" && it.id!=automation.id && dev.autom8.runtime.TriggerOptions.text(dev.autom8.runtime.TriggerOptions.get(context,it.optionsId),"name").equals(name,true)}.map {it.id}.distinct()
            dev.autom8.runtime.Scheduler.dispatch(context,"custom",mapOf("name" to name,"data" to args["data"],"from" to automation.name,"origin" to automation.id))
            mapOf("started" to targets.size)
        }
        "webhook.send"->{
            val topic=args["topic"]?.toString()?.trim().orEmpty();require(topic.matches(Regex("[A-Za-z0-9_-]{3,64}"))) {"Use a topic of letters, numbers, - and _"}
            val req=okhttp3.Request.Builder().url("https://ntfy.sh/$topic").post((args["text"]?.toString() ?: "").toRequestBody()).apply {(args["title"] as? String)?.let {header("Title",it.take(200))};(args["priority"] as? Number)?.let {header("Priority",it.toInt().coerceIn(1,5).toString())};(args["tags"] as? String)?.let {header("Tags",it)}}.build()
            okhttp3.OkHttpClient.Builder().callTimeout(20,java.util.concurrent.TimeUnit.SECONDS).build().newCall(req).execute().use {r->check(r.isSuccessful) {"ntfy.sh returned HTTP ${r.code}"};mapOf("sent" to true)}
        }
        "recordings.list"->Recorder.all(context).map {mapOf("name" to it["name"],"steps" to ((it["steps"] as? List<*>)?.size ?: (it["steps"] as? Map<*,*>)?.size ?: 0),"created" to it["created"])}
        "recordings.get"->Recorder.get(context,args["name"].toString()) ?: error("No recording called “${args["name"]}” (Settings → Screen agent)")
        "recordings.delete"->{Recorder.delete(context,args["name"].toString());null}
        // Agent skills, notes and check results, shared by every automation (namespace agentdata.<kind>).
        "agentdata.get"->context.autom8.db.get("agentdata.${kind(args["kind"])}",args["key"].toString())
        "agentdata.set"->{val k=kind(args["kind"]);if(args["value"]==null)context.autom8.db.removeValue("agentdata.$k",args["key"].toString()) else context.autom8.db.set("agentdata.$k",args["key"].toString().take(300),args["value"]);null}
        "agentdata.list"->context.autom8.db.values("agentdata.${kind(args["kind"])}").map {(k,v)->mapOf("key" to k,"value" to v)}
        "render.draw","render.scene","render.html"->{
            val png=when(name) {
                "render.draw"->Renderer.draw(context,args)
                "render.scene"->Renderer.scene(context,args)
                else->Renderer.html(context,args["html"]?.toString() ?: error("render.html needs html"),((args["width"] as? Number)?.toInt() ?: 1080),((args["height"] as? Number)?.toInt() ?: 0),(args["scale"] as? Number)?.toDouble() ?: 1.0)
            }
            val store=context.autom8.assets
            val named=(args["name"] as? String)?.takeIf {it.isNotBlank()}
            val assetName=named ?: "Render"
            store.byName(dev.autom8.data.AssetStore.identifier(assetName))?.let {if(named==null || args["replace"]!=false)store.delete(it.id)}
            store.create(assetName,"${dev.autom8.data.AssetStore.identifier(assetName).lowercase()}.png","image/png",png,"render").also {context.autom8.refreshRegistry()}.view()
        }
        "render.show"->{
            val image=args["image"]?.let {v->context.autom8.assets.resolve(registry,v).also {require(it.kind=="image") {"${it.name} is not an image"}}.let {context.autom8.assets.bytes(it)}}
            val c=RenderActivity.Content(args["title"] as? String,image,args["scene"] as? Map<*,*>,args["html"] as? String,args["markdown"] as? String)
            require(image!=null || c.scene!=null || c.html!=null || c.markdown!=null) {"Give render.show an image, scene, html or markdown"}
            RenderActivity.show(context,c,((args["wait"] as? Number)?.toInt() ?: 0).coerceIn(0,3600)) {check(dev.autom8.runtime.RuntimeControl.active[automation.id]?.get()!=true) {"Execution cancelled"}}
            mapOf("shown" to true)
        }
        "ui.background"->{
            val run=dev.autom8.runtime.LuaEngine.RunContext.run.get() ?: error("Only available while an automation runs")
            ScreenAdapter.requireEnabled()
            val session=HiddenScreen.start(context,automation.id,automation.name,run,args["keep"]==true)
            // Phone asleep: keep it dark and locked while the agent works (screenOff = false wakes the screen normally instead).
            if(args["screenOff"]!=false)HiddenScreen.screenOff(context)
            args["app"]?.let {HiddenScreen.launch(context,symbol(it));Thread.sleep(1200)}
            mapOf("display" to session.displayId,"width" to session.width,"height" to session.height)
        }
        "apps.close"->{
            val pkg=symbol(args["app"])
            require(pkg!=context.packageName) {"Autom8 can't close itself"}
            // Swipe it away from recents (with Shizuku); otherwise just leave it by going home.
            val viaShizuku=runCatching {ShizukuClient.call(context,"closeApp",mapOf("package" to pkg))}.isSuccess
            if(!viaShizuku && HiddenScreen.active()==null) ScreenAdapter.current?.perform("home")
            mapOf("closed" to viaShizuku)
        }
        "ui.signInPrompt"->ScreenAdapter.requireEnabled().signInPromptInfo()
        "ui.useSignInAlternative"->mapOf("chosen" to ScreenAdapter.requireEnabled().chooseSignInAlternative())
        "ui.waitForSignIn"->{
            // A fingerprint/face/PIN prompt is showing: tell the person (no buttons) and wait until it's gone.
            val screen=ScreenAdapter.requireEnabled()
            val seconds=((args["seconds"] as? Number)?.toInt() ?: 300).coerceIn(5,1800)
            val cancelled={check(dev.autom8.runtime.RuntimeControl.active[automation.id]?.get()!=true) {"Execution cancelled"}}
            if(screen.signInPrompt()==null) mapOf("waited" to false,"done" to true)
            else {
                AgentNotice.biometric(context,automation.name,args["app"] as? String)
                val end=System.currentTimeMillis()+seconds*1000L;var gone=0
                try {
                    while(System.currentTimeMillis()<end) {cancelled();Thread.sleep(400);if(screen.signInPrompt()==null) {if(++gone>=3)break} else gone=0}
                } finally {AgentNotice.clearBiometric(context)}
                mapOf("waited" to true,"done" to (gone>=3),"timedOut" to (gone<3))
            }
        }
        "ui.authenticate"->{
            val reason=args["reason"]?.toString()?.trim().orEmpty().ifEmpty {"Please complete the sign-in check"}.take(300)
            val seconds=((args["seconds"] as? Number)?.toInt() ?: 300).coerceIn(10,1800)
            val cancelled={check(dev.autom8.runtime.RuntimeControl.active[automation.id]?.get()!=true) {"Execution cancelled"}}
            if(HiddenScreen.active()?.automationId==automation.id) HiddenScreen.authenticate(context,reason,args["retap"] as? String,seconds,cancelled)
            else {
                // Real screen: the check is already in front of them; tell them and wait for it to finish.
                val screen=ScreenAdapter.requireEnabled()
                AgentNotice.biometric(context,automation.name,reason)
                try {
                    val end=System.currentTimeMillis()+seconds*1000L;var seen=false;var gone=0;var done=false
                    while(System.currentTimeMillis()<end) {cancelled();Thread.sleep(300);if(screen.signInPrompt()!=null) {seen=true;gone=0} else if(seen && ++gone>=4) {done=true;break}}
                    mapOf("done" to done,"timedOut" to !done)
                } finally {AgentNotice.clearBiometric(context)}
            }
        }
        "ui.typeSecret"->{
            val name=args["secret"]?.toString().orEmpty()
            val allowed=(args["allowed"] as? Map<*,*>)?.values?.map {it.toString()} ?: (args["allowed"] as? List<*>)?.map {it.toString()}
            require(allowed==null || name in allowed) {"Secret “$name” isn't one this agent may use"}
            val value=context.autom8.secrets.forScriptOrNull(name) ?: error("No secret called “$name”. Add it in Settings → Developer tools → Secrets")
            val d=hidden(automation)
            // Only into a real password box: a page that lured the agent can't have a password typed into its search field or chat.
            require(ScreenAdapter.requireEnabled().isPasswordBox((args["id"] as? Number)?.toInt(),d)) {"A saved secret can only be typed into a password box"}
            ScreenAdapter.requireEnabled().type(value,(args["id"] as? Number)?.toInt(),false,args["submit"]==true,d).let {mapOf("typed" to true,"submitted" to it["submitted"])}
        }
        "ui.askForHelp"->{
            val question=args["question"]?.toString()?.trim().orEmpty().ifEmpty {"I'm stuck. Can you help?"}.take(400)
            val seconds=((args["seconds"] as? Number)?.toInt() ?: 600).coerceIn(10,1800)
            val cancelled={check(dev.autom8.runtime.RuntimeControl.active[automation.id]?.get()!=true) {"Execution cancelled"}}
            if(HiddenScreen.active()?.automationId==automation.id) HiddenScreen.askForHelp(context,question,seconds,cancelled)
            else {
                // Real screen: ask through the normal question sheet/notification; the person can reply or do it themselves and reply "done".
                val answer=InputRequests.ask(context,automation.name,"Needs your help: $question","text",emptyList(),"Tell it what to do, or do it yourself and reply “done”",seconds*1000L,cancelled)
                mapOf("helped" to (answer!=null),"note" to answer,"timedOut" to (answer==null))
            }
        }
        "ui.foreground"->{HiddenScreen.active()?.takeIf {it.automationId==automation.id}?.let {HiddenScreen.stop(context)};null}
        "ui.elements"->{val d=hidden(automation);ScreenAdapter.requireEnabled().elements(((args["max"] as? Number)?.toInt() ?: 150).coerceIn(1,400),d,args["full"]==true)+mapOf("background" to (d!=null))}
        "ui.tapElement"->{
            val d=hidden(automation)
            // On the background screen, real touches go through Shizuku's input (proven there); on the real screen, an accessibility gesture.
            val touch: ((Int,Int,Boolean)->Unit)?=if(d!=null) {x,y,long->HiddenScreen.input(if(long)"swipe" else "tap",if(long)mapOf("x1" to x,"y1" to y,"x2" to x,"y2" to y,"ms" to 700) else mapOf("x" to x,"y" to y))} else null
            ScreenAdapter.requireEnabled().tapElement((args["id"] as Number).toInt(),args["long"]==true,touch)
        }
        "ui.type"->{val d=hidden(automation);ScreenAdapter.requireEnabled().type(args["text"].toString(),(args["id"] as? Number)?.toInt(),args["append"]==true,args["submit"]==true,d)}
        "ui.scroll"->{val d=hidden(automation);ScreenAdapter.requireEnabled().scroll(args["direction"].toString().lowercase().also {require(it in setOf("down","up","left","right")) {"direction is down, up, left or right"}},(args["id"] as? Number)?.toInt(),d)}
        "ui.swipe"->{val x1=(args["x1"] as Number).toInt();val y1=(args["y1"] as Number).toInt();val x2=(args["x2"] as Number).toInt();val y2=(args["y2"] as Number).toInt();val ms=(args["ms"] as? Number)?.toLong() ?: 300L
            if(hidden(automation)!=null) {HiddenScreen.input("swipe",mapOf("x1" to x1,"y1" to y1,"x2" to x2,"y2" to y2,"ms" to ms));mapOf("performed" to true)} else ScreenAdapter.requireEnabled().swipe(x1,y1,x2,y2,ms)}
        "ui.currentApp"->ScreenAdapter.requireEnabled().currentApp(hidden(automation))
        "ui.tap"->if(hidden(automation)!=null) {HiddenScreen.input("tap",mapOf("x" to (args["x"] as Number).toInt(),"y" to (args["y"] as Number).toInt()));mapOf("performed" to true)} else ScreenAdapter.requireEnabled().tap((args["x"] as Number).toInt(),(args["y"] as Number).toInt())
        "location.current"->{
            val f=dev.autom8.runtime.TriggerOptions.currentLocation(context) ?: error("Couldn't get a position: allow Location for Autom8 and switch Location on")
            mapOf("lat" to f.lat,"lon" to f.lon,"accuracy" to f.accuracy.toDouble(),"address" to dev.autom8.runtime.TriggerOptions.address(context,f.lat,f.lon),"place" to dev.autom8.runtime.Places.at(context,f.lat,f.lon)?.name,"ageSeconds" to f.ageMs/1000)
        }
        "location.places"->dev.autom8.runtime.Places.all(context).map {mapOf("name" to it.name,"lat" to it.lat,"lon" to it.lon,"radius" to it.radius)}
        "steps.today"->((context.autom8.db.get("engine","steps.${java.time.LocalDate.now()}") as? Number)?.toInt() ?: 0)
        "screentime.today"->dev.autom8.runtime.PhoneWatch.screenTime(context).let {t->mapOf("minutes" to t.values.sum(),"apps" to t.entries.sortedByDescending {it.value}.take(25).map {e->
            mapOf("package" to e.key,"minutes" to e.value,"name" to runCatching {context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(e.key,0)).toString()}.getOrDefault(e.key))})}
        "qr.scan"->QrScan.camera(context,((args["seconds"] as? Number)?.toInt() ?: 60).coerceIn(5,300))
        "qr.read"->QrScan.fromScreen()
        // btw.add("text", {key = …, hours = …}) and btw.add({text = …, key = …}) both work: options given as a second table land in "key".
        "btw.add"->{val k=args["key"];val o:Map<*,*> =(k as? Map<*,*>) ?: (k as? String)?.takeIf {it.trimStart().startsWith("{")}?.let {j->runCatching {org.json.JSONObject(j).let {x->x.keys().asSequence().associateWith {n->x.get(n)}}}.getOrNull()} ?: args;Btw.add(context,args["text"].toString(),o["key"]?.toString(),(o["hours"] as? Number)?.toDouble(),automation,o["open"]==true)}
        "context.now"->Btw.situation(context)
        "btw.remove"->Btw.remove(context,args["key"].toString())
        "watch.status"->dev.autom8.watch.Watch.status(context)
        "watch.vibrate"->dev.autom8.watch.Watch.vibrate(context,args)
        "watch.play"->dev.autom8.watch.WatchSounds.play(context,registry,args)
        "watch.tapTime"->dev.autom8.watch.Watch.tapTime(context,dev.autom8.watch.WatchSounds.prepareTapTime(context,registry,args),dev.autom8.data.UserAddons.owner(context.autom8.db,automation.id))
        "watch.notify"->dev.autom8.watch.Watch.notify(context,args)
        "watch.ask"->dev.autom8.watch.Watch.ask(context,args) {check(dev.autom8.runtime.RuntimeControl.active[automation.id]?.get()!=true) {"Execution cancelled"}}
        "watch.speak"->dev.autom8.watch.Watch.speak(context,args["text"].toString())
        "watch.heartRate"->dev.autom8.watch.Watch.heartRate(context) {check(dev.autom8.runtime.RuntimeControl.active[automation.id]?.get()!=true) {"Execution cancelled"}}
        "watch.find"->dev.autom8.watch.Watch.find(context)
        "btw.list"->Btw.now(context).map {mapOf("id" to it.id,"text" to it.text,"kind" to it.kind,"from" to it.from)}
        "email.list"->dev.autom8.messaging.Mail.list(context,args)
        "email.read"->dev.autom8.messaging.Mail.read(context,args["id"].toString())
        "email.send"->dev.autom8.messaging.Mail.send(context,((args["to"] as? List<*>)?.map {it.toString()} ?: (args["to"] as? Map<*,*>)?.values?.map {it.toString()} ?: args["to"].toString().split(",",";").map {it.trim()}.filter {it.isNotEmpty()}),(args["subject"] as? String).orEmpty(),args["text"].toString(),args["replyTo"] as? String)
        "email.markRead"->dev.autom8.messaging.Mail.markRead(context,args["id"].toString(),args["read"]!=false)
        "gestures.list"->dev.autom8.runtime.Gestures.all(context).map {g->
            val used=dev.autom8.runtime.TriggerSlots.all(context).filter {it.trigger=="gesture.drawn" && dev.autom8.runtime.TriggerOptions.text(dev.autom8.runtime.TriggerOptions.get(context,it.optionsId),"gesture").equals(g.name,true)}.map {it.name}.distinct()
            mapOf("name" to g.name,"shape" to dev.autom8.runtime.Gestures.shape(g.points),"usedBy" to used,"points" to g.points.map {listOf(it.first.toDouble(),it.second.toDouble())})
        }
        "gestures.save"->{
            val name=args["name"]?.toString()?.trim().orEmpty().take(40);require(name.isNotEmpty()) {"Give the gesture a name"}
            // A Lua list arrives as a map keyed 1, 2, 3… (as numbers): put it back in order.
            fun seq(v: Any?): List<Any?> = v as? List<*> ?: (v as? Map<*,*>)?.entries?.mapNotNull {e-> ((e.key as? Number)?.toDouble() ?: e.key.toString().toDoubleOrNull())?.let {it to e.value}}?.sortedBy {it.first}?.map {it.second}.orEmpty()
            val raw=seq(args["points"]).take(4000).mapNotNull {pt->
                val m=pt as? Map<*,*>
                val xy=if(m!=null && (m["x"]!=null || m["y"]!=null)) listOf(m["x"],m["y"]) else seq(pt)
                val x=xy.getOrNull(0) as? Number; val y=xy.getOrNull(1) as? Number
                if(x!=null && y!=null) x.toFloat() to y.toFloat() else null
            }
            val clash=dev.autom8.runtime.Gestures.match(context,raw)?.takeIf {!it.first.name.equals(name,true) && it.second>0.86f}
            when {
                raw.size<4 -> mapOf("ok" to false,"why" to "Draw it in one stroke first.")
                clash!=null -> mapOf("ok" to false,"why" to "That's very like your gesture “${clash.first.name}”. Draw something more different.")
                !dev.autom8.runtime.Gestures.save(context,name,raw) -> mapOf("ok" to false,"why" to "Too small: draw a bigger shape.")
                else -> {dev.autom8.runtime.Gestures.sync(context);mapOf("ok" to true,"name" to name)}
            }
        }
        "gestures.delete"->{dev.autom8.runtime.Gestures.delete(context,args["name"].toString());dev.autom8.runtime.Gestures.sync(context);mapOf("ok" to true)}
        "gestures.config"->mapOf("anywhere" to dev.autom8.runtime.Gestures.anywhereOn(context),"afterWake" to dev.autom8.runtime.Gestures.afterWakeOn(context),"handle" to dev.autom8.runtime.Gestures.handleOn(context),
            "handleSide" to dev.autom8.runtime.Gestures.handleSide(context),"handlePosition" to dev.autom8.runtime.Gestures.handlePosition(context),"padIcon" to dev.autom8.runtime.Gestures.padIcon(context),
            "anywhereError" to dev.autom8.runtime.Gestures.anywhereError,"fingerprintSwipes" to dev.autom8.system.ScreenAdapter.current?.fingerprintSwipes())
        "gestures.configure"->{
            val d=context.autom8.db
            (args["anywhere"] as? Boolean)?.let {d.set("settings","gestures.anywhere",it);dev.autom8.runtime.Gestures.syncAnywhere(context)}
            (args["afterWake"] as? Boolean)?.let {d.set("settings","gestures.afterWake",it)}
            (args["handleSide"] as? String)?.takeIf {it=="left" || it=="right"}?.let {d.set("settings","gestures.handleSide",it)}
            (args["handlePosition"] as? Number)?.let {d.set("settings","gestures.handlePosition",it.toInt().coerceIn(5,95))}
            (args["handle"] as? Boolean)?.let {d.set("settings","gestures.handle",it)}
            (args["padIcon"] as? Boolean)?.let {dev.autom8.runtime.Gestures.setPadIcon(context,it)}
            dev.autom8.runtime.Gestures.sync(context)
            mapOf("ok" to true)
        }
        "gestures.pad"->{dev.autom8.runtime.Gestures.openPad(context);null}
        "automations.setEnabled"->{
            val target=db.automation(symbol(args["automation"])) ?: error("That automation no longer exists")
            val next=target.copy(enabled=args["enabled"]==true);db.save(next);Scheduler.configure(context,next);if(!next.enabled)Scheduler.cancel(context,next.id)
            mapOf("name" to next.name,"enabled" to next.enabled)
        }
        "automations.get"->{
            val t=db.automation(symbol(args["automation"])) ?: error("That automation no longer exists")
            mapOf("name" to t.name,"enabled" to t.enabled,"trigger" to t.trigger,"options" to dev.autom8.runtime.TriggerOptions.get(context,t.id),"group" to t.group,"source" to t.source,"access" to t.grants.toList())
        }
        "automations.compose"->compose(automation,args)
        "automations.setGroup"->{
            val target=db.automation(symbol(args["automation"])) ?: error("That automation no longer exists")
            db.save(target.copy(group=args["group"]?.toString().orEmpty().trim().take(60)));mapOf("name" to target.name,"group" to args["group"])
        }
        else->error("Unsupported capability: $name")
    }
    /** automations.compose: a new automation written with AI (saved off, no access), or one changed as asked (keeps its state and access). */
    private fun compose(automation: Automation,args: Map<String,Any?>): Map<String,Any?> {
        val app=context.autom8
        val request=args["request"]?.toString()?.trim().orEmpty().take(6000);require(request.length>=3) {"Say what it should do"}
        val profile=app.integrations.preferredProfile() ?: error("Add an AI model in Autom8 under Settings → AI models first")
        val stop={dev.autom8.runtime.RuntimeControl.active[automation.id]?.get()==true}
        val targetId=args["automation"]?.let {symbol(it)}
        fun problems(d: dev.autom8.ai.AutomationComposer.Draft)=d.diagnostics.take(5).map {"line ${it.line}: ${it.message}"}
        if(targetId==null) {
            val d=dev.autom8.ai.AutomationComposer.generate(context,request,profile,false,stop)
            val a=d.automation.copy(enabled=false,grants=emptySet());db.save(a)
            if(d.description.isNotBlank())db.set("settings","description.${a.id}",d.description)
            if(d.options.isNotEmpty())dev.autom8.runtime.TriggerOptions.set(context,a.id,d.options)
            Scheduler.configure(context,a);app.refreshRegistry();dev.autom8.ui.Versions.record(app,a.id,a.source)
            return mapOf("ok" to true,"name" to a.name,"what" to d.description,"enabled" to false,"needs" to d.requestedGrants.toList(),"problems" to problems(d),
                "note" to "Saved switched off. It's switched on, and what it needs is allowed, in Autom8.")
        }
        val t=db.automation(targetId) ?: error("That automation no longer exists")
        // Rewriting another automation keeps its access and its on switch, so the person says yes first.
        if(t.id!=automation.id) {
            val who=dev.autom8.data.UserAddons.owner(db,automation.id)?.let {dev.autom8.data.UserAddons.get(db,it)?.name} ?: automation.name
            val yes=runCatching {dev.autom8.system.InputRequests.ask(context,who,"$who wants to change your automation “${t.name}”: ${request.take(200)}. Allow it?","yesno",emptyList(),null,120_000) {if(stop())error("Stopped")}==true}.getOrDefault(false)
            require(yes) {"Not changed: changing “${t.name}” wasn't allowed"}
        }
        val before=dev.autom8.runtime.TriggerOptions.get(context,t.id)
        val d=dev.autom8.ai.AutomationComposer.change(context,t,before,request,profile,stop)
        if(d.diagnostics.isNotEmpty())return mapOf("ok" to false,"name" to t.name,"problems" to problems(d),"note" to "Nothing was changed: the new version had problems.")
        dev.autom8.ui.Versions.record(app,t.id,t.source)
        val next=d.automation.copy(id=t.id,enabled=t.enabled,grants=t.grants)
        db.save(next);if(d.options!=before)dev.autom8.runtime.TriggerOptions.set(context,t.id,d.options)
        Scheduler.configure(context,next);app.refreshRegistry();dev.autom8.ui.Versions.record(app,t.id,next.source)
        val needs=d.requestedGrants-t.grants
        return mapOf("ok" to true,"name" to next.name,"changed" to d.changed,"needs" to needs.toList(),
            "note" to if(needs.isEmpty())"Saved. The old version is in its Version history." else "Saved, but the new steps need access it doesn't have yet (allowed in Autom8), so they'll fail until then.")
    }
    private fun notifyData(payload:Map<String,Any?>) {if(db===context.autom8.db)Scheduler.dispatch(context,"data.changed",payload)}
    private fun Double?.orZero()=this ?: 0.0
}

private fun healthMap(d: dev.autom8.health.Health.Day): Map<String, Any?> = mapOf("date" to d.date,"steps" to d.steps,"calories" to d.calories,"distanceKm" to d.distanceKm,"floors" to d.floors,"resting" to d.resting,
    "hrMin" to d.hrMin,"hrMax" to d.hrMax,"hrAvg" to d.hrAvg,"hrLast" to d.hrLast,"sleepMinutes" to d.sleepMinutes,"workoutMinutes" to d.workoutMinutes,"hourly" to d.hourly,"sleepStages" to d.stages,
    "bloodOxygen" to d.spo2,"bloodOxygenLowest" to d.spo2Min,"stress" to d.stress)+d.more
