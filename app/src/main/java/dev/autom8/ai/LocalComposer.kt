package dev.autom8.ai

import dev.autom8.core.Capability
import dev.autom8.core.Parameter
import dev.autom8.core.Registry
import dev.autom8.workflow.LuaSyntax
import dev.autom8.data.Json
import org.json.JSONArray
import org.json.JSONObject

/**
 * Builds automations with small on-device models (Gemini Nano, downloaded GGUF models) by splitting the work so each
 * part is small and checked:
 *  1. Without any model, the request's words pick a short list of likely triggers and actions from the registry,
 *     so the model reads a few hundred tokens instead of the whole SDK.
 *  2. The model fills in a small plan (trigger, its settings, conditions, steps) as JSON. Where the engine allows it
 *     (llama.cpp), a grammar built from the real parameters makes anything else impossible: only listed triggers,
 *     actions, argument names, value types and values can come out.
 *  3. Code, not the model, turns the plan into Lua, so the script is always well-formed; names the model got
 *     slightly wrong (Gemini Nano has no grammar) are matched to the nearest real one.
 * The instructions and examples come first and never change, so the engine can keep them processed between requests.
 */
object LocalComposer {
    /** Asks the model. grammar is GBNF (rule "root") or null when the engine can't follow one. */
    fun interface Model { fun ask(messages: List<Map<String, String>>, grammar: String?, maxTokens: Int): String }

    data class Plan(val name: String, val trigger: String, val options: Map<String, Any?>, val conditions: List<Condition>, val steps: List<Step>, val source: String, val description: String)
    data class Condition(val field: String, val op: String, val value: Any?)
    data class Step(val call: String, val args: Map<String, Any?>)

    /** What the planner may use, picked from the request. */
    data class Shortlist(val triggers: List<String>, val actions: List<Capability>, val sure: Detected? = null, val apps: List<String> = emptyList(), val words: Set<String> = emptySet(), val request: String = "",
        /** Arguments already in use per function (an automation being changed): always offered. */ val used: Map<String, Set<String>> = emptyMap(),
        /** Other text the plan may take setting values from (the automation being changed). */ val known: String = "",
        /** Offer a pause step even when the request doesn't mention one. */ val wait: Boolean = false, val maxSteps: Int = 8)

    /** Optional arguments every use of a function needs (always offered, and asked for first). */
    private val ESSENTIAL = mapOf("tts.speak" to listOf("text"), "device.flashlight" to listOf("enabled"), "device.vibrate" to listOf("milliseconds"), "notifications.post" to listOf("title", "message"))

    /** Text arguments that only take certain words, with what each means. */
    private val CHOICES = mapOf("device.doNotDisturb.mode" to listOf("priority" to "on", "alarms" to "only alarms", "silent" to "total silence", "off" to "off"))

    /** The arguments offered for a function: required and essential ones, plus optional ones the request seems to mention. */
    private fun offered(c: Capability, list: Shortlist): Pair<List<Parameter>, List<Parameter>> {
        val must = ESSENTIAL[c.path].orEmpty().filter { !(c.path == "device.flashlight" && "toggle" in list.words) }
        val used = list.used[c.path].orEmpty()
        val required = c.parameters.filter { it.required || it.name in must }
        val optional = c.parameters.filter { !it.required && it.name !in must && (it.name in used || it.type != "table" && it.type != "any" && words(it.name.replace(Regex("([a-z])([A-Z])"), "$1 $2")).any { w -> w in list.words }) }
        return required to optional
    }

    // ---------------- triggers: plain descriptions and the words people use for them ----------------

    internal class T(val about: String, val words: String, val options: List<Pair<String, String>> = emptyList())

    /** Option types: time, days, number, text, unit, place, gesture. */
    internal val TRIGGERS = linkedMapOf(
        "manual" to T("when you tap Run (or a button, widget or shortcut)", "tap button run manually toggle shortcut widget"),
        "power.connected" to T("when the charger is plugged in", "charger plug plugged charging charge charges power connect"),
        "power.disconnected" to T("when the charger is unplugged", "unplug unplugged charger removed disconnect power stop charging"),
        "battery.changed" to T("when the battery level changes", "battery percent low level drop drops below"),
        "notification.received" to T("when any notification arrives (optionally from one app or with certain words)", "notification notifications notify arrives gets receive", listOf("app" to "text", "words" to "text")),
        "notification.words" to T("when a notification contains certain words", "notification says mention mentions contains word words keyword saying", listOf("words" to "text", "app" to "text")),
        "messages.received" to T("when a chat message arrives (WhatsApp, Messages, Telegram…)", "message messages text texts sms whatsapp telegram receive receives received chat"),
        "time.daily" to T("every day at a set time (optionally only on some weekdays)", "every day daily morning evening night tonight am pm clock weekday weekdays weekend monday tuesday wednesday thursday friday saturday sunday at time", listOf("time" to "time", "days" to "days")),
        "interval" to T("again and again, every so many minutes, hours or days", "every minutes minute hours hour hourly repeatedly regularly interval", listOf("every" to "number", "unit" to "unit")),
        "sun.rise" to T("at sunrise", "sunrise dawn sun rises morning light", listOf("offset" to "number")),
        "sun.set" to T("at sunset", "sunset dusk sun sets dark evening", listOf("offset" to "number")),
        "calendar.before" to T("some minutes before a calendar event", "calendar meeting event appointment before reminder upcoming", listOf("minutes" to "number", "match" to "text")),
        "calendar.start" to T("when a calendar event starts", "calendar meeting event appointment starts start begins", listOf("match" to "text")),
        "location.enter" to T("when you arrive at a saved place", "arrive arrives arriving reach reaches get home work enter entering", listOf("place" to "place")),
        "location.exit" to T("when you leave a saved place", "leave leaves leaving exit away", listOf("place" to "place")),
        "bluetooth.connected" to T("when a Bluetooth device connects (car, earbuds, speaker, watch)", "bluetooth car earbuds buds speaker connects connected pair", listOf("device" to "text")),
        "bluetooth.disconnected" to T("when a Bluetooth device disconnects", "bluetooth car earbuds buds speaker disconnects disconnected", listOf("device" to "text")),
        "wifi.connected" to T("when the phone joins a Wi-Fi network", "wifi wi-fi network joins connects connected home", listOf("ssid" to "text")),
        "wifi.disconnected" to T("when the phone leaves a Wi-Fi network", "wifi wi-fi network disconnects disconnected lose", listOf("ssid" to "text")),
        "headphones.connected" to T("when headphones are plugged in or connected", "headphones headphone earphones headset plug"),
        "headphones.disconnected" to T("when headphones are unplugged or disconnected", "headphones headphone earphones headset unplug"),
        "call.ringing" to T("when a call is ringing", "call calls ringing rings incoming phone"),
        "call.ended" to T("when a call ends (or was missed)", "call ends ended missed hang hangs"),
        "app.foreground" to T("when an app is opened", "opens opened open launch launches start starts app", listOf("app" to "text")),
        "app.closed" to T("when an app is closed", "close closes closed quit leave app", listOf("app" to "text")),
        "app.used" to T("after an app has been used for some minutes", "using used spend spent minutes too long app", listOf("app" to "text", "minutes" to "number")),
        "screentime.limit" to T("when screen time today passes a limit", "screen time screentime limit hours today", listOf("minutes" to "number", "app" to "text")),
        "screen.on" to T("when the screen turns on", "screen turns on wake unlock"),
        "screen.off" to T("when the screen turns off", "screen turns off sleep lock"),
        "device.shake" to T("when the phone is shaken", "shake shakes shaking"),
        "device.faceDown" to T("when the phone is put face down", "face down flip flipped turn over"),
        "device.faceUp" to T("when the phone is turned face up", "face up flip back"),
        "steps.goal" to T("when today's steps reach a goal", "steps walk walked goal", listOf("steps" to "number")),
        "car.parked" to T("when the car is parked (its Bluetooth disconnects)", "park parked parking car", listOf("device" to "text")),
        "clipboard.changed" to T("when something is copied", "copy copied clipboard", listOf("contains" to "text")),
        "share.received" to T("when you share something to Autom8 from another app", "share shared sharing send to"),
        "email.received" to T("when an email arrives", "email emails mail gmail inbox"),
        "media.changed" to T("when the playing song or video changes, starts or stops", "song track music playing plays starts stops changes media"),
        "nfc.tag" to T("when an NFC tag is tapped", "nfc tag sticker tap", listOf("tag" to "text")),
        "qr.scanned" to T("when a QR code is scanned", "qr code scan scanned", listOf("contains" to "text")),
        "gesture.drawn" to T("when you draw a saved gesture", "gesture draw drawn", listOf("gesture" to "gesture")),
        "flashlight.on" to T("when the torch is turned on", "torch flashlight turned on"),
        "flashlight.off" to T("when the torch is turned off", "torch flashlight turned off"),
        "voice.command" to T("when you say a voice command", "voice say command speak hey"),
        "custom" to T("when another automation or add-on sends a named event", "custom event signal", listOf("name" to "text")),
    )

