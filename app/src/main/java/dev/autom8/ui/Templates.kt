package dev.autom8.ui

import dev.autom8.Autom8App
import dev.autom8.data.Automation

/** [source] may depend on the app (e.g. which AI profiles exist); [lua] opens the result in the Lua editor. */
data class Template(val title: String, val description: String, val trigger: String = "manual", val grants: Set<String> = emptySet(), val lua: Boolean = false, val triggerOptions: Map<String, Any?> = emptyMap(), val source: (Autom8App) -> String) {
    fun create(app: Autom8App) = Automation(name = title, source = source(app), trigger = trigger, grants = grants)
}

/** Starter flows. Steps run at top level, so Run works for testing whatever the trigger is. */
object Templates {
    /** The first AI profile that can see images: a cloud profile the user set up, else Gemini Nano, else a placeholder. */
    private fun visionProfile(app: Autom8App): String =
        app.integrations.preferredProfile()?.name ?: if (app.db.get("settings", "geminiNano") == "Available") "GeminiNano" else "Claude"

    /** A few ready-made automations that need nothing set up first, for an empty start. They arrive switched off. */
    val STARTERS = listOf("Low battery warning", "Read it later list", "Quiet nights")
    fun addStarters(app: Autom8App): Int = all.filter { it.title in STARTERS }.count { t ->
        val a = t.create(app).copy(enabled = false); app.db.save(a)
        if (t.triggerOptions.isNotEmpty()) dev.autom8.runtime.TriggerOptions.set(app, a.id, t.triggerOptions); true
    }

    val all = listOf(
        Template("Screen agent", "Tell it what to do in plain words; it operates the phone (or one app) by itself, reading the app's buttons and looking at the screen.",
            grants = setOf("uiControl", "ai", "network", "secrets", "launch"), lua = true) { app -> SCREEN_AGENT.replace("__PROFILE__", visionProfile(app)) },
        Template("Scheduled check", "Every few hours the screen agent checks something in an app and notifies you only when it changes (e.g. your rota).",
            "interval", setOf("uiControl", "ai", "network", "secrets", "launch", "notifications"), lua = true, triggerOptions = mapOf("every" to 6, "unit" to "hours")) { app -> SCHEDULED_CHECK.replace("__PROFILE__", visionProfile(app)) },
        Template("Low battery warning", "Notify when the battery drops below 20% and isn't charging.", "battery.changed", setOf("notifications")) { """
            -- Runs whenever the battery level changes
            local battery = device.battery()
            if battery.percent < 20 and battery.charging ~= device.Charging.Charging then
              notifications.post({
                title = "Battery low",
                message = `Battery is at {battery.percent}%. Plug in soon.`,
                priority = notifications.Priority.High
              })
            end
        """.trimIndent() + "\n" },
        Template("Keyword alert", "Highlight notifications that mention a word you care about.", "notification.received", setOf("notificationEvents", "notifications")) { """
            -- Change the word to watch for
            local word = "urgent"
            if string.contains(string.lower(tostring(event.text)), word) then
              notifications.post({
                title = `Mentioned: {word}`,
                message = `{event.title}: {event.text}`,
                priority = notifications.Priority.High
              })
            end
        """.trimIndent() + "\n" },
        Template("Read it later list", "Share any link or text to Autom8 (from a browser, a chat, anywhere) and it's added to a list you can read back.", "share.received", setOf("notifications")) { """
            -- Runs when you pick Autom8 in another app's Share menu
            local item = event.url ~= "" and event.url or event.text
            local list = storage.get("readlater") or {}
            table.insert(list, { what = item, title = event.subject, at = time.now() })
            storage.set("readlater", list)
            notifications.post({ title = "Saved for later", message = `{#list} saved. Latest: {item}` })
        """.trimIndent() + "\n" },
        Template("Quiet nights", "Set the ringer to vibrate when the screen turns off after 11pm.", "screen.off", setOf("deviceControl")) { """
            local hour = time.date().hour
            if hour >= 23 or hour < 7 then
              audio.setRinger(audio.Ringer.Vibrate)
              log.info("Ringer set to vibrate")
            end
        """.trimIndent() + "\n" },
    )

    private val SCHEDULED_CHECK = """
-- SCHEDULED CHECK
-- Runs on the trigger's schedule (tap ⚙ on the trigger to change "every 6 hours").
-- The agent does the task and you're notified only when the answer changes.

local check = agent.check({
  task = "Open the app and tell me my next three shifts (dates and times)",
  app = nil,                       -- e.g. apps.UKGPro
  profile = ai.profiles.__PROFILE__,
  title = "Your rota changed",
  -- recording = "Check rota",     -- replay a recording instead of asking the AI each time
  -- secrets = {"work.password"},
})

log.info(check.changed and "Changed:" or "Same as before:", check.result)
return check.result
""".trimStart()

    /** Screen agent: the agent library does the work; every option is listed so it's easy to change. */
    private val SCREEN_AGENT = """
-- SCREEN AGENT
-- Describe a task in plain words and the agent operates the phone by itself.
-- It reads the app's own buttons, text and fields, looks at the screen, and
-- does one action at a time until it's done.
-- Needs: Autom8 UI automation on (Settings → Accessibility) and an AI profile
-- that can see images. With Shizuku it works on a hidden background screen:
-- watch it, take over or stop it from Autom8.

local result = agent.run({
  task = "Open Settings and turn on dark mode",
  app = nil,                       -- e.g. apps.Settings to stay inside one app
  open = nil,                      -- e.g. apps.Outlook to open it first (the AI can still switch apps)
  apps = nil,                      -- e.g. {apps.Teams, apps.Outlook}: apps the AI can open by name
  secrets = nil,                   -- e.g. {"work.password"}: saved secrets it may type into password boxes
  profile = ai.profiles.__PROFILE__,
  background = true,               -- false = use the real screen
  maxSteps = 25,
  screenshot = "auto",             -- only when needed (fastest); true = every step; false = never
  -- extraRules = "Always reply in English",
  -- onStep = function(step, action, screen) log.info(step, action.action) end,
})

log.info("Result:", result)
""".trimStart()
}
