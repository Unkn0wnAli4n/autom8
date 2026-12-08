package dev.autom8.agent

import android.content.Context
import dev.autom8.ai.AiClient
import dev.autom8.ai.IntelligenceApi
import dev.autom8.ai.ModelFiles
import dev.autom8.autom8
import dev.autom8.data.Automation
import dev.autom8.runtime.Scheduler
import kotlinx.coroutines.delay
import java.util.UUID

/** Running automations for an assistant (Gemini): pick one from what the person said, run it, and give back its result. */
object AssistantRuns {
    /** The person's own description, else the comment lines at the top of the script. */
    fun description(context: Context, a: Automation): String =
        (context.autom8.db.get("settings", "description.${a.id}") as? String)?.takeIf { it.isNotBlank() }
            ?: a.source.lineSequence().takeWhile { it.isBlank() || it.trimStart().startsWith("--") }.map { it.trim().removePrefix("--").trim().trim('-', ' ') }
                .filter { it.isNotBlank() }.joinToString(" ").take(300)

    /** One line for the router: name, description, trigger and the SDK actions the script uses. */
    fun summary(context: Context, a: Automation): String {
        val uses = Regex("\\b([a-z]+\\.[A-Za-z]+)\\s*\\(").findAll(a.source).map { it.groupValues[1] }
            .filter { !it.startsWith("log.") && !it.startsWith("string.") && !it.startsWith("table.") && !it.startsWith("math.") }.distinct().take(6).toList()
        val says = Regex("text\\s*=\\s*\"([^\"]{1,60})\"").find(a.source)?.groupValues?.get(1)
        return listOfNotNull(a.name, description(context, a).takeIf { it.isNotBlank() }?.let { "does: $it" }, "runs: ${dev.autom8.ui.triggerLabel(a.trigger)}",
            uses.takeIf { it.isNotEmpty() }?.let { "uses: ${it.joinToString(", ")}" }, says?.let { "says/sends: \"$it\"" }).joinToString(" · ")
    }

    /** Runs [a] now (with the person's words as event.text) and waits for its result, up to [seconds]. */
    suspend fun runAndWait(context: Context, a: Automation, request: String?, seconds: Int = 24): String {
        val db = context.autom8.db
        val run = UUID.randomUUID().toString()
        val voice = a.trigger == "voice.command"
        Scheduler.enqueue(context, a, if (voice) "voice.command" else "manual", if (request.isNullOrBlank()) emptyMap() else mapOf("text" to request.take(1000), "source" to "gemini"), run)
        val end = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < end) {
            delay(500)
            val r = db.runs().firstOrNull { it.id == run } ?: continue
            if (r.state == "running") continue
            val logs = db.logs(run)
            logs.lastOrNull { it.level == "RESULT" }?.let { return it.message }
            if (r.state != "succeeded") return "“${a.name}” didn't finish: ${r.error.ifBlank { r.state }}"
            val said = logs.filter { it.level == "INFO" && !it.message.startsWith("Completed in ") }.takeLast(8).joinToString("\n") { it.message }
            return said.ifBlank { "Done: “${a.name}” ran." }
        }
        return "“${a.name}” is running in Autom8 and will take a little longer; its result will appear in Autom8's Activity."
    }

    /**
     * Picks the automation that best fits [request]: an obvious name match first, otherwise an AI choice from the names and
     * descriptions (your cloud AI profile, Gemini Nano or the local model), otherwise word overlap. Null if nothing fits.
     */
    suspend fun pick(context: Context, request: String): Automation? {
        val all = context.autom8.db.automations()
        if (all.isEmpty()) return null
        val q = request.lowercase()
        all.firstOrNull { q.contains(it.name.lowercase()) && it.name.length >= 3 }?.let { return it }
        val list = all.mapIndexed { i, a -> "${i + 1}. ${summary(context, a)}" }.joinToString("\n")
        val profile = context.autom8.integrations.preferredProfile()
            ?: IntelligenceApi.NANO.takeIf { context.autom8.db.get("settings", "geminiNano") == "Available" }
            ?: IntelligenceApi.LOCAL.takeIf { ModelFiles.ready(context, "chat") }
        if (profile != null) runCatching {
            val reply = AiClient(context).chat(profile, listOf(
                mapOf("role" to "system", "content" to "You route a person's spoken request to one of their phone automations. Each automation lists its name, what it does, " +
                    "when it normally runs and the actions its script uses. Pick the automation whose purpose clearly matches the request. If none clearly matches, or you are unsure, answer 0. " +
                    "Reply with only the number."),
                mapOf("role" to "user", "content" to "Automations:\n$list\n\nRequest: \"$request\"\nNumber:")), 8, 0.0, deadline = System.nanoTime() + 12_000_000_000L)
            val n = Regex("\\d+").find(reply["text"].toString())?.value?.toIntOrNull()
            android.util.Log.i("Autom8Assistant", "“$request” → $n (${profile.name})")
            if (n != null) return if (n in 1..all.size) all[n - 1] else null
        }
        // No AI available: the automation sharing the most words with the request.
        val words = q.split(Regex("\\W+")).filter { it.length > 2 }.toSet()
        return all.map { a -> a to (a.name + " " + description(context, a)).lowercase().split(Regex("\\W+")).count { it in words } }.filter { it.second > 0 }.maxByOrNull { it.second }?.first
    }
}