    /** Event fields of a trigger, from [AutomationComposer.EventFields] ("app (apps.X or nil), package, title" → app, package, title). */
    fun eventFields(trigger: String): List<String> =
        AutomationComposer.EventFields[trigger].orEmpty().split(Regex(",\\s*(?![^()]*\\))")).map { it.trim().substringBefore(' ').substringBefore('(') }.filter { it.matches(Regex("[a-zA-Z]\\w*")) }

    // ---------------- actions: the words people use for them ----------------

    internal val ACTION_WORDS = mapOf(
        "device.flashlight" to "torch flashlight light lamp",
        "device.flash" to "flash blink torch",
        "device.vibrate" to "vibrate vibration buzz",
        "audio.setRinger" to "silent vibrate ring ringer mute sound mode",
        "audio.setVolume" to "volume loud louder quiet quieter media sound percent",
        "device.doNotDisturb" to "dnd do not disturb quiet focus",
        "notifications.post" to "notify notification alert remind reminder show tell message",
        "tts.speak" to "say speak read aloud out loud announce voice talk",
        "apps.launch" to "open launch start app",
        "apps.openLink" to "link url website web page open",
        "media.play" to "play music resume", "media.pause" to "pause music stop", "media.toggle" to "play pause music", "media.next" to "next skip song track", "media.previous" to "previous back song track",
        "device.toast" to "toast popup bubble message",
        "messages.sendTo" to "text message send whatsapp tell",
        "messages.reply" to "reply answer respond back",
        "notifications.reply" to "reply answer respond back notification",
        "sms.sendTo" to "sms text send",
        "phone.call" to "call ring phone dial",
        "phone.hangUp" to "hang decline reject end call",
        "alarms.set" to "alarm wake up",
        "alarms.timer" to "timer countdown",
        "clipboard.set" to "copy clipboard",
        "calendar.add" to "calendar event meeting add schedule appointment",
        "system.set" to "brightness bright dim screen timeout rotate rotation",
        "device.wake" to "wake screen on",
        "http.request" to "url web request api fetch webhook post get server",
        "storage.set" to "remember store save keep", "storage.increment" to "count counter times",
        "log.info" to "log record note",
        "device.edgeLight" to "edge lighting glow light up",
        "notifications.dismissAll" to "clear dismiss notifications",
        "shizuku.setWiFi" to "wifi wi-fi",
        "location.current" to "where location position",
    )
    /** Not offered to the planner: internal, page-only or expert functions a small model would misuse. */
    internal val HIDDEN = Regex("^(agent|shizuku\\.(?!setWiFi)|render|needle|android|ui|overlay|events|automations\\.|assets\\.|memory|recordings|watch|vpn|usb|net|bluetooth\\.(gatt|exchange|scan)|tts\\.(clone|cloners|clonedVoices|deleteVoice|downloadCloner|voiceSample|play|synthesize)|ai\\.(agent|profile)|sound\\.|gestures\\.|health|btw|discord|email|whatsapp)")

    internal fun stem(w: String) = w.lowercase().removeSuffix("'s").let { if (it.length > 4 && it.endsWith("ing")) it.dropLast(3) else if (it.length > 3 && it.endsWith("es")) it.dropLast(2) else if (it.length > 3 && it.endsWith("s")) it.dropLast(1) else if (it.length > 4 && it.endsWith("ed")) it.dropLast(2) else it }
    internal fun words(text: String) = Regex("[A-Za-z][A-Za-z'-]*").findAll(text).map { stem(it.value) }.filter { it.length > 1 && it !in STOP }.toList()
    private val STOP = setOf("the", "a", "an", "to", "and", "or", "my", "me", "it", "is", "be", "of", "in", "on", "for", "with", "that", "this", "if", "then", "when", "whenever", "i", "you", "your", "please", "can", "do", "phone", "set")

    /** A trigger read straight from the request's wording, sure enough that the model doesn't choose it. */
    data class Detected(val trigger: String, val options: Map<String, Any?> = emptyMap(), val conditions: List<Condition> = emptyList())

    private val DAY_NAMES = listOf("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday")

