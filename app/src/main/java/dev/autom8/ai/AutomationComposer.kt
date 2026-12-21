package dev.autom8.ai

import android.content.Context
import dev.autom8.autom8
import dev.autom8.core.*
import dev.autom8.data.*
import dev.autom8.runtime.LuaEngine
import dev.autom8.workflow.LuaSyntax
import org.json.JSONObject

/**
 * Builds an automation from a description. The model gets the real SDK (every function's exact call shape, the values
 * it may use, each trigger's settings and event fields), and its draft is checked (Lua syntax, unknown functions and
 * values, wrong argument names) and sent back to be fixed before anyone sees it.
 */
object AutomationComposer {
    /** options: the trigger's settings (time and days, place, interval…), as TriggerOptions stores them. */
    data class Draft(val automation:Automation,val diagnostics:List<Diagnostic>,val requestedGrants:Set<String>,val options:Map<String,Any?> = emptyMap(),val description:String="",/** For a change to an existing automation: what was changed, in one sentence. */val changed:String="")

    /** What `event` holds for each trigger (besides event.time). */
    val EventFields = mapOf(
        "manual" to "input (what the caller passed, may be nil)",
        "notification.received" to "app (apps.X or nil), package, title, text, key (for notifications.reply / press / dismiss), actions (button labels), canReply",
        "messages.received" to "text, sender, conversation, app, isGroup, canReply, messageId",
        "battery.changed" to "percent", "wifi.connected" to "ssid", "wifi.disconnected" to "ssid", "bluetooth.connected" to "device, address, kind", "bluetooth.disconnected" to "device, address, kind", "bluetooth.battery" to "device, address, kind, percent, before",
        "headphones.connected" to "device", "headphones.disconnected" to "device", "location.enter" to "place, distance, lat, lon", "location.exit" to "place, distance, lat, lon",
        "call.ended" to "missed (boolean), number (who called, if call log access is on), name (their contact name or empty), seconds (how long it lasted)", "app.foreground" to "app, package", "app.closed" to "app, package", "app.used" to "app, package, minutes", "voice.command" to "text, source",
        "webhook" to "text, title, topic", "custom" to "name, data", "nfc.tag" to "tag", "screen.text" to "text, package", "calendar.before" to "title, start (ms), event", "calendar.start" to "title, start (ms), event",
        "time.daily" to "time", "interval" to "every (minutes)", "data.changed" to "key, origin", "gesture.drawn" to "gesture (its name), score", "clipboard.changed" to "text", "qr.scanned" to "text", "share.received" to "text, url, subject, uri, type, from", "email.received" to "id, from, fromAddress, subject, text, time",
        "steps.goal" to "steps, goal", "screentime.limit" to "minutes, limit, app (if it's for one app)", "car.parked" to "lat, lon, device", "flashlight.on" to "on", "flashlight.off" to "on", "camera.inUse" to "inUse, camera", "camera.released" to "inUse, camera",
        "notification.words" to "app, package, title, text, key, canReply, word (the one that matched)",
        "notification.removed" to "app, package, title, key, category, ongoing",
        "media.changed" to "change (track, playing, paused, stopped, jumped, art), title, artist, album, app, appName, playing, position, duration, at (ms), canSeek")

    private const val OPTIONS = """Trigger settings ("options"), only for these triggers (others: {}):
- time.daily {time: "07:00", days: [1,2,3,4,5]}  (1 = Monday; leave days out for every day)
- interval {every: 30, unit: "minutes" | "hours" | "days"}
- location.enter / location.exit {place: "<one of the saved places>"}
- wifi.connected / wifi.disconnected {ssid: "name"}    - bluetooth.connected / bluetooth.disconnected {device: "name contains"}    - bluetooth.battery {device, below: 20}
- calendar.before {minutes: 30, match: "words in the title"}    - calendar.start {match}
- sun.rise / sun.set {offset: minutes after (negative = before)}
- app.closed {app: "package"}    - app.used {app: "package", minutes: 20}
- notification.words {words: "comma, separated", app: "the app's name (optional)"}  (a notification containing any of the words)
- notification.received {app: "the app's name (optional)", words: "optional"}  (any notification, optionally filtered)
- screen.text {text: "Delivered", app: "package (optional)"}
- screentime.limit {minutes: 120, app: "package (optional, else all apps)"}    - steps.goal {steps: 8000}
  sharing: share.received (no options; runs when the user shares text, a link or a picture to Autom8 from another app)
- car.parked {device: "the car's Bluetooth name contains"}
- gesture.drawn {gesture: "the gesture's name"}    - custom {name: "Trigger name"}"""

