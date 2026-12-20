package dev.autom8.ui

import dev.autom8.data.Json
import dev.autom8.runtime.Effects

/**
 * One plain sentence for what a run did, built from its trigger and the calls it made:
 * "Turned on Do Not Disturb because it was 23:00", "Tried to send a message, but …".
 */
internal object RunStory {
    data class Story(val trigger: String, val event: Map<String, Any?>, val calls: List<Pair<String, String>>, val more: Int = 0, val test: Boolean = false)

    fun decode(json: String): Story? {
        if (json.isBlank()) return null
        val m = runCatching { Json.decode(json) as? Map<*, *> }.getOrNull() ?: return null
        val calls = (m["c"] as? List<*>).orEmpty().mapNotNull { (it as? List<*>)?.takeIf { l -> l.isNotEmpty() }?.let { l -> l[0].toString() to (l.getOrNull(1)?.toString() ?: "") } }
        return Story(m["t"]?.toString().orEmpty(), (m["e"] as? Map<*, *>).orEmpty().entries.associate { it.key.toString() to it.value }, calls, (m["n"] as? Number)?.toInt() ?: 0, m["test"] == true)
    }

    /** A phrase for one call: its verb and the rest, e.g. ("turn", "on Do Not Disturb"). */
    fun phrase(path: String, summary: String, label: (String) -> String = ::friendlyAction): Pair<String, String> {
        val first = summary.substringBefore(" · ").trim()
        fun quoted(s: String) = if (s.isBlank()) "" else " “${s.take(40)}”"
        return when (path) {
            "device.doNotDisturb" -> if (first.equals("off", true)) "turn" to "off Do Not Disturb" else "turn" to "on Do Not Disturb"
            "device.flashlight" -> "turn" to when (first) { "true" -> "on the flashlight"; "false" -> "off the flashlight"; else -> "the flashlight on or off" }
            "shizuku.setWiFi" -> "turn" to (if (first == "false") "off Wi-Fi" else "on Wi-Fi")
            "shizuku.setBluetooth" -> "turn" to (if (first == "false") "off Bluetooth" else "on Bluetooth")
            "notifications.post" -> "show" to "a notification" + quoted(first)
            "device.toast" -> "show" to "a message" + quoted(first)
            "tts.speak" -> "say" to quoted(first).trim().ifEmpty { "something out loud" }
            "apps.launch", "shizuku.launchApp" -> "open" to first.ifBlank { "an app" }
            "apps.openLink" -> "open" to "a link"
            "http.request" -> "send" to "a web request" + (Regex("https?://([^/\\s]+)").find(summary)?.groupValues?.get(1)?.let { " to $it" } ?: "")
            "automations.run", "automations.start" -> "run" to first.ifBlank { "another automation" }
            "audio.setRinger" -> "set" to "the ringer to ${first.lowercase().ifBlank { "a mode" }}"
            "audio.setVolume" -> "change" to "the volume"
            "device.vibrate" -> "vibrate" to ""
            "sound.listen" -> "start" to "listening"
            "sound.stop" -> "stop" to "listening"
            "sound.pause" -> "pause" to "listening"
            "sound.resume" -> "resume" to "listening"
            "sound.play" -> "play" to "a sound"
            "overlay.show" -> "show" to "something over other apps"
            "overlay.close" -> "take" to "away what it showed over other apps"
            "overlay.send" -> "update" to "what it shows over other apps"
            "watch.vibrate" -> "vibrate" to "your watch"
            "watch.play" -> "play" to "something on your watch"
            "watch.tapTime" -> if (summary.contains("test")) "play" to "the time on your watch" else "set" to "up the time on your watch"
            "time.sleep" -> "wait" to ""
            "storage.set", "storage.delete", "storage.increment" -> "save" to "a value"
            "data.set", "data.increment" -> "update" to "the shared value" + (if (first.isNotBlank()) " $first" else "")
            "addons.emit" -> "tell" to "other add-ons that something happened"
            "addons.show" -> "show" to "a page"
            else -> {
                val l = label(path)
                // Labels read as instructions ("Send a message"); ones that don't ("Web request", "Wi-Fi on/off") are done as "use …".
                val verb = l.substringBefore(' ').lowercase()
                if (verb in PAST && ' ' in l) verb to l.substringAfter(' ') else "use" to "“$l”"
            }
        }
    }