    /** Clock times ("7am", "7:30 pm", "23:00") as "HH:MM". */
    fun clock(text: String): String? {
        val t = text.lowercase()
        Regex("\\b(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm|a\\.m\\.|p\\.m\\.)").find(t)?.let { m ->
            var h = m.groupValues[1].toInt(); val min = m.groupValues[2].ifEmpty { "0" }.toInt(); val pm = m.groupValues[3].startsWith("p")
            if (h == 12) h = 0; if (pm) h += 12
            if (h in 0..23 && min in 0..59) return "%02d:%02d".format(h, min)
        }
        Regex("\\b([01]?\\d|2[0-3]):([0-5]\\d)\\b").find(t)?.let { return "%02d:%s".format(it.groupValues[1].toInt(), it.groupValues[2]) }
        if (Regex("\\bnoon\\b|\\bmidday\\b").containsMatchIn(t)) return "12:00"
        if (Regex("\\bmidnight\\b").containsMatchIn(t)) return "00:00"
        return null
    }

    /**
     * The days a request names (1 = Monday): weekdays, weekends, day names, and "not on …" / "except …" taken away
     * from [before] (every day when there's none). An empty list means every day; null means it names no days.
     */
    fun days(request: String, before: List<Int> = emptyList()): List<Int>? {
        val t = " " + request.lowercase().replace(Regex("[^a-z ]"), " ").replace(Regex("\\s+"), " ") + " "
        val all = (1..7).toList()
        val base = before.ifEmpty { all }
        fun named(part: String) = DAY_NAMES.withIndex().filter { (_, d) -> Regex(" ${d}s? ").containsMatchIn(part) }.map { it.index + 1 }
        val not = Regex(" (?:not on|not at|except(?: on)?|apart from|but not(?: on)?|skip|skipping|without) (?:the )?([a-z ]+?)(?= and | or | then |$| at | in | when )").find(t)?.groupValues?.get(1)?.let { " $it " }
        if (not != null) {
            val drop = when { not.contains(" weekend") -> listOf(6, 7); not.contains(" weekday") || not.contains(" work day") -> listOf(1, 2, 3, 4, 5); else -> named(not) }
            if (drop.isNotEmpty()) return (base - drop.toSet()).takeIf { it.size < 7 } ?: emptyList()
        }
        if (Regex(" (every day|daily|each day|all week|every single day|including weekends?) ").containsMatchIn(t)) return emptyList()
        if (Regex(" (weekdays?|work ?days?|monday to friday|mon to fri) ").containsMatchIn(t)) return listOf(1, 2, 3, 4, 5)
        if (Regex(" weekends? ").containsMatchIn(t)) return listOf(6, 7)
        val add = Regex(" (?:also|and) on ([a-z ]+?)(?= and | or |$)").find(t)?.groupValues?.get(1)?.let { named(" $it ") }.orEmpty()
        if (add.isNotEmpty() && before.isNotEmpty()) return (before + add).distinct().sorted().takeIf { it.size < 7 } ?: emptyList()
        return named(t).takeIf { it.isNotEmpty() }
    }

    fun detect(request: String): Detected? {
        val t = " " + request.lowercase().replace(Regex("[^a-z0-9:%.' ]"), " ").replace(Regex("\\s+"), " ") + " "
        fun has(vararg w: String) = w.any { t.contains(it) }
        Regex(" every (\\d+|an?|one|half an?) ?(minute|min|hour|hr|day)s? ").find(t)?.let { m ->
            val n = when (m.groupValues[1]) { "a", "an", "one" -> 1; "half a", "half an" -> 30; else -> m.groupValues[1].toInt() }
            val unit = if (m.groupValues[1].startsWith("half")) "minutes" else when (m.groupValues[2]) { "minute", "min" -> "minutes"; "hour", "hr" -> "hours"; else -> "days" }
            if (unit != "days" || clock(t) == null) return Detected("interval", mapOf("every" to n, "unit" to unit))
        }
        if (has(" every hour ", " hourly ")) return Detected("interval", mapOf("every" to 1, "unit" to "hours"))
        if (has(" every half hour ")) return Detected("interval", mapOf("every" to 30, "unit" to "minutes"))
        clock(t)?.let { time ->
            val days = days(t).orEmpty()
            return Detected("time.daily", mapOf("time" to time) + (if (days.isNotEmpty()) mapOf("days" to days) else emptyMap()))
        }
        if (has("sunrise", "dawn")) return Detected("sun.rise"); if (has("sunset", "dusk")) return Detected("sun.set")
        Regex("battery (?:is |gets |goes |drops |falls |level )*(?:below|under|less than|lower than) (\\d{1,3})").find(t)?.let { return Detected("battery.changed", conditions = listOf(Condition("percent", "<", it.groupValues[1].toInt()))) }
        Regex("battery (?:is |gets |goes |reaches |level )*(?:above|over|more than|at least|reaches) (\\d{1,3})").find(t)?.let { return Detected("battery.changed", conditions = listOf(Condition("percent", ">", it.groupValues[1].toInt() - 1))) }
        if (has("unplug", "disconnect the charger", "charger is removed", "stop charging", "charger disconnects")) return Detected("power.disconnected")
        if (has("plug in the charger", "plugged in", "plug the charger", "charger is connected", "charger connects", "start charging", "starts charging", " i plug ", "put it on charge", "on the charger")) return Detected("power.connected")
        if (has("missed call", "call is missed", "miss a call", "i miss a call")) return Detected("call.ended", conditions = listOf(Condition("missed", "=", true)))
        if (has("face down", "facedown", "flip the phone over", "turn the phone over")) return Detected("device.faceDown")
        if (has("face up")) return Detected("device.faceUp")
        if (has(" shake")) return Detected("device.shake")
        if (has("headphone", "earphone", "headset") && has("disconnect", "unplug", "removed", "take out")) return Detected("headphones.disconnected")
        if (has("headphone", "earphone", "headset") && has("connect", "plug", "put in")) return Detected("headphones.connected")
        Regex("notification (?:says|that says|saying|contains|containing|mentions|mentioning|with the words?|with) ['\"]?([a-z0-9' ]{2,40}?)['\"]?(?: ,| then | from |$| [a-z]+ the )").find(t)?.let { return Detected("notification.words", mapOf("words" to it.groupValues[1].trim())) }
        if (has(" i copy", "something is copied", "when i copy", "copied")) return Detected("clipboard.changed")
        if (Regex(" (whatsapp|telegram|signal|messenger|sms|text|chat) messages? | (get|receive|gets) an? (new )?(text|message) | message (arrives|comes in|from) | messages? from ").containsMatchIn(t)) return Detected("messages.received")
        if (has("bluetooth", " car ", " car's", "earbuds", " buds", "speaker") && has("disconnect")) return Detected("bluetooth.disconnected")
        if (has("bluetooth", " car ", " car's", "earbuds", " buds", "speaker") && has("connect", "pair")) return Detected("bluetooth.connected")
        if (has("wifi", "wi fi") && has("disconnect", "leave", "lose")) return Detected("wifi.disconnected")
        if (has("wifi", "wi fi") && has("connect", "join")) return Detected("wifi.connected")
        if (has("screen turns on", "screen comes on", "unlock")) return Detected("screen.on")
        if (has("screen turns off", "screen goes off", "lock the phone", "phone locks")) return Detected("screen.off")
        return null
    }