    private fun shape(c:Capability):String {
        fun ps()=c.parameters.joinToString {"${it.name}${if(it.required)"" else "?"}: ${it.type.removePrefix("symbol:")}"}
        return if(c.positional || c.parameters.isEmpty()) "${c.path}(${ps()})" else "${c.path}({${ps()}})"
    }

    /** The SDK as the model sees it: the functions that matter for this request in full, the rest as one line each. */
    private fun reference(registry:Registry,words:List<String>,big:Boolean):String {
        fun score(c:Capability)=words.count {it in (c.path+" "+c.description).lowercase()}*2+(if(c.path in setOf("notifications.post","tts.speak","device.state","log.info","ai.chat"))1 else 0)
        val caps=registry.capabilities().filter {it.path!="events.on" && it.path!="events.current"}.sortedByDescending {score(it)}
        val full=caps.take(if(big)45 else 14)
        val rest=if(big)caps.drop(45) else emptyList()
        val namespaces=(full+rest).flatMap {it.parameters}.filter {it.type.startsWith("symbol:")}.map {it.type.removePrefix("symbol:")}.toSet()-setOf("apps","assets","automations","chats","people","endpoints","data.keys")
        val values=namespaces.sorted().mapNotNull {ns->registry.symbols().filter {it.path.substringBeforeLast('.')==ns && it.available}.take(40).joinToString {it.path}.ifEmpty {null}}.joinToString("\n")
        val apps=registry.symbols().filter {it.path.startsWith("apps.") && it.available && it.path.count {c->c=='.'}==1}.let {all->
            (all.filter {s->words.any {w->w.length>3 && (s.path+" "+s.description).lowercase().contains(w)}}.take(12)+all.take(0)).distinct().joinToString {"${it.path} (${it.description})"}}
        val dataKeys=registry.symbols().filter {it.path.startsWith("data.keys.")}.take(30).joinToString {it.path}
        return buildString {
            append("FUNCTIONS (exact call shapes; ? = optional):\n")
            full.forEach {c->append(shape(c)).append(" → ").append(c.returns).append("   -- ").append(c.description.take(if(big)220 else 90)).append('\n');if(big && c.example.isNotBlank())append("   e.g. ").append(c.example.replace("\n","; ").take(200)).append('\n')}
            if(rest.isNotEmpty()) {append("\nOTHER FUNCTIONS:\n");rest.forEach {c->append(shape(c)).append("  -- ").append(c.description.take(70)).append('\n')}}
            if(values.isNotBlank())append("\nVALUES (write them exactly like this, never as strings):\n").append(values).append('\n')
            if(apps.isNotBlank())append("\nAPPS that match: ").append(apps).append('\n')
            append("Any other app: apps.resolve(\"its name\").app gives the app value.\n")
            if(dataKeys.isNotBlank())append("Shared values (data.get({key = …})): ").append(dataKeys).append('\n')
        }
    }

