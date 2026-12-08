package dev.autom8.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import dev.autom8.core.Capability
import dev.autom8.workflow.*

internal data class Category(val id: String, val title: String, val icon: ImageVector, val color: Color, val namespaces: Set<String>)

internal val ActionCategories = listOf(
    Category("input", "Ask the user", Icons.Outlined.QuestionAnswer, Accent.Trigger, setOf("input")),
    Category("notify", "Notifications", Icons.Outlined.Notifications, Accent.Device, setOf("notifications")),
    Category("messages", "Messages", Icons.Outlined.Forum, Accent.Messages, setOf("messages", "whatsapp", "discord", "sms", "people")),
    Category("ai", "AI & memory", Icons.Outlined.AutoAwesome, Accent.Ai, setOf("ai", "assistant", "needle", "memory")),
    Category("speech", "Speech", Icons.Outlined.RecordVoiceOver, Accent.Speech, setOf("tts", "stt")),
    Category("device", "Device & sound", Icons.Outlined.PhoneAndroid, Accent.Device, setOf("device", "audio", "system", "media", "music", "alarms", "clipboard")),
    Category("render", "Graphics", Icons.Outlined.ViewInAr, Accent.Ai, setOf("render")),
    Category("integrations", "Calendar, contacts & home", Icons.Outlined.CalendarMonth, Accent.Data, setOf("calendar", "contacts", "homeassistant", "webhook")),
    Category("automations", "Other automations", Icons.Outlined.AccountTree, Accent.Logic, setOf("automations")),
    Category("apps", "Apps & screen", Icons.Outlined.Apps, Accent.Device, setOf("apps", "ui", "agent")),
    Category("assets", "Assets & media", Icons.Outlined.PermMedia, Accent.Speech, setOf("assets")),
    Category("data", "Data & storage", Icons.Outlined.Storage, Accent.Data, setOf("data", "storage", "json", "secrets")),
    Category("web", "Web", Icons.Outlined.Public, Accent.Web, setOf("http")),
    Category("time", "Time & log", Icons.Outlined.Schedule, Accent.Note, setOf("time", "log", "events")),
    Category("sensors", "Sensors", Icons.Outlined.Sensors, Accent.Device, setOf("sensors")),
    Category("vpn", "VPN", Icons.Outlined.VpnLock, Accent.Web, setOf("vpn")),
    Category("shizuku", "Shizuku", Icons.Outlined.AdminPanelSettings, Accent.Device, setOf("shizuku")),
)
internal fun categoryOf(path: String) = ActionCategories.firstOrNull { path.substringBefore('.') in it.namespaces }

/** Functions not offered as action blocks: the trigger hat replaces events.on, and `event` replaces events.current. */
internal val HiddenActions = setOf("events.on", "events.current")