    /** The likely triggers and actions for a request: no model involved. */
    fun shortlist(registry: Registry, request: String): Shortlist {
        val asked = words(request).toSet()
        val known = registry.symbols().filter { it.path.startsWith("events.types.") }.map { it.canonical }.toSet()
        val timeLike = Regex("\\b\\d{1,2}(:\\d\\d)?\\s*(am|pm)\\b|\\bat \\d{1,2}(:\\d\\d)?\\b|\\b\\d{1,2}:\\d\\d\\b", RegexOption.IGNORE_CASE).containsMatchIn(request)
        val everyN = Regex("\\bevery \\d+|\\bevery (minute|hour|half)", RegexOption.IGNORE_CASE).containsMatchIn(request)
        val triggers = TRIGGERS.entries.filter { it.key in known }.map { (id, t) ->
            var s = words(t.words + " " + id.replace('.', ' ')).toSet().count { it in asked } * 3.0 + words(t.about).toSet().count { it in asked }
            if (id == "time.daily" && timeLike) s += 6; if (id == "interval" && everyN) s += 6; if (id == "time.daily" && everyN) s -= 3
            id to s
        }.filter { it.second > 0 }.sortedByDescending { it.second }.map { it.first }.take(5)
        // Words that are rare across all functions count for more than common ones.
        val caps = registry.capabilities().filter { !HIDDEN.containsMatchIn(it.path) }
        val docs = caps.associateWith { c -> (words(c.path.replace('.', ' ').replace(Regex("([a-z])([A-Z])"), "$1 $2")) + words(c.description.take(160)) + words(ACTION_WORDS[c.path].orEmpty()).let { it + it }) }
        val df = HashMap<String, Int>().also { m -> docs.values.forEach { d -> d.toSet().forEach { m[it] = (m[it] ?: 0) + 1 } } }
        fun idf(w: String) = Math.log((caps.size + 1.0) / ((df[w] ?: 0) + 0.5))
        // An installed app named in the request makes "open it" an action to offer.
        val apps = appsIn(registry, request)
        // "Play music" is the music app, not a sound file.
        val soundFile = Regex("\\b(sound|asset|file|recording|beep|chime)\\b", RegexOption.IGNORE_CASE).containsMatchIn(request)
        val actions = caps.filter { !getter(it) && (soundFile || it.path != "audio.play") }.map { c -> c to docs.getValue(c).filter { it in asked }.sumOf { idf(it) } + (if (c.path == "apps.launch" && apps.isNotEmpty()) 6.0 else 0.0) }
            .filter { it.second > 0.8 }.sortedByDescending { it.second }.map { it.first }.take(7).toMutableList()
        // Plainly named actions first (and "open" only means an app when one is named).
        val strong = STRONG.filter { (re, path) -> re.containsMatchIn(request) && (path != "apps.launch" || apps.isNotEmpty()) && !(path == "device.vibrate" && STRONG.any { it.second == "audio.setRinger" && it.first.containsMatchIn(request) }) }.map { it.second }.distinct()
        val first = strong.mapNotNull { p -> registry.capabilities().firstOrNull { it.path == p } }
        actions.removeAll { it in first }; actions.addAll(0, first)
        while (actions.size > 7) actions.removeAt(actions.lastIndex)
        for (p in listOf("notifications.post", "tts.speak")) if (actions.none { it.path == p } && actions.size < 8) registry.capabilities().firstOrNull { it.path == p }?.let { actions += it }
        val sure = detect(request)
        return Shortlist(if (sure != null) listOf(sure.trigger) else (listOf("manual") + triggers).distinct(), actions, sure, apps, asked, request)
    }

    /** A pause is offered only when the request talks about one. */
    internal fun waits(request: String) = Regex("\\b(wait|pause|later|after \\d+|for \\d+ ?(s|sec|second|min|minute)|then .*\\d+ ?(s|sec|second|min|minute))", RegexOption.IGNORE_CASE).containsMatchIn(request)

    /** Phrases that say plainly which action is meant; those actions go first. */
    private val STRONG = listOf(
        Regex("\\b(read|say|speak|announce)\\b.*\\b(out loud|aloud)\\b|\\b(say|speak|announce)\\b", RegexOption.IGNORE_CASE) to "tts.speak",
        Regex("\\b(open|launch|start)\\b", RegexOption.IGNORE_CASE) to "apps.launch",
        Regex("\\bopen (it|the link|the url|that link)\\b|\\blink\\b", RegexOption.IGNORE_CASE) to "apps.openLink",
        Regex("\\bplay (some |my )?(music|songs?|playlist)\\b|\\bresume\\b", RegexOption.IGNORE_CASE) to "media.play",
        Regex("\\bvibrate (the phone|it|my phone)?\\b(?!.*(mode|ringer))", RegexOption.IGNORE_CASE) to "device.vibrate",
        Regex("\\b(ringer|silent|mute)\\b|\\bvibrate mode\\b|\\bto vibrate\\b", RegexOption.IGNORE_CASE) to "audio.setRinger",
        Regex("\\bdo not disturb|\\bdnd\\b", RegexOption.IGNORE_CASE) to "device.doNotDisturb",
        Regex("\\b(torch|flashlight)\\b", RegexOption.IGNORE_CASE) to "device.flashlight",
        Regex("\\b(notify|notification|remind)\\b", RegexOption.IGNORE_CASE) to "notifications.post",
        Regex("\\b(text|message|sms) (them|him|her|back|me)\\b|\\bsend (a )?(text|message)\\b", RegexOption.IGNORE_CASE) to "messages.sendTo",
        Regex("\\btimer\\b", RegexOption.IGNORE_CASE) to "alarms.timer",
        Regex("\\balarm\\b", RegexOption.IGNORE_CASE) to "alarms.set",
        Regex("\\bvolume\\b", RegexOption.IGNORE_CASE) to "audio.setVolume",
    )

    /** Functions that only read something: their answer is for conditions, not a step on their own. */
    internal fun getter(c: Capability) = c.parameters.none { it.required } && Regex("^(read|what|list|current|the |where|your|whether|who|how|is |returns?)", RegexOption.IGNORE_CASE).containsMatchIn(c.description.trim()) && c.returns != "nil"