    private val PAST = mapOf(
        "show" to "showed", "send" to "sent", "set" to "set", "turn" to "turned", "open" to "opened", "play" to "played", "post" to "posted",
        "make" to "made", "get" to "got", "read" to "read", "run" to "ran", "start" to "started", "speak" to "spoke", "say" to "said", "take" to "took",
        "add" to "added", "delete" to "deleted", "remove" to "removed", "copy" to "copied", "tap" to "tapped", "write" to "wrote", "ask" to "asked",
        "wait" to "waited", "change" to "changed", "stop" to "stopped", "press" to "pressed", "find" to "found", "increase" to "increased",
        "reply" to "replied", "save" to "saved", "draw" to "drew", "render" to "rendered", "flash" to "flashed", "wake" to "woke", "vibrate" to "vibrated",
        "share" to "shared", "download" to "downloaded", "export" to "exported", "rename" to "renamed", "text" to "texted", "message" to "messaged",
        "clear" to "cleared", "do" to "did", "look" to "looked", "create" to "created", "pause" to "paused", "resume" to "resumed", "dismiss" to "dismissed",
        "snooze" to "snoozed", "connect" to "connected", "disconnect" to "disconnected", "toggle" to "toggled", "record" to "recorded",
        "transcribe" to "transcribed", "remember" to "remembered", "forget" to "forgot", "pick" to "picked", "verify" to "verified", "list" to "listed",
        "update" to "updated", "use" to "used", "tell" to "told", "handle" to "handled", "convert" to "converted", "recall" to "recalled", "force-stop" to "force-stopped",
    )
    private fun past(verb: String) = PAST[verb] ?: (verb + "ed")
    private fun join(verb: String, rest: String) = if (rest.isBlank()) verb else "$verb $rest"

    /** "Turned on Do Not Disturb" for a call that was made. */
    fun did(path: String, summary: String): String = phrase(path, summary).let { (v, r) -> join(past(v), r) }
    /** "turn on Do Not Disturb" for one that would be, or was attempted. */
    fun todo(path: String, summary: String): String = phrase(path, summary).let { (v, r) -> join(v, r) }