private val friendly = mapOf(
    "log.info" to "Write to log", "log.debug" to "Write debug log", "log.error" to "Write error to log",
    "storage.get" to "Recall private value", "storage.set" to "Remember private value", "storage.keys" to "List private values", "storage.delete" to "Forget private value", "storage.increment" to "Increase private counter",
    "json.encode" to "Convert to JSON text", "json.decode" to "Read JSON text",
    "device.battery" to "Get battery status", "device.connectivity" to "Get network type", "device.vibrate" to "Vibrate", "device.flashlight" to "Flashlight on/off", "device.openSettings" to "Open a settings page",
    "sensors.read" to "Read a sensor", "sensors.sample" to "Record a sensor", "sensors.waitFor" to "Wait for motion / a reading", "sensors.list" to "List sensors", "overlay.mood" to "Show a feeling on screen",
    "vpn.connect" to "Connect VPN", "vpn.disconnect" to "Disconnect VPN", "vpn.toggle" to "Toggle VPN", "vpn.status" to "VPN status", "vpn.waitFor" to "Wait for VPN",
    "vpn.send" to "Send VPN command", "vpn.supported" to "VPN takes commands?", "vpn.openSettings" to "Open VPN settings",
    "apps.launch" to "Open an app", "apps.resolve" to "Look up an app", "apps.openLink" to "Open a link",
    "notifications.post" to "Show a notification", "notifications.cancel" to "Remove a notification",
    "notifications.list" to "Read notifications", "notifications.reply" to "Reply to a notification", "notifications.press" to "Press a notification button",
    "notifications.open" to "Open a notification", "notifications.dismiss" to "Dismiss a notification", "notifications.dismissAll" to "Clear notifications", "notifications.snooze" to "Snooze a notification",
    "http.request" to "Web request", "secrets.get" to "Read a secret",
    "time.sleep" to "Wait", "time.now" to "Get current time", "time.date" to "Get date & time",
    "events.current" to "Get trigger details", "events.on" to "Handle an event",
    "data.get" to "Get shared value", "data.set" to "Set shared value", "data.increment" to "Increase shared counter",
    "audio.volume" to "Get volume", "audio.setVolume" to "Set volume", "audio.ringer" to "Get ringer mode", "audio.setRinger" to "Set ringer mode",
    "system.get" to "Read system setting", "system.set" to "Change system setting",
    "shizuku.status" to "Shizuku status", "shizuku.identity" to "Verify Shizuku", "shizuku.getSetting" to "Read protected setting", "shizuku.setSetting" to "Change protected setting",
    "shizuku.setWiFi" to "Wi-Fi on/off", "shizuku.setBluetooth" to "Bluetooth on/off", "shizuku.launchApp" to "Open app (privileged)", "shizuku.forceStop" to "Force-stop an app",
    "ui.perform" to "Press a system button", "ui.findText" to "Find text on screen", "ui.clickText" to "Tap text on screen", "ui.tap" to "Tap a screen position",
    "messages.read" to "Read conversation", "messages.current" to "Get incoming message", "messages.reply" to "Reply to message", "messages.send" to "Send a message",
    "whatsapp.read" to "Read WhatsApp chat", "whatsapp.reply" to "Reply on WhatsApp", "discord.read" to "Read Discord chat", "discord.reply" to "Reply on Discord",
    "sms.read" to "Read SMS", "sms.send" to "Send SMS",
    "messages.sendTo" to "Message a person", "sms.sendTo" to "Text a person", "whatsapp.sendTo" to "WhatsApp a person", "discord.sendTo" to "Discord DM a person",
    "calendar.events" to "Get calendar events", "calendar.add" to "Add a calendar event", "calendar.delete" to "Delete a calendar event", "calendar.list" to "List calendars", "contacts.find" to "Find a contact",
    "homeassistant.state" to "Home Assistant: get state", "homeassistant.call" to "Home Assistant: do something", "webhook.send" to "Send a webhook",
    "automations.run" to "Run another automation", "automations.start" to "Start another automation", "automations.list" to "List automations",
    "render.draw" to "Draw 2D graphics", "render.scene" to "Render a 3D scene", "render.html" to "Render HTML to an image", "render.show" to "Show on screen",
    "device.edgeLight" to "Edge lighting", "device.flash" to "Flash the torch", "device.wake" to "Wake the screen", "device.toast" to "Show a toast", "device.state" to "Phone state", "device.doNotDisturb" to "Do Not Disturb",
    "clipboard.set" to "Copy to clipboard", "clipboard.get" to "Read clipboard", "media.play" to "Play media", "media.pause" to "Pause media", "media.toggle" to "Play/pause media", "media.next" to "Next track", "media.previous" to "Previous track", "media.stop" to "Stop media", "media.nowPlaying" to "What's playing",
    "alarms.set" to "Set an alarm", "alarms.timer" to "Start a timer", "notifications.cancel" to "Remove a notification",
    "agent.run" to "Do a task with AI (screen agent)", "agent.look" to "Look at the screen", "agent.find" to "Find on screen", "agent.tapText" to "Tap text on screen", "agent.waitFor" to "Wait for text on screen", "agent.decide" to "Ask AI for the next action", "agent.act" to "Do a screen action",
    "stt.transcribe" to "Transcribe speech", "assets.save" to "Save as asset", "assets.append" to "Add a line to a text asset", "assets.download" to "Download a file", "assets.export" to "Export to phone storage", "assets.rename" to "Rename asset", "assets.delete" to "Delete asset",
    "people.list" to "List saved people", "people.get" to "Get person details", "people.save" to "Save a person",
    "memory.history" to "Recall conversation memory", "memory.append" to "Add to memory", "memory.clear" to "Clear memory",
    "ai.chat" to "Ask AI", "assistant.reply" to "Reply with AI", "assistant.report" to "Send to assistant", "needle.route" to "Pick tools with Needle",
    "input.ask" to "Ask for input", "assets.info" to "Get asset details", "assets.read" to "Read text asset", "assets.list" to "List assets",
    "audio.play" to "Play a sound", "audio.stop" to "Stop sound", "system.setWallpaper" to "Set wallpaper", "apps.share" to "Share to an app", "ui.screenshot" to "Take a screenshot",
    "tts.speak" to "Speak text", "tts.synthesize" to "Create speech audio", "tts.play" to "Play speech audio",
)
internal fun friendlyAction(path: String): String = friendly[path]
    ?: (path.substringAfterLast('.').replace(Regex("([a-z])([A-Z])"), "$1 $2").replaceFirstChar { it.uppercase() } + " · " + path.substringBefore('.'))