    /** apps.X values whose name is in the request. */
    fun appsIn(registry: Registry, request: String): List<String> {
        val t = request.lowercase()
        return registry.symbols().filter { it.available && it.path.startsWith("apps.") && it.path.count { c -> c == '.' } == 1 }
            .filter { s -> listOf(s.path.removePrefix("apps."), s.description).any { n -> n.length > 2 && Regex("\\b" + Regex.escape(n.lowercase()) + "\\b").containsMatchIn(t) } }.map { it.path }.distinct()
    }

    // ---------------- the prompt ----------------

    /** Never changes, so it stays processed in the engine between requests. */
    const val INSTRUCTIONS = """You turn a request into an automation for an Android phone. Reply with JSON only, in this shape:
{"trigger": "...", "options": {...}, "only_if": [...], "steps": [{"do": "...", "with": {...}}], "name": "..."}
- "trigger": when it runs, chosen from the triggers listed. Use "manual" when the request doesn't say when.
- "options": the trigger's settings, only the ones listed for it.
- "only_if": conditions on the event's details, or [] when there are none.
- "steps": exactly what the request asks for, in order, using only the actions listed, with their exact argument names. Nothing extra. A "wait" step pauses for some seconds.
- Text may include details of the event in braces, like "{event.title}".
- "name": two to four words that say what it does."""

    internal fun shape(c: Capability) = c.path + "(" + c.parameters.joinToString { p -> p.name + (if (p.required) "" else "?") + ": " + typeName(p) } + ")"
    internal fun typeName(p: Parameter) = when {
        p.type.startsWith("symbol:") -> "one of " + p.type.removePrefix("symbol:")
        p.type == "any" -> "text or number"
        else -> p.type
    }

    fun prompt(registry: Registry, request: String, list: Shortlist, places: List<String>, gestures: List<String>): String = buildString {
        append("Triggers:\n")
        for (id in list.triggers) {
            val t = TRIGGERS[id]; append("- ").append(id).append(": ").append(t?.about ?: id)
            if (!t?.options.isNullOrEmpty()) append(". options: ").append(t!!.options.joinToString { (k, type) -> "$k (" + when (type) { "time" -> "\"HH:MM\""; "days" -> "list of 1-7, 1 = Monday"; "unit" -> "minutes, hours or days"; "place" -> places.joinToString(" or ").ifEmpty { "a saved place" }; "gesture" -> gestures.joinToString(" or ").ifEmpty { "a saved gesture" }; else -> type } + ")" })
            eventFields(id).takeIf { it.isNotEmpty() }?.let { append(". event: ").append(it.joinToString()) }
            append('\n')
        }
        list.sure?.let { d -> if (d.options.isNotEmpty() || d.conditions.isNotEmpty()) append("(Already worked out: options ").append(Json.encode(d.options)).append(", only_if ").append(d.conditions.joinToString { "${it.field} ${it.op} ${it.value}" }.ifEmpty { "none" }).append(".)\n") }
        append("\nActions:\n")
        if (waits(request) || list.wait) append("- wait(seconds: number)\n")
        for (c in list.actions) {
            val (required, optional) = offered(c, list)
            append("- ").append(c.path).append("(").append((required.map { it.name + ": " + typeName(it) } + optional.map { it.name + "?: " + typeName(it) }).joinToString()).append("): ").append(c.description.substringBefore(". ").take(110)).append('\n')
            (required + optional).forEach { p -> CHOICES[c.path + "." + p.name]?.let { ch -> append("  ").append(p.name).append(": ").append(ch.joinToString { "\"${it.first}\" (${it.second})" }).append('\n') } }
            (required + optional).filter { it.type.startsWith("symbol:") }.forEach { p -> (if (p.type == "symbol:apps") list.apps.takeIf { it.isNotEmpty() } else values(registry, p))?.let { append("  ").append(p.name).append(": ").append(it.joinToString()).append('\n') } }
        }
        append("\nRequest: ").append(request.trim())
    }

    /** The values a symbol argument may take, when there are few enough to list. */
    internal fun values(registry: Registry, p: Parameter): List<String>? {
        val ns = p.type.removePrefix("symbol:")
        if (ns == "apps") return null
        return registry.symbols().filter { it.available && it.path.startsWith("$ns.") && it.path.count { c -> c == '.' } == ns.count { c -> c == '.' } + 1 }.map { it.path }.takeIf { it.isNotEmpty() && it.size <= 30 }
    }

    // ---------------- the grammar ----------------