    private fun rules(context:Context,registry:Registry):String {
        val triggers=registry.symbols().filter {it.path.startsWith("events.types.")}.map {it.canonical}.filter {it!="scheduled" && it!=dev.autom8.runtime.Modules.TRIGGER}
        val groups=context.autom8.db.automations().map {it.group}.filter {it.isNotBlank()}.distinct()
        return """You write automations for Autom8, an Android automation app. Scripts are Lua 5.4 in a sandbox.

Reply with ONE JSON object and nothing else:
{"name": "short name", "description": "one sentence: what it does and when", "trigger": "<trigger id>", "options": {…}, "group": "a group name or \"\"", "source": "<the Lua script>"}

HOW SCRIPTS WORK
- The whole script runs from top to bottom each time the trigger fires. Do NOT use events.on or define a main function; just write the steps.
- The trigger's details are in the table `event` (fields below). Check them with plain if statements.
- SDK functions written as name({…}) take ONE table of named values: tts.speak({text = "Hello"}), notifications.post({title = "Hi", message = "There"}). Functions written as name(a, b) take plain values: log.info("text"), storage.set("key", 5).
- Only call functions listed below, with exactly those argument names. Never invent a function or an argument.
- Values such as audio.Stream.Music or apps.Spotify are written exactly as listed, never in quotes.
- `return something` at the end makes that the automation's result (shown in Activity, and given back to whatever ran it).
- wait(seconds) pauses. Text joins with .. and may contain {expressions}: "Battery is {device.battery().percent}%".
- device.state() tells you what the phone is doing (flashlight, wifi, bluetooth, screenOn, locked, ringer, volume, battery, charging, headphones, app…). device.flashlight({}) with no value toggles the torch.
- No os, io, require or load. No comments explaining the obvious. Keep it short and correct.

TRIGGERS (use the id): ${triggers.joinToString()}
`event` fields: ${EventFields.entries.joinToString("; ") {"${it.key}: ${it.value}"}}
$OPTIONS
Saved places: ${dev.autom8.runtime.Places.all(context).joinToString {it.name}.ifEmpty {"none yet"}}.
Gestures saved: ${dev.autom8.runtime.Gestures.names(context).joinToString().ifEmpty {"none yet"}}.
Existing groups: ${groups.joinToString().ifEmpty {"none"}} (use one if it clearly fits, else "" or a new short name).

RULES FOR THE TRIGGER
- "trigger" is "manual" unless the description says WHEN it should happen (a time, an event, "when…", "whenever…", "every…"). "Toggle the flashlight" is manual.
- "options" narrows WHEN the trigger fires and uses ONLY the keys listed for that trigger. Never put event fields (title, text, key…) or made-up keys in options.
- Filter by app or words with options (notification.words {words, app}), not by comparing event.app or event.text to a name in the script.

EXAMPLES
"Toggle the flashlight" →
{"name": "Flashlight toggle", "description": "Turns the torch on if it's off and off if it's on.", "trigger": "manual", "options": {}, "group": "", "source": "device.flashlight({})"}
"When a notification from Amazon says delivered, say it out loud" →
{"name": "Read Amazon deliveries", "description": "Reads out Amazon notifications that mention a delivery.", "trigger": "notification.words", "options": {"words": "delivered", "app": "Amazon"}, "group": "", "source": "tts.speak({text = event.title .. \". \" .. event.text})"}
"Every weekday at 9am set the ringer to vibrate" →
{"name": "Vibrate at work", "description": "Puts the phone on vibrate at 9:00 on weekdays.", "trigger": "time.daily", "options": {"time": "09:00", "days": [1, 2, 3, 4, 5]}, "group": "", "source": "audio.setRinger({mode = audio.Ringer.Vibrate})"}

To speak: tts.speak."""
    }