    /** Why it ran, finishing "… because <this>". */
    /** An app's name for its package (set once the app starts); older runs stored the package when no name was known. */
    @Volatile var appLabel: (String) -> String = { it }
    private val PACKAGE = Regex("^[a-z][a-z0-9_]*(\\.[a-z0-9_]+)+$")
    fun because(trigger: String, e: Map<String, Any?>, label: (String) -> String = ::triggerLabel): String {
        fun s(k: String) = e[k]?.toString()?.takeIf { it.isNotBlank() }?.let { v -> if ((k == "appName" || k == "app") && PACKAGE.matches(v)) appLabel(v) else v }
        fun clock() = (e["time"] as? Number)?.toLong()?.let { java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(it)) }
        return when (trigger) {
            "manual", "" -> s("caller")?.let { "$it started it" } ?: "you started it"
            "time.daily" -> "it was ${s("time") ?: clock() ?: "time"}"
            "interval" -> (e["every"] as? Number)?.toDouble()?.let { m -> if (m >= 60 && m % 60 == 0.0) "it runs every ${(m / 60).toLong()} hour${if (m == 60.0) "" else "s"}" else "it runs every ${m.toLong()} minute${if (m == 1.0) "" else "s"}" } ?: "it was time for its regular run"
            "scheduled" -> "it was time for its regular run"
            "power.connected" -> "the charger was plugged in"
            "power.disconnected" -> "the charger was unplugged"
            "battery.changed" -> s("percent")?.let { "the battery was at $it%" } ?: "the battery level changed"
            "screen.on" -> "the screen turned on"
            "screen.off" -> "the screen turned off"
            "device.boot" -> "the phone restarted"
            "device.shake" -> "the phone was shaken"
            "sound.heard" -> when (s("gesture")) { "wave" -> "a hand waved near the phone"; "toward" -> "something came towards the phone"; "away" -> "something moved away from the phone"; else -> "it heard " + (s("detector") ?: "a sound") }
            "headphones.connected" -> "headphones were plugged in"
            "headphones.disconnected" -> "headphones were removed"
            "wifi.connected" -> "the phone joined " + (s("ssid") ?: "Wi-Fi")
            "wifi.disconnected" -> "the phone left " + (s("ssid") ?: "Wi-Fi")
            "bluetooth.connected" -> (s("device") ?: "a Bluetooth device") + " connected"
            "bluetooth.disconnected" -> (s("device") ?: "a Bluetooth device") + " disconnected"
            "bluetooth.battery" -> (s("device") ?: "a Bluetooth device") + " reported " + (s("percent") ?: "?") + "% battery"
            "location.enter" -> "you arrived at " + (s("place") ?: "a place")
            "location.exit" -> "you left " + (s("place") ?: "a place")
            "notification.received", "notification.words" -> "a notification arrived" + (s("appName")?.let { " from $it" } ?: "")
            "notification.removed" -> "a notification went away" + (s("appName")?.let { " from $it" } ?: "")
            "media.changed" -> when (s("change")) { "track" -> "the track changed" + (s("title")?.let { " to $it" } ?: ""); "playing" -> "playback started"; "paused" -> "playback paused"; "stopped" -> "playback stopped"; else -> "the track jumped" }
            "messages.received" -> "a message arrived" + (s("sender")?.let { " from $it" } ?: "")
            "call.ringing" -> "the phone rang"
            "call.ended" -> "a call ended"
            "sun.rise" -> "the sun rose"
            "sun.set" -> "the sun set"
            "calendar.start" -> (s("title")?.let { "“$it” started" } ?: "a calendar event started")
            "calendar.before" -> (s("title")?.let { "“$it” was coming up" } ?: "a calendar event was coming up")
            "custom" -> s("name")?.let { "“$it” was fired" } ?: "its trigger was fired"
            "webhook" -> "a webhook message arrived"
            "android.broadcast" -> when (val act = s("action")?.substringAfterLast('.')) {
                "RINGER_MODE_CHANGED" -> "the sound mode changed"; "VOLUME_CHANGED_ACTION" -> "the volume changed"; "AIRPLANE_MODE" -> "airplane mode changed"
                "TIMEZONE_CHANGED" -> "the time zone changed"; "DATE_CHANGED" -> "the date changed"; "LOCALE_CHANGED" -> "the language changed"
                "ACTION_POWER_SAVE_MODE_CHANGED", "POWER_SAVE_MODE_CHANGED" -> "battery saver changed"; "DOWNLOAD_COMPLETE" -> "a download finished"
                null -> "the phone sent a system event"; else -> "the phone sent a system event ($act)"
            }
            "setting.changed" -> (s("name") ?: "a setting") + " changed to " + (s("value") ?: "nothing")
            "content.changed" -> "shared data changed"
            "voice.command" -> s("text")?.let { "you said “$it”" } ?: "you gave a voice command"
            "automation.finished" -> (s("name") ?: "another automation") + when (e["succeeded"]) { true -> " finished"; false -> " failed"; else -> " finished" }
            "email.received" -> "an email arrived" + (s("from")?.let { " from $it" } ?: "")
            "share.received" -> "something was shared to Autom8"
            "time.once" -> "it was time"
            else -> "of “${label(trigger)}”"
        }
    }

    /** The sentence for a finished (or failed) run. */
    fun sentence(story: Story, state: String, error: String): String {
        val reason = because(story.trigger, story.event)
        val effects = story.calls.filter { Effects.hasEffect(it.first) }.let { list -> list.filterIndexed { i, c -> i == 0 || c != list[i - 1] } }
        val failed = state == "failed" || state == "interrupted"
        if (failed) {
            val why = error.lineSequence().firstOrNull().orEmpty().trim().replace(Regex("^Line \\d+:\\s*"), "").removeSuffix(".").take(160).let { e -> if (e.length > 1 && e[1].isUpperCase()) e else e.replaceFirstChar { it.lowercase() } }.ifEmpty { "it stopped" }
            val attempt = effects.lastOrNull()?.let { todo(it.first, it.second) } ?: "run"
            return "Tried to $attempt, but $why"
        }
        if (state == "cancelled") return "Stopped before it finished" + (effects.takeIf { it.isNotEmpty() }?.let { " (it had " + did(it.last().first, it.last().second) + ")" } ?: "")
        if (effects.isEmpty()) return if (story.calls.isEmpty()) "Ran because $reason" else "Checked things because $reason, and changed nothing"
        // Two calls that read the same ("set up the time on your watch" twice) are said once.
        val phrases = effects.distinct().map { did(it.first, it.second) }.distinct()
        val shown = phrases.take(3)
        val extra = phrases.size - shown.size + story.more
        val list = when {
            extra > 0 -> shown.joinToString(", ") + " and $extra more thing${if (extra == 1) "" else "s"}"
            shown.size == 1 -> shown[0]
            else -> shown.dropLast(1).joinToString(", ") + " and " + shown.last()
        }
        return list.replaceFirstChar { it.uppercase() } + " because $reason"
    }

    /** The sentence for a run, or null for runs that didn't record what they did. */
    fun of(run: dev.autom8.data.Run): String? = if (run.state == "running" || run.state == "queued" || run.state == "skipped") null else decode(run.story)?.let { sentence(it, run.state, run.error) }
}