internal fun actionIcon(path: String): ImageVector = when (path) {
    "time.sleep" -> Icons.Outlined.HourglassTop
    "log.info", "log.debug", "log.error" -> Icons.AutoMirrored.Outlined.Notes
    "notifications.post" -> Icons.Outlined.NotificationAdd
    "tts.speak", "audio.play" -> Icons.AutoMirrored.Outlined.VolumeUp
    "system.setWallpaper" -> Icons.Outlined.Wallpaper
    "apps.share" -> Icons.Outlined.Share
    "ui.screenshot" -> Icons.Outlined.Screenshot
    "device.vibrate" -> Icons.Outlined.Vibration
    "device.flashlight" -> Icons.Outlined.FlashlightOn
    "apps.launch", "shizuku.launchApp" -> Icons.Outlined.OpenInNew
    "apps.openLink" -> Icons.Outlined.Link
    "http.request" -> Icons.Outlined.Public
    "ai.chat", "assistant.reply", "assistant.report" -> Icons.Outlined.AutoAwesome
    "messages.reply", "messages.send", "whatsapp.reply", "discord.reply", "sms.send" -> Icons.AutoMirrored.Outlined.Send
    else -> categoryOf(path)?.icon ?: Icons.Outlined.PlayArrow
}
internal fun actionColor(path: String): Color = categoryOf(path)?.color ?: Accent.Device

/** Visual language for each block kind. */
internal fun blockColor(b: Block): Color = when (b.kind) {
    BlockKind.Event -> Accent.Trigger
    BlockKind.Condition -> Accent.Logic
    BlockKind.Loop -> Accent.Loop
    BlockKind.Function -> Accent.Function
    BlockKind.Section -> Accent.Note
    BlockKind.Variable -> callIn(b.code)?.let { actionColor(it) } ?: if (userCall(b.code) != null) Accent.Function else Accent.Variable
    BlockKind.Action -> if (userCall(b.code) != null) Accent.Function else actionColor(b.title())
    BlockKind.Comment -> Accent.Note
    BlockKind.Lua -> Accent.Lua
}
internal fun blockIcon(b: Block): ImageVector = when (b.kind) {
    BlockKind.Event -> Icons.Outlined.Bolt
    BlockKind.Condition -> Icons.Outlined.CallSplit
    BlockKind.Loop -> when (Loops.parse(b.header)) { is Loops.ForEach -> Icons.AutoMirrored.Outlined.FormatListBulleted; is Loops.While -> Icons.Outlined.Loop; else -> Icons.Outlined.Repeat }
    BlockKind.Function -> Icons.Outlined.Functions
    BlockKind.Section -> Icons.Outlined.ViewAgenda
    BlockKind.Variable -> callIn(b.code)?.let { actionIcon(it) } ?: if (userCall(b.code) != null) Icons.Outlined.Functions else Icons.Outlined.DataObject
    BlockKind.Action -> if (userCall(b.code) != null) Icons.Outlined.Functions else actionIcon(b.title())
    BlockKind.Comment -> Icons.Outlined.StickyNote2
    BlockKind.Lua -> if (b.code.trim().startsWith("return")) Icons.AutoMirrored.Outlined.KeyboardReturn else Icons.Outlined.Code
}

/** Built-in Lua names that aren't the flow's own functions. */
private val builtinCalls = setOf("print", "wait", "tostring", "tonumber", "type", "typeof", "pairs", "ipairs", "pcall", "error", "assert", "select", "require", "next", "xpcall", "setmetatable", "getmetatable")
/** A call to one of the flow's own functions: `greet("Sam")` or `local x = add(1, 2)` (no namespace, not a Lua built-in). */
internal fun userCall(code: String): Functions.Call? {
    val name = Regex("^\\s*(?:(?:local\\s+)?[A-Za-z_]\\w*\\s*=\\s*)?([A-Za-z_]\\w*)\\s*\\(").find(code)?.groupValues?.get(1) ?: return null
    if (name in builtinCalls || name in dev.autom8.workflow.Conditions.LuaKeywords) return null
    return Functions.parseCall(code.trim(), listOf(name))
}