    /**
     * Writing correct code against an SDK is beyond the smallest models: with a Gemini key whose profile is a "lite"
     * model, the builder uses a full Flash model on the same key (and goes back to the profile's own if that's refused).
     */
    private fun builderProfiles(p:AiProfile):List<AiProfile> =
        if(p.url.contains("generativelanguage") && p.model.contains("lite",true)) listOf(p.copy(model="gemini-3.8-flash"),p.copy(model="gemini-3.5-flash"),p) else listOf(p)
    private fun ask(context:Context,p:AiProfile,messages:List<Map<String,String>>,big:Boolean,cancelled:()->Boolean,deadline:Long):String {
        var last:Exception?=null
        // The chosen model first (upgraded if it's a "lite" one), then the other cloud models that are set up.
        val others=if(big)context.autom8.integrations.profiles().filter {it.enabled && it.id!=p.id} else emptyList()
        for(candidate in builderProfiles(p)+others) {
            try {
                val r=AiClient(context).apply {roomy=big}.chat(candidate,messages,if(big)6000 else 800,0.1,cancelled,deadline)
                // Rate limited and answered by a small on-device model instead: not good enough to write a script; try the next one.
                if(big && r["fellBack"]==true) {last=IllegalStateException("${candidate.name} is out of quota or rate limited (${r["fallbackWhy"].toString().take(90)})");android.util.Log.w("Autom8Builder","${candidate.model} was rate limited");continue}
                android.util.Log.i("Autom8Builder","written by ${r["model"] ?: candidate.model}")
                return r.getValue("text").toString()
            } catch(e:Exception) {
                last=e;android.util.Log.w("Autom8Builder","${candidate.model}: ${e.message?.take(160)}")
                if(cancelled())throw e
            }
        }
        throw IllegalStateException("No AI model could write it just now (${last?.message?.take(120) ?: "none answered"}). Try again in a minute, or pick another model.")
    }

    private fun parse(text:String):JSONObject {
        val t=text.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        return runCatching {JSONObject(t)}.getOrElse {JSONObject(Regex("\\{[\\s\\S]*\\}").find(t)?.value ?: error("The AI didn't return an automation. Try describing it differently."))}
    }

    /**
     * Changes an existing automation as asked ("also turn on Bluetooth", "not on weekends", "remove the text"): the
     * whole automation comes back, checked like a new one, with what was changed. Nothing is saved here.
     */
    fun change(context:Context,a:Automation,options:Map<String,Any?>,request:String,profile:AiProfile,cancelled:()->Boolean={false},progress:(String)->Unit={}):Draft =
        generate(context,request,profile,needle=false,cancelled=cancelled,existing=a,existingOptions=options,progress=progress)

    /** True for models that run on the phone (downloaded ones and Gemini Nano). */
    fun onDevice(p:AiProfile?)=p!=null && (p.kind=="local" || p.kind=="gemini-nano" || p.id==IntelligenceApi.NANO.id)

    /** The model behind an on-device profile, for [LocalComposer] and [LocalEdit]: a grammar where the engine can follow one. */
    fun deviceModel(context:Context,p:AiProfile,cancelled:()->Boolean,deadline:Long):LocalComposer.Model {
        val bundle=if(p.model.endsWith(".gguf") || p.model.startsWith("qwen2.5-0.5b"))"chat" else p.model
        return LocalComposer.Model {messages,grammar,max->
            if(cancelled())throw java.util.concurrent.CancellationException("Cancelled")
            if(p.kind=="local") try {LocalChat.chat(context,messages,max,0.0,cancelled,deadline,bundle,grammar)} catch(e:IllegalStateException) {
                if(grammar==null || e.message?.contains("grammar")!=true)throw e
                LocalChat.chat(context,messages,max,0.0,cancelled,deadline,bundle,null)
            } else NanoBridge.whileForeground(context) {GeminiNano.chat(messages,max.coerceAtMost(256),0.0,deadline)}
        }
    }

