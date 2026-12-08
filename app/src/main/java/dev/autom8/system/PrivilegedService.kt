package dev.autom8.system

import android.os.Process
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Fixed operations only. No caller-supplied shell source, executable path or arbitrary settings keys. */
class PrivilegedService: IPrivileged.Stub() {
    private fun command(vararg args: String): String = commandMax(16000, *args)
    private fun commandMax(max: Int, vararg args: String): String {
        val process=ProcessBuilder(args.toList()).redirectErrorStream(true).start()
        val output=StringBuilder()
        val reader=thread {process.inputStream.bufferedReader().useLines {lines->lines.forEach {line->if(output.length<max)synchronized(output) {output.appendLine(line.take(max-output.length))}}}}
        if(!process.waitFor(8,TimeUnit.SECONDS)) {process.destroyForcibly();reader.join(500);error("System operation timed out")}
        reader.join(1000);check(process.exitValue()==0) {output.toString().ifBlank {"System command failed (${process.exitValue()})"}}
        return output.toString().trim()
    }
    override fun perform(operation: String,arguments: String): String {
        return try {
            check(Process.myUid()==2000) {"Only non-root Shizuku shell mode is supported"}
            require(arguments.length<4096)
            val a=JSONObject(arguments)
            val value: Any=when(operation) {
                "identity"->JSONObject().put("uid",Process.myUid()).put("pid",Process.myPid()).put("sdk",android.os.Build.VERSION.SDK_INT)
                "getSetting"->{val parts=SystemSettings.setting(a.getString("setting"));command("/system/bin/settings","get",parts.first,parts.second)}
                "setSetting"->{val id=a.getString("setting");val value=a.getInt("value");SystemSettings.validate(id,value);val parts=SystemSettings.setting(id);command("/system/bin/settings","put",parts.first,parts.second,value.toString());val actual=command("/system/bin/settings","get",parts.first,parts.second);check(actual==value.toString()) {"Android did not apply the setting"};JSONObject().put("verified",true).put("value",value)}
                "setWiFi"->{val enabled=a.getBoolean("enabled");command("/system/bin/svc","wifi",if(enabled)"enable" else "disable");var status="";val deadline=System.nanoTime()+8_000_000_000L;while(System.nanoTime()<deadline) {status=command("/system/bin/cmd","wifi","status");if(status.contains(if(enabled)"Wifi is enabled" else "Wifi is disabled",true))break;Thread.sleep(100)};val verified=status.contains(if(enabled)"Wifi is enabled" else "Wifi is disabled",true);check(verified) {"Wi-Fi command accepted but requested state could not be verified: $status"};JSONObject().put("enabled",enabled).put("verified",true)}
                "setBluetooth"->{command("/system/bin/svc","bluetooth",if(a.getBoolean("enabled"))"enable" else "disable");JSONObject().put("requested",true)}
                "launchApp"->{val component=a.getString("component");require(component.matches(Regex("[A-Za-z][A-Za-z0-9_.]*/[A-Za-z_.][A-Za-z0-9_.$]*")));val output=command("/system/bin/am","start","-W","--user","0","-n",component);check(!output.contains("Error:",true)) {output};JSONObject().put("requested",true).put("component",component)}
                // Screen-off runs: switch the physical panel off/on while the phone stays awake (the hidden screen keeps working).
                // Lets Autom8 keep its own accessibility service connected (re-enable it after Android drops it).
                // Calling it back from the dialer, and saving it as a contact.
                "grantSecureSettings"->{command("/system/bin/pm","grant","dev.autom8","android.permission.WRITE_SECURE_SETTINGS");JSONObject().put("granted",true)}
                "setPanel"->{Panel.set(a.getBoolean("on"));JSONObject().put("on",a.getBoolean("on"))}
                // Animation speed (window, transition, animator) for faster background runs; values 0–10.
                "animations"->{
                    listOf("window" to "window_animation_scale","transition" to "transition_animation_scale","animator" to "animator_duration_scale").forEach {(k,key)->
                        if(a.has(k)) {val v=a.getDouble(k);require(v in 0.0..10.0);command("/system/bin/settings","put","global",key,v.toString())}
                    }
                    JSONObject().put("set",true)
                }
                "clipboard"->{
                    val clip=clipboard.primaryClip
                    val text=if(clip!=null && clip.itemCount>0)clip.getItemAt(0).text?.toString() ?: clip.getItemAt(0).uri?.toString() else null
                    JSONObject().put("text",text ?: JSONObject.NULL)
                }
                "sleep"->{command("/system/bin/input","keyevent","KEYCODE_SLEEP");JSONObject().put("asleep",true)}
                "wake"->{command("/system/bin/input","keyevent","KEYCODE_WAKEUP");JSONObject().put("awake",true)}
                // "Someone's still here": resets the screen timeout, as a touch would, without touching anything. (A screen wake lock
                // from an app that isn't on screen is switched off by the phone after a second or two, and the lock screen's own
                // timeout is six seconds.) Falls back to a key that does nothing.
                "poke"->{
                    val direct=runCatching {
                        val binder=Class.forName("android.os.ServiceManager").getMethod("getService",String::class.java).invoke(null,"power") as android.os.IBinder
                        val pm=Class.forName("android.os.IPowerManager\$Stub").getMethod("asInterface",android.os.IBinder::class.java).invoke(null,binder)!!
                        val m=pm.javaClass.methods.first {it.name=="userActivity"};val now=android.os.SystemClock.uptimeMillis()
                        when(m.parameterTypes.size) {4->m.invoke(pm,0,now,0,0);3->m.invoke(pm,now,0,0);else->error("unknown userActivity")}
                    }
                    if(direct.isFailure)command("/system/bin/input","keyevent","59")
                    JSONObject().put("poked",true).put("direct",direct.isSuccess).put("why",direct.exceptionOrNull()?.let {(it.cause ?: it).toString().take(120)} ?: "")
                }
                // Finger strokes anywhere on the screen, read from the touch panel itself (for gestures without a handle).
                "touchStart"->{Touches.start();JSONObject().put("device",Touches.device).put("maxX",Touches.maxX).put("maxY",Touches.maxY)}
                "touchPoll"->{
                    // With "wait", the answer is held until a stroke is finished (or that long has passed): the app asks a few times a minute instead of three times a second.
                    val wait=a.optLong("wait",0).coerceIn(0,5000)
                    val strokes=Touches.take(wait)
                    JSONObject().put("strokes",org.json.JSONArray(strokes)).put("maxX",Touches.maxX).put("maxY",Touches.maxY).put("alive",Touches.alive()).put("waited",wait>0)
                }
                "touchStop"->{Touches.stop();JSONObject().put("stopped",true)}
                "closeApp"->{
                    val pkg=a.getString("package");require(pkg.matches(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")) && pkg!="dev.autom8")
                    val list=commandMax(400_000,"/system/bin/am","stack","list")
                    // Each "RootTask id=N … displayId=D" is followed by its tasks; remove the root tasks that hold this app.
                    val ids=Regex("RootTask id=(\\d+)[\\s\\S]*?(?=RootTask id=|\\z)").findAll(list).filter {it.value.contains(" $pkg/") || it.value.contains(": $pkg/")}.map {it.groupValues[1]}.toList()
                    ids.forEach {runCatching {command("/system/bin/am","stack","remove",it)}}
                    JSONObject().put("closed",ids.size)
                }
                "forceStop"->{val pkg=a.getString("package");require(pkg.matches(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")) && pkg!="dev.autom8" && pkg!="android");command("/system/bin/am","force-stop","--user","0",pkg);JSONObject().put("requested",true)}
                else->error("Unsupported privileged operation")
            }
            JSONObject().put("value",value).toString()
        } catch(e: Exception) {JSONObject().put("error",e.message ?: "Privileged operation failed").toString()}
    }
    // ------------------------------------------------------------ Hidden displays (screen agent in the background)

    private val displays=java.util.concurrent.ConcurrentHashMap<Int,android.hardware.display.VirtualDisplay>()
    /** The system's context, speaking as the shell (which is who Shizuku runs this as). */
    private val shell: android.content.Context by lazy {
        if(android.os.Looper.getMainLooper()==null)android.os.Looper.prepareMainLooper()
        val at=Class.forName("android.app.ActivityThread")
        val thread=at.getMethod("currentActivityThread").invoke(null) ?: at.getMethod("systemMain").invoke(null)
        val system=at.getMethod("getSystemContext").invoke(thread) as android.content.Context
        object: android.content.ContextWrapper(system) {
            override fun getPackageName()="com.android.shell"
            override fun getOpPackageName()="com.android.shell"
            override fun getApplicationContext()=this
        }
    }
    private val displayManager by lazy {
        android.hardware.display.DisplayManager::class.java.getDeclaredConstructor(android.content.Context::class.java).apply {isAccessible=true}.newInstance(shell)
    }
    /** The clipboard as the shell sees it (Android lets the shell read it in the background; apps can't). */
    private val clipboard by lazy {
        android.content.ClipboardManager::class.java.getDeclaredConstructor(android.content.Context::class.java,android.os.Handler::class.java).apply {isAccessible=true}
            .newInstance(shell,android.os.Handler(android.os.Looper.getMainLooper()))
    }
    override fun createDisplay(surface: android.view.Surface,width: Int,height: Int,dpi: Int): Int {
        check(Process.myUid()==2000) {"Only non-root Shizuku shell mode is supported"}
        require(width in 200..4000 && height in 200..4000 && dpi in 100..800)
        // Public (so accessibility can read it), trusted, kept unlocked while the phone is locked, with its own focus so it never steals the real screen's input.
        val flags=1 or 8 or (1 shl 6) or (1 shl 8) or (1 shl 10) or (1 shl 11) or (1 shl 12) or (1 shl 13) or (1 shl 14)
        val vd=displayManager.createVirtualDisplay("Autom8 agent",width,height,dpi,surface,flags)
        val id=vd.display.displayId;displays[id]=vd
        // No on-screen keyboard for the hidden screen (otherwise Android shows it on the real one); text goes in through accessibility.
        runCatching {
            val binder=Class.forName("android.os.ServiceManager").getMethod("getService",String::class.java).invoke(null,"window") as android.os.IBinder
            val wm=Class.forName("android.view.IWindowManager\$Stub").getMethod("asInterface",android.os.IBinder::class.java).invoke(null,binder)
            wm.javaClass.getMethod("setDisplayImePolicy",Int::class.javaPrimitiveType,Int::class.javaPrimitiveType).invoke(wm,id,2 /* DISPLAY_IME_POLICY_HIDE */)
        }.onFailure {android.util.Log.w("Autom8Privileged","Couldn't hide the keyboard on display $id: $it")}
        return id
    }
    /** Every root task with the display it's on and the task ids inside it. */
    private fun rootTasks(): List<Triple<String,Int,List<String>>> = Regex("RootTask id=(\\d+)[^\\n]*displayId=(\\d+)\\b[\\s\\S]*?(?=RootTask id=|\\z)").findAll(commandMax(400_000,"/system/bin/am","stack","list"))
        .map {m->Triple(m.groupValues[1],m.groupValues[2].toInt(),Regex("taskId=(\\d+):").findAll(m.value).map {it.groupValues[1]}.toList())}.toList()
    override fun releaseDisplay(displayId: Int) {
        // Close the apps on it first, so nothing is left behind (like swiping them away), then remove the display.
        val mine=runCatching {rootTasks().filter {it.second==displayId}}.getOrDefault(emptyList())
        mine.forEach {runCatching {command("/system/bin/am","stack","remove",it.first)}}
        displays.remove(displayId)?.release()
        // Anything that survived is moved to the real screen when the display goes away (and would sit in Recents): close it there.
        runCatching {
            val ids=(mine.map {it.first}+mine.flatMap {it.third}).toSet()
            if(ids.isNotEmpty()) repeat(2) {
                Thread.sleep(350)
                rootTasks().filter {it.first in ids || it.third.any {t->t in ids}}.forEach {runCatching {command("/system/bin/am","stack","remove",it.first)}}
            }
        }.onFailure {android.util.Log.w("Autom8Privileged","Couldn't sweep tasks from display $displayId: $it")}
    }
    override fun displayInput(displayId: Int,operation: String,arguments: String): String = try {
        check(displays.containsKey(displayId)) {"That hidden display isn't open"}
        require(arguments.length<8192)
        val a=JSONObject(arguments);val d=displayId.toString()
        fun n(k: String)=a.getInt(k).also {require(it in 0..10000)}.toString()
        when(operation) {
            "tap"->command("/system/bin/input","-d",d,"tap",n("x"),n("y"))
            "swipe"->command("/system/bin/input","-d",d,"swipe",n("x1"),n("y1"),n("x2"),n("y2"),n("ms"))
            "text"->{val t=a.getString("text");require(t.length<=2000 && t.all {it.code in 32..126}) {"Only plain ASCII can be typed this way"};command("/system/bin/input","-d",d,"text",t.replace(" ","%s"))}
            "key"->{val k=a.getString("key");require(k in setOf("BACK","HOME","ENTER","DEL","TAB","APP_SWITCH","DPAD_DOWN","DPAD_UP","ESCAPE","SEARCH","MOVE_END")) {"Key not allowed"};command("/system/bin/input","-d",d,"keyevent","KEYCODE_$k")}
            // Move the app on the hidden display to the real screen (for a fingerprint/face check) and back again.
            "toScreen"->{
                val list=commandMax(400_000,"/system/bin/am","stack","list")
                val task=Regex("RootTask id=(\\d+)[^\\n]*displayId=$d\\b").find(list)?.groupValues?.get(1) ?: error("No app is open on the background screen")
                command("/system/bin/am","display","move-stack",task,"0")
                return JSONObject().put("value",JSONObject().put("task",task.toInt())).toString()
            }
            "toBackground"->{val task=a.getInt("task");command("/system/bin/am","display","move-stack",task.toString(),d)}
            // Opens a link in one app on this screen (a WhatsApp "send to" link, say).
            "view"->{val uri=a.getString("uri");val pkg=a.getString("package");require(pkg.matches(Regex("[A-Za-z][A-Za-z0-9_.]*")) && uri.startsWith("https://") && !uri.contains(' '))
                val out=command("/system/bin/am","start","--display",d,"--user","0","-a","android.intent.action.VIEW","-d",uri,"-p",pkg);check(!out.contains("Error:",true)) {out}}
            "launch"->{val c=a.getString("component");require(c.matches(Regex("[A-Za-z][A-Za-z0-9_.]*/[A-Za-z_.][A-Za-z0-9_.$]*")));val out=command("/system/bin/am","start","--display",d,"--user","0","-n",c);check(!out.contains("Error:",true)) {out}}
            else->error("Unsupported display operation")
        }
        JSONObject().put("value",true).toString()
    } catch(e: Exception) {JSONObject().put("error",e.message ?: "Display operation failed").toString()}
    override fun destroy() {displays.values.forEach {runCatching {it.release()}};kotlin.system.exitProcess(0)}
}
/**
 * Reads the touch panel's own events (the shell may; apps may not) and keeps each finished one-finger stroke as a list
 * of points in the panel's units. Nothing is blocked or altered: whatever is under the finger still gets the touch.
 */
object Touches {
    @Volatile var device: String = ""; @Volatile var maxX = 4095; @Volatile var maxY = 4095
    @Volatile private var reader: Thread? = null
    @Volatile private var capturing = false
    private val done = java.util.concurrent.ConcurrentLinkedQueue<org.json.JSONArray>()
    fun alive() = reader?.isAlive == true
    private val arrived = Object()
    fun take(waitMs: Long = 0): List<org.json.JSONArray> {
        if (waitMs > 0 && done.isEmpty()) synchronized(arrived) { if (done.isEmpty() && capturing) runCatching { arrived.wait(waitMs) } }
        val out = ArrayList<org.json.JSONArray>(); while (true) out += done.poll() ?: break; return out
    }
    /** Stops keeping strokes (the reader stays parked on the device, costing nothing until the next start). */
    fun stop() { capturing = false; done.clear(); synchronized(arrived) { arrived.notifyAll() } }
    @Synchronized fun start() {
        capturing = true
        if (alive()) return
        // The touchscreen among the input devices, and the range of its coordinates.
        val list = ProcessBuilder("/system/bin/getevent", "-lp").redirectErrorStream(true).start().inputStream.bufferedReader().readText()
        val blocks = list.split("add device").drop(1)
        val block = blocks.firstOrNull { it.contains("\"sec_touchscreen\"") } ?: blocks.firstOrNull { it.contains("ABS_MT_POSITION_X") && it.contains("INPUT_PROP_DIRECT") && !it.contains("pen", true) } ?: error("No touchscreen found")
        device = Regex("(/dev/input/event\\d+)").find(block)?.value ?: error("No touchscreen device")
        Regex("ABS_MT_POSITION_X[^\\n]*max (\\d+)").find(block)?.let { maxX = it.groupValues[1].toInt() }
        Regex("ABS_MT_POSITION_Y[^\\n]*max (\\d+)").find(block)?.let { maxY = it.groupValues[1].toInt() }
        val input = java.io.FileInputStream(device)       // the kernel's own event records: no buffering in between
        reader = thread(isDaemon = true, name = "touches") {
            // struct input_event on 64-bit: 16 bytes of time, then type (u16), code (u16), value (s32), little-endian.
            val record = ByteArray(24); val bb = java.nio.ByteBuffer.wrap(record).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            var slot = 0; var down = false; var many = false; var x = -1; var y = -1
            var points = org.json.JSONArray(); var started = 0L
            runCatching { input.use { while (true) {
                var got = 0; while (got < 24) { val n = it.read(record, got, 24 - got); if (n < 0) return@use; got += n }
                val type = bb.getShort(16).toInt() and 0xFFFF; val code = bb.getShort(18).toInt() and 0xFFFF; val value = bb.getInt(20)
                if (type == 3) when (code) {
                    0x2f -> { slot = value; if (slot > 0) many = true }                                  // ABS_MT_SLOT
                    0x39 -> if (value == -1) {                                                           // ABS_MT_TRACKING_ID: finger lifted
                        if (slot == 0 && down) {
                            down = false
                            val ms = System.currentTimeMillis() - started
                            if (capturing && !many && points.length() >= 8 && ms in 200..5000) { done += points; while (done.size > 12) done.poll(); synchronized(arrived) { arrived.notifyAll() } }
                            points = org.json.JSONArray(); many = false
                        }
                    } else if (slot == 0) { down = true; many = false; points = org.json.JSONArray(); started = System.currentTimeMillis(); x = -1; y = -1 } else many = true
                    0x35 -> if (slot == 0) x = value                                                    // ABS_MT_POSITION_X
                    0x36 -> if (slot == 0) y = value                                                    // ABS_MT_POSITION_Y
                } else if (type == 0 && code == 0) {                                                      // SYN_REPORT: one complete sample
                    if (capturing && down && !many && x >= 0 && y >= 0 && points.length() < 800) points.put(org.json.JSONArray().put(x).put(y))
                }
            } } }
        }
    }
}

/** Physical display power without sleeping the phone (SurfaceControl.setDisplayPowerMode; 0 = off, 2 = normal). */
object Panel {
    // This runs in Shizuku's shell process (not the app), where the hidden-API list doesn't apply.
    @delegate:android.annotation.SuppressLint("BlockedPrivateApi")
    private val token: android.os.IBinder by lazy {
        val cl=dalvik.system.PathClassLoader("/system/framework/services.jar",ClassLoader.getSystemClassLoader())
        val dc=cl.loadClass("com.android.server.display.DisplayControl")
        Runtime::class.java.getDeclaredMethod("loadLibrary0",Class::class.java,String::class.java).apply {isAccessible=true}.invoke(Runtime.getRuntime(),dc,"android_servers")
        val ids=dc.getMethod("getPhysicalDisplayIds").invoke(null) as LongArray
        dc.getMethod("getPhysicalDisplayToken",Long::class.javaPrimitiveType).invoke(null,ids[0]) as android.os.IBinder
    }
    fun set(on: Boolean) {Class.forName("android.view.SurfaceControl").getMethod("setDisplayPowerMode",android.os.IBinder::class.java,Int::class.javaPrimitiveType).invoke(null,token,if(on)2 else 0)}
}

object SystemSettings {
    fun setting(id: String): Pair<String,String> {require(id in setOf("system:screen_brightness","system:screen_off_timeout","system:accelerometer_rotation","global:airplane_mode_on")) {"Unknown system setting"};return id.substringBefore(':') to id.substringAfter(':')}
    fun validate(id: String,value: Int) {
        setting(id)
        require(when(id) {"system:screen_brightness"->value in 0..255;"system:screen_off_timeout"->value in 1000..1800000;"system:accelerometer_rotation"->value in 0..1;else->false}) {"Unsupported value or read-only setting"}
    }
}