    private fun lit(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    private fun jsonLit(s: String) = lit("\"" + s + "\"")
    private fun rule(s: String) = s.replace(Regex("[^A-Za-z0-9]"), "-").lowercase()

    fun grammar(registry: Registry, list: Shortlist, places: List<String>, gestures: List<String>): String {
        val r = StringBuilder()
        r.append("""ws ::= [ \t\n]{0,3}
str ::= "\"" ( [^"\\\x7F\x00-\x1F] | "\\" ["\\/nt] ){0,240} "\""
num ::= "-"? [0-9]{1,7} ("." [0-9]{1,3})?
bool ::= "true" | "false"
jv ::= str | num | bool | "[" ws ( jv ( "," ws jv ){0,11} )? ws "]" | "{" ws ( str ":" ws jv ( "," ws str ":" ws jv ){0,7} )? ws "}"
any ::= str | num | bool
hhmm ::= "\"" [0-2] [0-9] ":" [0-5] [0-9] "\""
day ::= [1-7]
days ::= "[" ws day ( "," ws day ){0,6} ws "]"
unit ::= "\"minutes\"" | "\"hours\"" | "\"days\""
op ::= "\"<\"" | "\">\"" | "\"=\"" | "\"!=\"" | "\"contains\""
""")
        fun optType(type: String) = when (type) { "time" -> "hhmm"; "days" -> "days"; "number" -> "num"; "unit" -> "unit"; "place" -> places.joinToString(" | ") { jsonLit(it) }.ifEmpty { "str" }; "gesture" -> gestures.joinToString(" | ") { jsonLit(it) }.ifEmpty { "str" }; else -> "str" }
        val trig = list.triggers.map { id ->
            val name = "t-" + rule(id)
            val opts = TRIGGERS[id]?.options.orEmpty()
            val optRule = if (opts.isEmpty()) "\"{}\"" else "\"{\" ws ( o-${rule(id)} ( \",\" ws o-${rule(id)} )* )? ws \"}\""
            if (opts.isNotEmpty()) r.append("o-${rule(id)} ::= ").append(opts.joinToString(" | ") { (k, t) -> jsonLit(k) + " \":\" ws " + optType(t) }).append('\n')
            val fields = eventFields(id)
            val cond = if (fields.isEmpty()) "\"[]\"" else {
                r.append("c-${rule(id)} ::= \"{\" ws \"\\\"field\\\":\" ws ( ").append(fields.joinToString(" | ") { jsonLit(it) }).append(" ) \",\" ws \"\\\"is\\\":\" ws op \",\" ws \"\\\"value\\\":\" ws any ws \"}\"\n")
                "\"[\" ws ( c-${rule(id)} ( \",\" ws c-${rule(id)} ){0,2} )? ws \"]\""
            }
            r.append("$name ::= ").append(jsonLit(id)).append(" \",\" ws \"\\\"options\\\":\" ws ").append(optRule).append(" \",\" ws \"\\\"only_if\\\":\" ws ").append(cond).append('\n')
            name
        }
        val steps = if (waits(list.request) || list.wait) mutableListOf("s-wait") else mutableListOf()
        r.append("s-wait ::= \"{\" ws \"\\\"do\\\":\" ws \"\\\"wait\\\"\" \",\" ws \"\\\"with\\\":\" ws \"{\" ws \"\\\"seconds\\\":\" ws num ws \"}\" ws \"}\"\n")
        for (c in list.actions) {
            val n = rule(c.path)
            fun value(p: Parameter): String = when {
                p.type == "number" -> "num"; p.type == "boolean" -> "bool"; p.type == "table" -> "jv"; p.type == "any" -> "any"
                p.type == "symbol:apps" && list.apps.isNotEmpty() -> list.apps.joinToString(" | ") { jsonLit(it) }
                CHOICES.containsKey(c.path + "." + p.name) -> CHOICES.getValue(c.path + "." + p.name).joinToString(" | ") { jsonLit(it.first) }
                p.type.startsWith("symbol:") -> values(registry, p)?.joinToString(" | ") { jsonLit(it) } ?: "str"
                else -> "str"
            }
            val (required, optional) = offered(c, list)
            optional.takeIf { it.isNotEmpty() }?.let { r.append("p-$n ::= ").append(it.joinToString(" | ") { p -> jsonLit(p.name) + " \":\" ws ( " + value(p) + " )" }).append('\n') }
            val req = required.joinToString(" \",\" ws ") { p -> jsonLit(p.name) + " \":\" ws ( " + value(p) + " )" }
            val args = when {
                required.isNotEmpty() && optional.isNotEmpty() -> "\"{\" ws $req ( \",\" ws p-$n )* ws \"}\""
                required.isNotEmpty() -> "\"{\" ws $req ws \"}\""
                optional.isNotEmpty() -> "\"{\" ws ( p-$n ( \",\" ws p-$n )* )? ws \"}\""
                else -> "\"{}\""
            }
            r.append("s-$n ::= \"{\" ws \"\\\"do\\\":\" ws ").append(jsonLit(c.path)).append(" \",\" ws \"\\\"with\\\":\" ws ").append(args).append(" ws \"}\"\n")
            steps += "s-$n"
        }
        if (steps.isEmpty()) steps += "s-wait"
        r.append("step ::= ").append(steps.joinToString(" | ")).append('\n')
        r.append("root ::= \"{\" ws \"\\\"trigger\\\":\" ws ( ").append(trig.joinToString(" | ")).append(" ) \",\" ws \"\\\"steps\\\":\" ws \"[\" ws step ( \",\" ws step ){0,${list.maxSteps - 1}} ws \"]\" \",\" ws \"\\\"name\\\":\" ws str ws \"}\"\n")
        return r.toString()
    }

    // ---------------- reading the plan and writing the script ----------------

    internal fun closest(name: String, options: Collection<String>): String? {
        if (name in options) return name
        val n = name.lowercase()
        return options.minByOrNull { distance(n, it.lowercase()) }?.takeIf { distance(n, it.lowercase()) <= maxOf(2, it.length / 3) }
    }
    private fun distance(a: String, b: String): Int {
        val d = IntArray(b.length + 1) { it }
        for (i in 1..a.length) { var prev = d[0]; d[0] = i; for (j in 1..b.length) { val t = d[j]; d[j] = minOf(d[j] + 1, d[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1); prev = t } }
        return d[b.length]
    }

    internal fun json(text: String): JSONObject {
        val t = text.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        return runCatching { JSONObject(t) }.getOrElse { JSONObject(Regex("\\{[\\s\\S]*\\}").find(t)?.value ?: error("The on-device model didn't answer with a plan. Try saying it more simply.")) }
    }
    internal fun plain(v: Any?): Any? = when (v) { JSONObject.NULL -> null; is JSONObject -> v.keys().asSequence().associateWith { plain(v.get(it)) }; is JSONArray -> (0 until v.length()).map { plain(v.get(it)) }; else -> v }

    /** Reads the model's plan; anything not in the shortlist is matched to the nearest real name or left out. */
    fun read(registry: Registry, text: String, list: Shortlist): Plan {
        val o = json(text)
        val trigger = list.sure?.trigger ?: closest(o.optString("trigger", "manual"), list.triggers) ?: closest(o.optString("trigger"), TRIGGERS.keys.toList()) ?: "manual"
        val optionKeys = TRIGGERS[trigger]?.options.orEmpty().map { it.first }
        val optionTypes = TRIGGERS[trigger]?.options.orEmpty().toMap()
        val asked = (list.request + " " + list.known).lowercase()
        val options = list.sure?.options?.takeIf { it.isNotEmpty() } ?: (plain(o.optJSONObject("options")) as? Map<*, *>).orEmpty().mapNotNull { (k, v) -> closest(k.toString(), optionKeys)?.let { it to v } }.toMap()
            .filterValues { it != null && it != "" }
            // Text settings (an app, a device, words) only when the request names them; a guess would make it never run.
            .filter { (k, v) -> optionTypes[k] != "text" || v.toString().lowercase().let { w -> w.length > 1 && asked.contains(w) } }
        val fields = eventFields(trigger)
        val conditions = list.sure?.conditions?.takeIf { it.isNotEmpty() } ?: (plain(o.optJSONArray("only_if")) as? List<*>).orEmpty().mapNotNull { c ->
            val m = c as? Map<*, *> ?: return@mapNotNull null
            val f = closest(m["field"]?.toString().orEmpty().removePrefix("event."), fields) ?: return@mapNotNull null
            Condition(f, m["is"]?.toString()?.takeIf { it in setOf("<", ">", "=", "!=", "contains") } ?: "=", m["value"])
        }
        val byPath = list.actions.associateBy { it.path }
        val steps = (plain(o.optJSONArray("steps")) as? List<*>).orEmpty().mapNotNull { s ->
            val m = s as? Map<*, *> ?: return@mapNotNull null
            val call = m["do"]?.toString().orEmpty()
            val with = (m["with"] as? Map<*, *>).orEmpty()
            if (call == "wait") return@mapNotNull Step("wait", mapOf("seconds" to ((with["seconds"] as? Number) ?: with.values.firstOrNull() as? Number ?: 1)))
            val path = closest(call, byPath.keys) ?: closest(call, registry.capabilities().filter { !HIDDEN.containsMatchIn(it.path) }.map { it.path }) ?: return@mapNotNull null
            val cap = byPath[path] ?: registry.capabilities().first { it.path == path }
            val names = cap.parameters.map { it.name }
            Step(path, with.mapNotNull { (k, v) -> closest(k.toString(), names)?.let { it to v } }.toMap())
        }.map { fixUnits(it, list.request) }.map { step -> step.copy(args = step.args.mapValues { (k, v) -> if (v is String) braces(placeholder(k, v.trim(), fields) ?: Regex("^event\\.(\\w+)$").replace(v.trim()) { m -> if (m.groupValues[1] in fields) "{event.${m.groupValues[1]}}" else m.value }, fields) else v }) }
            .fold(mutableListOf<Step>()) { acc, st -> if (acc.lastOrNull() != st) acc += st; acc }
            // Play and then play/pause would stop it again; a vibration of no length does nothing.
            .let { st -> if (st.any { it.call == "media.play" }) st.filter { it.call != "media.toggle" } else st }
            .map { st -> if (st.call == "device.vibrate" && ((st.args["milliseconds"] as? Number)?.toDouble() ?: 1.0) <= 0.0) st.copy(args = st.args + ("milliseconds" to 500)) else st }
        check(steps.isNotEmpty()) { "The on-device model couldn't work out what the automation should do. Try naming the action, like “turn the torch on” or “say …”." }
        val name = o.optString("name").trim().take(60).ifBlank { steps.first().call.substringAfter('.').replaceFirstChar { it.uppercase() } }
        val source = render(registry, conditions, steps)
        // The request, in the person's own words, describes it better than anything generated from the steps.
        val description = list.request.trim().replaceFirstChar { it.uppercase() }.let { if (it.isEmpty() || it.last() in ".!?") it else "$it." }.take(300)
        return Plan(name, trigger, options, conditions, steps, source, description)
    }

    /**
     * A stand-in the model wrote instead of the event's detail ("number", "sender", "the caller" for who to text back):
     * the event field it means, or null when the value is real text.
     */
    private fun placeholder(arg: String, v: String, fields: List<String>): String? {
        val t = v.lowercase().removePrefix("the ").replace(Regex("[{}<>\\[\\]]"), "").trim()
        t.removePrefix("event.").takeIf { it in fields }?.let { return "{event.$it}" }
        // "missed.number", "caller.number": the field after the dot.
        t.substringAfterLast('.', "").takeIf { it in fields && Regex("^[a-z_]+\\.[a-z_]+$").matches(t) }?.let { return "{event.$it}" }
        if (arg !in setOf("to", "recipient", "number", "contact", "person", "phone")) return null
        if (!Regex("^(caller|callers? number|number|phone( number)?|them|sender|senders? number|user|contact|recipient|person)(_\\w+)?$|^(user|caller|sender)_\\w+$").matches(t)) return null
        return listOf("number", "sender", "fromAddress", "from").firstOrNull { it in fields }?.let { "{event.$it}" }
    }

    /** "10 minute timer" given as seconds = 10: the request's unit wins. */
    private fun fixUnits(s: Step, request: String): Step {
        val t = request.lowercase()
        val keys = listOf("seconds", "milliseconds")
        val k = s.args.keys.firstOrNull { it.toString() in keys } ?: return s
        val v = (s.args[k] as? Number)?.toDouble() ?: return s
        val n = if (v % 1.0 == 0.0) v.toLong().toString() else v.toString()
        val factor = when {
            Regex("\\b$n\\s*(hours?|hrs?|h)\\b").containsMatchIn(t) -> 3600.0
            Regex("\\b$n\\s*(minutes?|mins?|m)\\b").containsMatchIn(t) -> 60.0
            Regex("\\b$n\\s*(seconds?|secs?|s)\\b").containsMatchIn(t) -> 1.0
            else -> return s
        }
        val value = if (k == "milliseconds") v * factor * 1000 else v * factor
        return s.copy(args = s.args + (k to (if (value % 1.0 == 0.0) value.toLong() else value)))
    }

    /** Only {event.<field>} of this trigger stays a value in text; other braces become plain words. A bare event.<field> becomes one too. */
    private fun braces(text: String, fields: List<String>) = Regex("(?<![{\\w.])event\\.(\\w+)(?![\\w}])").replace(text) { m -> if (m.groupValues[1] in fields) "{event.${m.groupValues[1]}}" else m.value }.let { Regex("\\{([^{}]*)\\}").replace(it) { m ->
        val inner = m.groupValues[1].trim()
        val f = inner.removePrefix("event.")
        if (inner.startsWith("event.") && f in fields || inner in fields) "{event.$f}" else inner.replace('_', ' ')
    } }

    /** Text with {event.x} becomes a template string; other text a normal one. */
    private fun text(s: String) = if (Regex("\\{[A-Za-z_][\\w.]*\\}").containsMatchIn(s)) "`" + s.replace("\\", "\\\\").replace("`", "\\`").replace("\n", "\\n") + "`" else LuaSyntax.quote(s)

    private fun value(registry: Registry, p: Parameter?, v: Any?): String = when {
        v == null -> "nil"
        p != null && p.type.startsWith("symbol:") -> {
            val ns = p.type.removePrefix("symbol:"); val s = v.toString()
            val all = registry.symbols().filter { it.available && it.path.startsWith("$ns.") }.map { it.path }
            when {
                s in all -> s
                ns == "apps" -> "apps.resolve(${LuaSyntax.quote(s.removePrefix("apps."))}).app"
                else -> closest(if (s.startsWith("$ns.")) s else "$ns.$s", all) ?: LuaSyntax.quote(s)
            }
        }
        v is Boolean || v is Number -> v.toString()
        v is String && Regex("^\\{event\\.\\w+\\}$").matches(v) -> v.trim('{', '}')
        v is String -> if (p?.type == "number") v.toDoubleOrNull()?.let { if (it % 1.0 == 0.0) it.toLong().toString() else it.toString() } ?: "0" else text(v)
        v is List<*> -> "{" + v.joinToString(", ") { value(registry, null, it) } + "}"
        v is Map<*, *> -> "{" + v.entries.joinToString(", ") { (k, x) -> (k.toString().takeIf { it.matches(Regex("[A-Za-z_]\\w*")) } ?: "[${LuaSyntax.quote(k.toString())}]") + " = " + value(registry, null, x) } + "}"
        else -> LuaSyntax.quote(v.toString())
    }

    fun render(registry: Registry, conditions: List<Condition>, steps: List<Step>): String {
        val lines = steps.map { s ->
            if (s.call == "wait") return@map "wait(${(s.args["seconds"] as? Number)?.let { if (it.toDouble() % 1.0 == 0.0) it.toLong().toString() else it.toString() } ?: "1"})"
            val cap = registry.capabilities().first { it.path == s.call }
            val byName = cap.parameters.associateBy { it.name }
            if (cap.positional) {
                // Plain values in parameter order, up to the last one given.
                val last = cap.parameters.indexOfLast { it.name in s.args || it.required }
                s.call + "(" + cap.parameters.take(last + 1).joinToString(", ") { p -> value(registry, p, s.args[p.name]) } + ")"
            } else if (s.args.isEmpty()) "${s.call}({})"
            else s.call + "({" + cap.parameters.filter { it.name in s.args }.joinToString(", ") { p -> "${p.name} = " + value(registry, byName[p.name], s.args[p.name]) } + "})"
        }
        if (conditions.isEmpty()) return lines.joinToString("\n") + "\n"
        val test = conditions.joinToString(" and ") { c ->
            val left = "event.${c.field}"
            val right = when (val v = c.value) { is Number -> v.toString(); is Boolean -> v.toString(); null -> "nil"; else -> v.toString().toDoubleOrNull()?.takeIf { c.op == "<" || c.op == ">" }?.toString()?.removeSuffix(".0") ?: LuaSyntax.quote(v.toString()) }
            when (c.op) {
                "contains" -> "tostring($left or \"\"):lower():find(${LuaSyntax.quote(c.value.toString().lowercase())}, 1, true)"
                "!=" -> "$left ~= $right"; "=" -> "$left == $right"
                else -> "($left or 0) ${c.op} $right"
            }
        }
        return "if $test then\n" + lines.joinToString("\n") { "  $it" } + "\nend\n"
    }


    /**
     * One more step for a script being written (code, blocks or blueprints): the model sees only the last steps and a
     * few functions; code renders the step. context is the script so far (or its last lines).
     */
    fun nextStep(registry: Registry, context: String, trigger: String, name: String, model: Model, grammar: Boolean): String? {
        val text = name + "\n" + context
        val base = shortlist(registry, text)
        // A pause is never the first step, only one between steps.
        val code = context.lines().any { it.isNotBlank() && !it.trim().startsWith("--") }
        val pause = code && waits(text)
        // Replying needs something to reply to.
        val fits = base.actions.filter { !(it.path.endsWith(".reply") && "canReply" !in eventFields(trigger)) }
        val list = base.copy(triggers = listOf(trigger), actions = fits.take(6), sure = Detected(trigger), request = if (pause) text else "")
        val user = buildString {
            append("Actions:\n")
            if (pause) append("- wait(seconds: number)\n")
            for (c in list.actions) {
                val (required, optional) = offered(c, list)
                append("- ").append(c.path).append("(").append((required.map { it.name + ": " + typeName(it) } + optional.map { it.name + "?: " + typeName(it) }).joinToString()).append("): ").append(c.description.substringBefore(". ").take(100)).append('\n')
                (required + optional).forEach { p -> CHOICES[c.path + "." + p.name]?.let { ch -> append("  ").append(p.name).append(": ").append(ch.joinToString { "\"${it.first}\"" }).append('\n') } }
                (required + optional).filter { it.type.startsWith("symbol:") && it.type != "symbol:apps" }.forEach { p -> values(registry, p)?.let { append("  ").append(p.name).append(": ").append(it.joinToString()).append('\n') } }
            }
            eventFields(trigger).takeIf { it.isNotEmpty() }?.let { append("The event has: ").append(it.joinToString { f -> "event.$f" }).append('\n') }
            if (name.isNotBlank()) append("Automation: ").append(name).append('\n')
            append("\nScript so far:\n").append(context.trim().ifEmpty { "(empty)" }).append("\n\nThe next step:")
        }
        val messages = listOf(mapOf("role" to "system", "content" to NEXT), mapOf("role" to "user", "content" to user))
        val rules = if (grammar) grammar(registry, list, emptyList(), emptyList()).replace(Regex("(?m)^root ::= .*$"), "root ::= step") else null
        val reply = model.ask(messages, rules, 120)
        val step = Regex("\\{[\\s\\S]*\\}").find(reply)?.value ?: return null
        val plan = runCatching { read(registry, "{\"trigger\": \"$trigger\", \"steps\": [$step]}", list.copy(request = text)) }.getOrNull() ?: return null
        if (!pause && plan.steps.singleOrNull()?.call == "wait") return null
        return plan.source.trim().lines().singleOrNull()
    }
    const val NEXT = """You suggest the next step of an automation for an Android phone. Reply with one step as JSON only:
{"do": "<action>", "with": {<its arguments>}}
Use only the actions listed, with their exact argument names. Pick what most likely comes next; don't repeat the last step.
When a comment says what the script should do, do the first part of it the script doesn't do yet."""

    /** One request to a plan, checked; at most [attempts] tries when the plan doesn't hold together. */
    /** [trigger]: already decided (steps for an automation that has one), so the plan only picks steps. */
    fun compose(registry: Registry, request: String, model: Model, grammar: Boolean, places: List<String> = emptyList(), gestures: List<String> = emptyList(), attempts: Int = 2, progress: (String) -> Unit = {}, trigger: String? = null): Plan {
        progress("Picking the trigger and actions")
        val list = shortlist(registry, request).let { l -> if (trigger == null) l else l.copy(triggers = listOf(trigger), sure = Detected(trigger)) }
        progress(list.sure?.let { "Starts " + (TRIGGERS[it.trigger]?.about ?: it.trigger) + ". Choosing the steps" } ?: "Choosing the trigger and steps")
        val messages = listOf(mapOf("role" to "system", "content" to INSTRUCTIONS), mapOf("role" to "user", "content" to prompt(registry, request, list, places, gestures)))
        val rules = if (grammar) grammar(registry, list, places, gestures) else null
        var last: Exception? = null
        repeat(attempts) {
            try { return read(registry, model.ask(messages, rules, 420), list).also { progress("Writing the script") } } catch (e: Exception) { if (e is java.util.concurrent.CancellationException) throw e; last = e; progress("Trying again") }
        }
        throw last ?: IllegalStateException("The on-device model couldn't build it")
    }
}
