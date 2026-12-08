package dev.autom8.ai

import android.content.Context
import dev.autom8.autom8
import java.util.concurrent.locks.ReentrantLock

/**
 * The Gemini app on this phone as an AI model (your Google account instead of the paid API): the conversation is
 * typed into a temporary chat on the hidden screen and the answer read back (assets/lib/geminiapp.lua). One at a time.
 */
object GeminiApp {
    const val ID = "gemini-app"
    private val lock = ReentrantLock()
    val model = dev.autom8.ai.LocalModels.Model(ID, "GeminiApp", "Gemini app", "Your Gemini app (no API costs; slower)", 0.0, "Google")
    val profile = dev.autom8.data.AiProfile(ID, "GeminiApp", "gemini-app", "", ID, "")

    fun installed(context: Context) = runCatching { context.packageManager.getPackageInfo("com.google.android.apps.bard", 0); true }.getOrDefault(false)

    /** Opens Gemini on the hidden screen ahead of the first question (it takes a few seconds to start). */
    fun warm(context: Context) {
        if (!installed(context) || !lock.tryLock()) return
        try { runCatching { lua(context, "geminiapp.warm()", emptyMap<String, Any?>(), timeout = 30_000L) }; chatKey = 0; sentTurns = 0 }
        finally { lock.unlock() }
    }

    /** What the open temporary chat already holds: the instructions (minus the clock) and the turns sent so far. */
    private var chatKey = 0
    private var sentTurns = 0
    private var lastAt = 0L

    /**
     * The first question of a conversation sends the instructions and history as one prompt; follow-ups only send
     * what's new, into the same temporary chat (Gemini stays open on the hidden screen for 2 minutes).
     */
    fun chat(context: Context, messages: List<Map<String, String>>, timeoutSeconds: Int = 90): String {
        val system = messages.filter { it["role"] == "system" }.joinToString("\n\n") { it["content"].orEmpty() }
        val turns = messages.filter { it["role"] != "system" }
        val json = system.contains("Reply with ONLY one JSON object")
        val reminder = if (json) "\n\n(Reply with only the JSON object, as plain text on one line, no code block. Don't do anything yourself: no timers, alarms, messages, calls or other apps. Autom8 runs the tools from your JSON.)" else ""
        val prompt = buildString {
            if (system.isNotBlank()) append(system).append("\n\n")
            if (turns.size > 1) { append("Conversation so far:\n"); turns.dropLast(1).forEach { append(if (it["role"] == "assistant") "You: " else "User: ").append(it["content"]).append('\n') }; append('\n') }
            append(if (turns.size > 1) "User now says: " else "").append(turns.lastOrNull()?.get("content").orEmpty())
            append(reminder)
        }
        val key = system.lines().filterNot { it.startsWith("Now:") || it.contains("Current time") }.joinToString("\n").hashCode()
        check(lock.tryLock(120, java.util.concurrent.TimeUnit.SECONDS)) { "The Gemini app is busy with another question" }
        try {
            // A follow-up in the same conversation: only the turns Gemini hasn't seen (its own replies are already there).
            val fresh = turns.drop(sentTurns).filter { it["role"] != "assistant" }
            val follow = if (key == chatKey && sentTurns in 1 until turns.size && fresh.isNotEmpty() && System.currentTimeMillis() - lastAt < 110_000)
                fresh.joinToString("\n") { it["content"].orEmpty() } + reminder else ""
            val out = lua(context, "local t, c = geminiapp.ask({prompt = i.prompt, continue = i.follow, timeout = i.timeout}); return (c and '1' or '0') .. t",
                mapOf("prompt" to prompt.take(30000), "follow" to follow, "timeout" to timeoutSeconds), timeout = (timeoutSeconds + 40) * 1000L)
            if (out.startsWith("Failed:")) { chatKey = 0; sentTurns = 0; error(out.removePrefix("Failed: ")) }
            chatKey = key; sentTurns = turns.size + 1; lastAt = System.currentTimeMillis()   // + Gemini's reply
            return out.drop(1)
        } finally { lock.unlock() }
    }

    const val RUNS = "autom8-internal"
    /** Runs a piece of Lua with full access as Autom8 itself (not one of the person's automations) and gives back its result. */
    private fun lua(context: Context, code: String, input: Map<*, *>, timeout: Long = 30_000): String {
        val app = context.autom8
        val a = dev.autom8.data.Automation(id = RUNS, name = "Autom8", source = "local i = event.input or {}\n$code", grants = setOf("messagesRead", "messagesSend", "memory", "ai", "speech", "network", "notifications", "launch", "secrets", "notificationEvents", "sharedData", "deviceControl", "settings", "uiControl", "shizuku", "media", "calendar", "contacts", "phoneCalls"), timeoutSeconds = (timeout / 1000).toInt())
        val run = java.util.UUID.randomUUID().toString()
        app.db.start(a, run)
        return try {
            dev.autom8.runtime.LuaEngine(context, app.db, app.refreshRegistry(), app.secrets).execute(a, run, mapOf("type" to mapOf("__symbol" to "events.types.Manual"), "input" to input, "time" to System.currentTimeMillis()), cancelled = { false }, timeoutMillis = timeout)
            app.db.finish(run, "succeeded")
            app.db.logs(run).lastOrNull { it.level == "RESULT" }?.message ?: "Done."
        } catch (e: Exception) {
            val m = app.secrets.redact(dev.autom8.runtime.friendlyError(e.message ?: "failed")); app.db.log(run, "ERROR", m); app.db.finish(run, "failed", m)
            "Failed: $m"
        }
    }
}