    fun generate(context:Context,prompt:String,profile:AiProfile?,needle:Boolean,cancelled:()->Boolean={false},existing:Automation?=null,existingOptions:Map<String,Any?> = emptyMap(),progress:(String)->Unit={}):Draft {
        require(prompt.length in 3..6000)
        var composedOptions:Map<String,Any?> = emptyMap()
        var description="";var changed=""
        val app=context.autom8;val registry=app.refreshRegistry()
        val engine=LuaEngine(context,app.db,registry,app.secrets)
        fun problems(source:String):List<String> {
            engine.syntax(source)?.let {return listOf("Lua syntax error: $it")}
            return Diagnostics(registry).check(source).map {"Line ${it.line}: ${it.message}"}
        }
        // On-device models: a short list of candidates, a small plan the model fills in, and code that writes the script.
        val onDevice=!needle && onDevice(profile)
        val places=if(onDevice)dev.autom8.runtime.Places.all(context).map {it.name} else emptyList()
        val gestures=if(onDevice)runCatching {dev.autom8.runtime.Gestures.names(context)}.getOrDefault(emptyList()) else emptyList()
        val deviceChange=if(onDevice && existing!=null) {
            val p=requireNotNull(profile)
            LocalEdit.change(registry,existing.source,existing.trigger,existingOptions,existing.name,prompt,deviceModel(context,p,cancelled,System.nanoTime()+180_000_000_000L),grammar=p.kind=="local",places=places,gestures=gestures,progress=progress)
                ?: error("This automation's script is more than a list of steps, so the on-device model can only change when it starts or add steps at the end. Edit it in the editor, or use a cloud model for this change.")
        } else null
        val a=if(deviceChange!=null) {
            val e=requireNotNull(existing)
            composedOptions=deviceChange.options;changed=deviceChange.changed
            android.util.Log.i("Autom8Builder","changed on device: ${deviceChange.trigger}")
            e.copy(name=deviceChange.name.take(120).ifBlank {e.name},source=deviceChange.source,trigger=deviceChange.trigger)
        } else if(onDevice) {
            val p=requireNotNull(profile)
            val model=deviceModel(context,p,cancelled,System.nanoTime()+180_000_000_000L)
            val plan=LocalComposer.compose(registry,prompt,model,grammar=p.kind=="local",places=places,gestures=gestures,progress=progress)
            android.util.Log.i("Autom8Builder","planned on device: ${plan.trigger} ${plan.steps.map {it.call}}")
            composedOptions=plan.options;description=plan.description
            Automation(name=plan.name.take(120).ifBlank {prompt.take(60)},source=plan.source,trigger=plan.trigger)
        } else if(needle) {
            val proposals=NeedleRouter.route(context,registry,prompt);require(proposals.isNotEmpty()) {"Needle found no supported action. Try a clearer action request or choose a conversational AI profile."}
            Automation(name=prompt.take(60),source=proposals.joinToString("\n") {proposal->render(proposal.capability,proposal.arguments)}+"\n")
        } else {
            val p=requireNotNull(profile)
            val big=p.kind!="local" && p.id!=IntelligenceApi.NANO.id
            val words=(prompt+" "+(existing?.source ?: "")).lowercase().split(Regex("[^a-z0-9]+" )).filter {it.length>2}.distinct()
            val system=rules(context,registry)+"\n\n"+reference(registry,words,big).let {if(big)it else it.take(3500)}+(if(existing==null)"" else CHANGING)
            val user=if(existing==null)prompt else "The automation as it is now:\n"+JSONObject().put("name",existing.name).put("trigger",existing.trigger).put("options",JSONObject(Json.encode(existingOptions))).put("group",existing.group).put("source",existing.source).toString(2)+
                "\n\nChange it like this: $prompt"
            val messages=mutableListOf(mapOf("role" to "system","content" to system),mapOf("role" to "user","content" to user))
            val deadline=System.nanoTime()+180_000_000_000L
            progress(if(existing==null)"Writing it" else "Making the change")
            var o=parse(ask(context,p,messages,big,cancelled,deadline))
            // Check the draft and have the model fix what's wrong (up to twice).
            repeat(if(big)2 else 1) {
                val source=o.optString("source")
                val trigger=o.optString("trigger","manual")
                val issues=(if(source.isBlank())listOf("source is empty") else problems(source))+
                    (if(registry.symbols().none {it.path.startsWith("events.types.") && it.canonical==trigger})listOf("\"$trigger\" is not a trigger id") else emptyList())
                if(issues.isEmpty() || cancelled())return@repeat
                progress("Fixing what the check found")
                messages+=mapOf("role" to "assistant","content" to o.toString())
                messages+=mapOf("role" to "user","content" to "That draft has problems:\n"+issues.take(12).joinToString("\n")+"\nFix them using only the functions, argument names and values listed. Reply with the corrected JSON object only.")
                o=runCatching {parse(ask(context,p,messages,big,cancelled,deadline))}.getOrDefault(o)
            }
            val trigger=o.optString("trigger","manual");require(registry.symbols().any {it.path.startsWith("events.types.") && it.canonical==trigger}) {"AI proposed an unsupported trigger"}
            composedOptions=o.optJSONObject("options")?.let {j->(dev.autom8.data.Json.decode(j.toString()) as? Map<*,*>)?.entries?.associate {it.key.toString() to it.value}} ?: (if(existing!=null && trigger==existing.trigger)existingOptions else emptyMap())
            description=o.optString("description").take(300);changed=o.optString("changed").take(400)
            if(existing!=null) existing.copy(name=o.optString("name").take(120).ifBlank {existing.name},source=o.getString("source"),trigger=trigger,group=if(o.has("group"))o.optString("group").trim().take(60) else existing.group)
            else Automation(name=o.getString("name").take(120).ifBlank {prompt.take(60)},source=o.getString("source"),trigger=trigger,group=o.optString("group").trim().take(60))
        }
        require(a.source.length<=200000)
        progress("Checking it over")
        val syntax=engine.syntax(a.source);require(syntax==null) {"AI draft has a Lua syntax error: $syntax"}
        val diagnostics=Diagnostics(registry).check(a.source)
        // Access it needs: what its functions use, plus what its trigger needs to receive events at all.
        val grants=registry.capabilities().filter {a.source.contains(it.path+"(") || a.source.contains("'${it.path}'") || a.source.contains("\"${it.path}\"")}.mapNotNull {it.permission}.toSet()+
            when(a.trigger) {"notification.received","notification.words","notification.removed"->setOf("notificationEvents");"messages.received"->setOf("messagesRead");else->emptySet()}
        // A named place becomes real coordinates (from Places).
        val options=composedOptions.toMutableMap()
        if(a.trigger=="location.enter" || a.trigger=="location.exit") dev.autom8.runtime.Places.find(context,options["place"]?.toString())?.let {options.putAll(dev.autom8.runtime.Places.options(it))}
        if(existing!=null) return Draft(a,diagnostics,grants,options,description,changed)
        return Draft(a.copy(enabled=false,grants=emptySet()),diagnostics,grants,options,description)
    }
    private const val CHANGING="""

YOUR JOB NOW: the person wants an automation they already have changed. You get it as it is now and what to change.
Reply with the WHOLE changed automation as ONE JSON object, the same shape as above, plus "changed":
{"name": "…", "description": "…", "trigger": "…", "options": {…}, "group": "…", "source": "<the whole new Lua script>", "changed": "what you changed, in one plain sentence"}
- Change only what they asked for. Keep every other step, the name, the group, the trigger and its options exactly as they are unless the change needs them different.
- Adding something: put it where it belongs in the order of steps. Removing something: take out only that and anything that only existed for it.
- Keep their wording, values and comments in the parts you don't change."""