/** The capability path of `path(args)` or `local x = path(args)`, if the statement is a single call. */
internal fun callIn(code: String): String? {
    val rhs = Variables.parseAssignment(code)?.value ?: code.trim()
    return Regex("^([A-Za-z_][\\w.]*)\\s*\\([\\s\\S]*\\)\\s*;?$").matchEntire(rhs.trim())?.groupValues?.get(1)?.takeIf { '.' in it }
}

internal fun kindLabel(b: Block): String = when (b.kind) {
    BlockKind.Event -> "Event handler"
    BlockKind.Condition -> if (b.elseHeader.isNotEmpty()) "If / otherwise" else "If"
    BlockKind.Loop -> when (Loops.parse(b.header)) { is Loops.Repeat -> "Repeat"; is Loops.ForEach -> "For each"; is Loops.While -> "While"; null -> "Loop" }
    BlockKind.Function -> "Function"
    BlockKind.Section -> "Section"
    BlockKind.Variable -> if (callIn(b.code) != null) "Action" else if (userCall(b.code) != null) "Call function" else "Variable"
    BlockKind.Action -> if (userCall(b.code) != null) "Call function" else categoryOf(b.title())?.title ?: "Action"
    BlockKind.Comment -> "Note"
    BlockKind.Lua -> if (b.code.trim().startsWith("return")) "Return" else "Lua code"
}

/** One-line sentence describing what the block does. */
internal fun blockTitle(b: Block, trigger: (String) -> String): String = when (b.kind) {
    BlockKind.Event -> "When " + trigger(b.title()).replaceFirstChar { it.lowercase() }
    BlockKind.Condition -> b.title().let { e -> Conditions.parse(e)?.let { "If " + Conditions.describe(it) } ?: "If $e" }
    BlockKind.Loop -> when (val l = Loops.parse(b.header)) {
        is Loops.Repeat -> "Repeat ${Conditions.describe(l.count)} time${if (l.count == "1") "" else "s"}"
        is Loops.ForEach -> "For each ${l.item} in ${Conditions.describe(l.list)}"
        is Loops.While -> "While " + (Conditions.parse(l.condition)?.let { Conditions.describe(it) } ?: l.condition)
        null -> b.header.trim()
    }
    BlockKind.Section -> b.title()
    BlockKind.Function -> Functions.parse(b.header)?.let { f -> "Function ${f.name}" + if (f.params.isEmpty()) "" else " (" + f.params.joinToString(", ") + ")" } ?: b.header.trim()
    BlockKind.Variable -> {
        val call = callIn(b.code); val a = Variables.parseAssignment(b.code); val change = Variables.parseChange(b.code); val user = userCall(b.code)
        when {
            user != null -> "Call ${user.name}" + (if (user.args.isEmpty()) "" else " with " + user.args.joinToString(", ") { Conditions.describe(it) }) + (user.result?.let { " → $it" } ?: "")
            call != null && a != null -> friendlyAction(call) + " → " + a.name
            change != null -> "Change ${change.name} by ${Conditions.describe(change.amount)}"
            a != null -> "Set ${a.name} to ${Conditions.describe(a.value)}"
            else -> b.title()
        }
    }
    BlockKind.Action -> userCall(b.code)?.let { u -> "Call ${u.name}" + if (u.args.isEmpty()) "" else " with " + u.args.joinToString(", ") { Conditions.describe(it) } }
        ?: friendlyAction(b.title()).let { if (b.title() == "time.sleep") "Wait " + actionSummary(b) + " s" else it }
    BlockKind.Comment -> b.title()
    BlockKind.Lua -> b.code.trim().let { c -> if (c == "return") "Stop the function here" else if (c.startsWith("return ")) "Return " + Conditions.describe(c.removePrefix("return ").trim()) else "Lua code" }
}

internal fun actionSummary(block: Block): String {
    val call = block.code.trim().let { Variables.parseAssignment(it)?.takeIf { a -> callIn(block.code) != null }?.value ?: it }
    val raw = call.substringAfter('(').trim().removeSuffix(")").trim().removePrefix("{").removeSuffix("}")
    return LuaSyntax.split(raw).filterNot { it.contains("event.messageId") }.take(3).joinToString(" · ") { field ->
        val value = if (Regex("^[A-Za-z_]\\w*\\s*=").containsMatchIn(field)) field.substringAfter('=').trim() else field.trim()
        LuaSyntax.unquote(value)?.take(80) ?: Conditions.describe(value)
    }
}
