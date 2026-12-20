package dev.autom8.core

/** The sole source for SDK signatures, symbolic values, completion and reference. */
data class Symbol(val path: String, val canonical: String, val description: String, val available: Boolean = true,
                  val dynamic: Boolean = false, val aliases: List<String> = emptyList(), val deprecated: String? = null, val version: Int = 1)
data class Parameter(val name: String, val type: String, val description: String, val required: Boolean = true, val default: String? = null)
data class Capability(val path: String, val description: String, val parameters: List<Parameter> = emptyList(),
                      val returns: String = "nil", val permission: String? = null, val example: String = "", val positional: Boolean = false,
                      /** Set for a function that comes from a user-made add-on (its name in scripts): it is Lua, not a host call. */
                      val addon: String? = null,
                      /** For an add-on function: the access its add-on's code uses, which the calling automation must have. */
                      val needs: Set<String> = emptySet())
data class Suggestion(val text: String, val description: String)
class Registry {
    private val values = linkedMapOf<String, Symbol>()
    private val functions = linkedMapOf<String, Capability>()
    @Synchronized fun register(value: Symbol) {
        require(value.path.matches(Regex("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)+"))) { "Invalid symbol path" }
        require(!values.containsKey(value.path) && !functions.containsKey(value.path)) { "Duplicate registration: ${value.path}" }
        require(value.aliases.distinct().size == value.aliases.size && value.aliases.none { values.containsKey(it) || it == value.path }) { "Alias collision" }
        values[value.path] = value
        value.aliases.forEach { values[it] = value }
    }
    @Synchronized fun register(capability: Capability) {
        require(!functions.containsKey(capability.path) && !values.containsKey(capability.path)) { "Duplicate capability" }
        functions[capability.path] = capability
    }
    @Synchronized fun symbols() = values.values.distinct().toList()
    @Synchronized fun capabilities() = functions.values.toList()
    @Synchronized fun symbol(path: String): Symbol = values[path] ?: error("Unknown symbolic value: $path")
    @Synchronized fun capability(path: String): Capability = functions[path] ?: error("Unknown function: $path")
    /** Checks a call against its signature and the caller's grants; returns the capability. */
    fun validate(path: String, args: Map<String, Any?>, grants: Set<String> = emptySet()): Capability {
        val c = capability(path)
        require(dev.autom8.Edition.allows(path)) { dev.autom8.Edition.MISSING }
        c.permission?.let { require(it in grants) { "Permission required: $it. Open this automation's access settings." } }
        require(args.keys.all { key -> c.parameters.any { it.name == key } }) { "Unknown parameter for $path: ${(args.keys - c.parameters.map { it.name }.toSet()).joinToString()}" }
        c.parameters.forEach { p ->
            val v = args[p.name]
            require(v != null || !p.required) { "Missing required parameter: ${p.name}" }
            if (v != null) {
                val valid = when {
                    p.type.startsWith("symbol:") -> {
                        if (p.type == "symbol:assets" && (v as? Map<*, *>)?.get("id") is String) return@forEach
                        val s = (v as? Map<*, *>)?.get("__symbol") as? String
                        val value = s?.let { runCatching { symbol(it) }.getOrNull() }
                        require(value == null || value.available) { "Unavailable value: $s" }
                        value != null && value.path.substringBeforeLast('.') == p.type.removePrefix("symbol:")
                    }
                    p.type == "string" -> v is String
                    p.type == "number" -> v is Number
                    p.type == "boolean" -> v is Boolean
                    p.type == "table" -> v is Map<*, *> || v is List<*>
                    else -> true
                }
                require(valid) { "${p.name} expects ${p.type}" }
            }
        }
        return c
    }
    fun complete(prefix: String, expected: String? = null): List<Suggestion> {
        if(expected?.startsWith("symbol:")==true) {
            val ns=expected.removePrefix("symbol:")
            val query=prefix.substringAfterLast('.')
            return symbols().filter {it.path.substringBeforeLast('.')==ns && (it.path.startsWith(prefix,true) || it.path.substringAfterLast('.').contains(query,true) || it.description.contains(query,true))}
                .sortedWith(compareByDescending<Symbol> {it.available}.thenBy {it.description})
                .map {Suggestion(it.path,it.description+if(!it.available) " · unavailable" else "")}
        }
        val parent=prefix.substringBeforeLast('.',"")
        val children=linkedMapOf<String,Suggestion>()
        val all=symbols().flatMap {s->(listOf(s.path)+s.aliases).map {Suggestion(it,s.description+if(!s.available)" · unavailable" else "")}}+
            capabilities().map {Suggestion(it.path,signature(it)+"\n"+it.description)}
        all.forEach {entry ->
            if(parent.isNotEmpty() && !entry.text.startsWith("$parent.")) return@forEach
            val rest=if(parent.isEmpty())entry.text else entry.text.removePrefix("$parent.")
            val first=rest.substringBefore('.')
            val path=if(parent.isEmpty())first else "$parent.$first"
            if(path.startsWith(prefix,true))children.putIfAbsent(path,Suggestion(path,if('.' in rest)"Browse $path" else entry.description))
        }
        return children.values.sortedBy {it.text.lowercase()}
    }
    fun signature(c: Capability) = c.path + "(" + c.parameters.joinToString { "${it.name}${if (it.required) "" else "?"}: ${it.type}" } + ") → " + c.returns
    companion object {
        fun builtins() = Registry().apply {
            fun enum(ns: String, vararg entries: Pair<String, String>) = entries.forEach { (name, id) -> register(Symbol("$ns.$name", id, name.replace(Regex("([a-z])([A-Z])"), "$1 $2"))) }
            enum("http.Method", "GET" to "GET", "POST" to "POST", "PUT" to "PUT", "PATCH" to "PATCH", "DELETE" to "DELETE")
            enum("http.ContentType", "JSON" to "application/json", "Form" to "application/x-www-form-urlencoded", "Text" to "text/plain")
            enum("log.Level", "Debug" to "DEBUG", "Info" to "INFO", "Warning" to "WARN", "Error" to "ERROR")
            enum("events.types", "Manual" to "manual", "PowerConnected" to "power.connected", "PowerDisconnected" to "power.disconnected", "NotificationReceived" to "notification.received", "Boot" to "device.boot", "Scheduled" to "scheduled", "VoiceCommand" to "voice.command",
                "Interval" to "interval", "DailyTime" to "time.daily", "Sunrise" to "sun.rise", "Sunset" to "sun.set", "CalendarBefore" to "calendar.before", "CalendarStart" to "calendar.start",
                "PlaceEnter" to "location.enter", "PlaceExit" to "location.exit", "BluetoothConnected" to "bluetooth.connected", "BluetoothDisconnected" to "bluetooth.disconnected",
                "WifiConnected" to "wifi.connected", "WifiDisconnected" to "wifi.disconnected", "VpnConnected" to "vpn.connected", "VpnDisconnected" to "vpn.disconnected", "HeadphonesConnected" to "headphones.connected", "HeadphonesDisconnected" to "headphones.disconnected",
                "CallRinging" to "call.ringing", "CallAnswered" to "call.answered", "CallEnded" to "call.ended", "AppClosed" to "app.closed", "ScreenText" to "screen.text",
                "Shake" to "device.shake", "FaceDown" to "device.faceDown", "FaceUp" to "device.faceUp", "SoundHeard" to "sound.heard", "NfcTag" to "nfc.tag", "Webhook" to "webhook", "Custom" to "custom", "AutomationFinished" to "automation.finished")
            enum("notifications.Priority", "Default" to "default", "High" to "high", "Low" to "low")
            enum("device.Charging", "Charging" to "charging", "Discharging" to "discharging", "Full" to "full", "Unknown" to "unknown")
            enum("device.Connectivity", "WiFi" to "wifi", "Cellular" to "cellular", "Other" to "other", "Offline" to "offline")
            enum("permissions.Capability", "Network" to "network", "Notifications" to "notifications", "LaunchApps" to "launch", "Secrets" to "secrets")
            enum("runtime.State", "Queued" to "queued", "Running" to "running", "Succeeded" to "succeeded", "Failed" to "failed", "Cancelled" to "cancelled", "Interrupted" to "interrupted")
            enum("schedule.Mode", "Manual" to "manual", "Every15Minutes" to "periodic15")
            enum("errors.Kind", "Permission" to "permission", "Validation" to "validation", "Timeout" to "timeout", "Network" to "network", "Cancelled" to "cancelled", "Runtime" to "runtime")
            enum("auth.Method", "None" to "none", "Bearer" to "bearer", "ApiKey" to "apiKey", "Basic" to "basic")
            enum("data.Format", "JSON" to "json", "Text" to "text")
            enum("compare.Operator", "Contains" to "contains", "Equals" to "equals")
            fun p(n: String, t: String, d: String, r: Boolean = true) = Parameter(n,t,d,r)
            fun fn(n: String, d: String, ps: List<Parameter> = emptyList(), result: String = "nil", access: String? = null, example: String = "", positional: Boolean = false) = register(Capability(n,d,ps,result,access,example,positional))
            fn("log.info", "Write an information message to execution history. Pass any number of values: they are joined with spaces and tables are shown as JSON.", listOf(p("message","any","Value to log")), example="log.info(\"Battery:\", device.battery().percent, \"%\")", positional=true)
            fn("log.debug", "Write a debug message. Accepts several values, like log.info.", listOf(p("message","any","Value to log")), positional=true)
            fn("log.warn", "Write a warning. Accepts several values, like log.info.", listOf(p("message","any","Value to log")), positional=true)
            fn("log.error", "Write an error message.", listOf(p("message","any","Value to log")), positional=true)
            fn("storage.get", "Read a value in this automation's persistent namespace.", listOf(p("key","string","Storage key")), "any", positional=true)
            fn("storage.set", "Persist a JSON-compatible value atomically. With days, it's forgotten that many days later (for notes about things that pass, like a shift or a parcel), so old ones never pile up.", listOf(p("key","string","Storage key"),p("value","any","Value"),p("days","number","Forget it after this many days (default: keep it)",false)), positional=true)
            fn("json.encode", "Encode a Lua value as JSON.", listOf(p("value","any","Value")),"string", positional=true)
            fn("json.decode", "Decode JSON into Lua tables.", listOf(p("text","string","JSON source")),"any", positional=true)
            fn("device.battery", "Read current battery percentage and symbolic charging state.", result="{percent: number, charging: device.Charging}", example="log.info(device.battery())")
            fn("device.connectivity", "Read the active network transport.", result="device.Connectivity")
            fn("apps.launch", "Launch an installed, visible application. Background launches may be blocked by Android.", listOf(p("app","symbol:apps","Application")),"{requested: boolean}","launch", "apps.launch(apps.Chrome)", true)
            fn("apps.resolve", "Resolve a friendly alias to application metadata.", listOf(p("name","string","Alias or canonical package")),"table", positional=true)
            fn("notifications.cancel", "Remove a notification this automation posted, by the id you gave it (or the number notifications.post returned).", listOf(p("id","any","Notification id")),"nil","notifications",positional=true)
            fn("notifications.post", "Post a notification, optionally with up to 3 buttons. A button press runs this automation again with event.button set (and event.text for reply buttons), or runs another automation with run = automations.X; with wait = seconds the script pauses until a button is pressed and gets it back. Reuse id to update a notification in place.", listOf(p("title","string","Title"),p("message","string","Body"),p("priority","symbol:notifications.Priority","Channel importance",false),p("image","symbol:assets","Picture to show in the notification",false),
                p("buttons","table","Up to 3: {label = \"Snooze\", id = \"snooze\", run = automations.X, reply = true, input = {...}}",false),p("wait","number","Seconds to wait for a button press; returns {button, text}",false),p("id","string","Your own id: posting again with it updates the notification",false),p("ongoing","boolean","Keep it until dismissed by the automation",false),
                p("icon","any","Status-bar icon: an emoji or character (\"🔋\"), an image asset, or \"none\" (default: Autom8)",false),p("largeIcon","any","Picture on the right: an emoji or image asset",false),p("color","string","Accent colour, e.g. \"#3fb6a8\"",false)),"table","notifications", "notifications.post({title = \"Autom8\", message = \"Ready\"})")
            fn("http.request", "Make a bounded HTTPS request. Errors stop the script; non-2xx responses return ok=false. No implicit retries of writes. Pages over 1 MB are cut to their first megabyte (truncated = true); JSON over 1 MB is an error.", listOf(p("url","string","HTTPS URL",false),p("endpoint","symbol:endpoints","Saved endpoint",false),p("method","symbol:http.Method","HTTP method",false),p("contentType","symbol:http.ContentType","Request format",false),p("body","any","Request body",false),p("headers","table","Headers",false),p("query","table","Query parameters",false),p("secret","string","Bearer secret name",false),p("timeout","number","Timeout in seconds (1–20)",false),p("file","symbol:assets","Send an asset as the request body",false)),"{ok: boolean, status: number, data: any, body: string}","network", "local r = http.request({url = \"https://httpbin.org/get\", method = http.Method.GET})\nlog.info(r.status)")
            fn("secrets.get", "Read a Keystore-encrypted credential. Values are redacted from persisted diagnostics.", listOf(p("name","string","Secret name")),"string","secrets", positional=true)
            fn("time.sleep", "Pause only this script's worker, checking cancellation every 50 ms. Maximum 300 seconds, bounded by the run deadline.", listOf(p("seconds","number","Delay seconds")), positional=true)
            installAdvanced()
            installIntelligence()
            installAssets()
            fn("events.on", "Run a callback for the current delivered event. Select the saved trigger in the editor; subscriptions do not create immortal Lua VMs.", listOf(p("type","symbol:events.types","Event type"),p("callback","function","function(event) ... end")), example="events.on(events.types.PowerConnected, function(event)\n  log.info(event)\nend)", positional=true)
        }
    }
}