    /** why: what went wrong, in plain words. source: the corrected script, or null when the script isn't the problem (a permission, a setting, something missing on the phone). */
    data class Fix(val why:String,val changed:String,val source:String?)

    /** Looks at a failed run (the script, the error, the log) and explains it; when the script is at fault, returns a corrected one that has been checked. */
    fun fix(context:Context,a:Automation,error:String,logs:List<String>,cancelled:()->Boolean={false},progress:(String)->Unit={}):Fix {
        val app=context.autom8;val registry=app.refreshRegistry()
        val p=app.integrations.preferredProfile() ?: LocalModels.best(context)
        // On the phone: plain causes and name fixes without a model; the model only explains, from the lines that matter.
        if(p==null || onDevice(p)) {
            val model=p?.let {deviceModel(context,it,cancelled,System.nanoTime()+90_000_000_000L)}
            val f=LocalEdit.fix(registry,a.source,error,model,grammar=p?.kind=="local",progress=progress)
            val engine=LuaEngine(context,app.db,registry,app.secrets)
            return Fix(f.why,f.changed,f.source?.takeIf {engine.syntax(it)==null})
        }
        val big=p.kind!="local"
        val words=(a.source+" "+error).lowercase().split(Regex("[^a-z0-9]+")).filter {it.length>2}.distinct()
        val options=dev.autom8.runtime.TriggerOptions.get(context,a.id)
        val system=rules(context,registry)+"\n\n"+reference(registry,words,big).let {if(big)it else it.take(3500)}+
            """

YOUR JOB NOW is different: an automation failed. Work out why and fix it. Reply with ONE JSON object and nothing else:
{"why": "what went wrong, in one or two plain sentences a non-programmer understands", "changed": "what you changed, in one sentence (or what the person needs to do themselves)", "source": "<the whole corrected Lua script>" or null}
- Use null for source when the script is fine and the cause is outside it: a missing permission or access switch, a setting, an app that isn't installed, no internet, a saved value that doesn't exist. Then say in "changed" exactly what the person should do.
- Keep everything that already works; change only what's needed. Never remove a step to make the error go away."""
        val user="Automation “${a.name}”, trigger: ${a.trigger} ${if(options.isEmpty())"" else Json.encode(options)}\nAccess it has: ${a.grants.joinToString().ifEmpty {"none"}}\n\nScript:\n${a.source}\n\nError: $error\n\nLog (latest last):\n${logs.takeLast(25).joinToString("\n") {it.take(300)}}"
        val messages=mutableListOf(mapOf("role" to "system","content" to system),mapOf("role" to "user","content" to user))
        val deadline=System.nanoTime()+150_000_000_000L
        var o=parse(ask(context,p,messages,big,cancelled,deadline))
        val engine=LuaEngine(context,app.db,registry,app.secrets)
        repeat(2) {
            val src=o.optString("source").takeIf {!o.isNull("source") && it.isNotBlank()} ?: return@repeat
            val issues=engine.syntax(src)?.let {listOf("Lua syntax error: $it")} ?: Diagnostics(registry).check(src).map {"Line ${it.line}: ${it.message}"}
            if(issues.isEmpty() || cancelled())return@repeat
            messages+=mapOf("role" to "assistant","content" to o.toString())
            messages+=mapOf("role" to "user","content" to "Your corrected script still has problems:\n"+issues.take(10).joinToString("\n")+"\nFix them and reply with the JSON object again.")
            o=runCatching {parse(ask(context,p,messages,big,cancelled,deadline))}.getOrDefault(o)
        }
        val src=o.optString("source").takeIf {!o.isNull("source") && it.isNotBlank() && it.trim()!=a.source.trim()}?.takeIf {engine.syntax(it)==null}
        return Fix(o.optString("why").ifBlank {"The AI couldn't tell what went wrong."},o.optString("changed"),src)
    }

    private fun render(c:Capability,args:Map<String,Any?>):String {
        fun value(v:Any?):String=when(v) {null->"nil";is String->LuaSyntax.quote(v);is Boolean,is Number->v.toString();is Map<*,*>->if(v["__symbol"] is String)v["__symbol"].toString() else "{"+v.entries.joinToString {"[${LuaSyntax.quote(it.key.toString())}] = ${value(it.value)}"}+"}";else->error("Unsupported generated value")}
        val rendered=if(c.positional)c.parameters.filter {it.required || it.name in args}.joinToString {value(args[it.name])} else if(c.parameters.isEmpty())"" else "{"+args.entries.joinToString {"${it.key} = ${value(it.value)}"}+"}"
        return "${c.path}($rendered)"
    }
}
