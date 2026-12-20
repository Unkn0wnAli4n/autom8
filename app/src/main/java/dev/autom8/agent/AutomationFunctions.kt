package dev.autom8.agent

import androidx.appfunctions.AppFunctionContext
import androidx.appfunctions.AppFunctionSerializable
import androidx.appfunctions.service.AppFunction
import dev.autom8.autom8
import dev.autom8.data.Automation
import dev.autom8.runtime.Scheduler

/** An automation in the Autom8 app. */
@AppFunctionSerializable(isDescribedByKDoc = true)
data class AutomationInfo(
    /** The automation's name, as the user sees it. */
    val name: String,
    /** Whether the automation is turned on and reacting to its trigger. */
    val enabled: Boolean,
    /** What starts the automation, for example "Charger connected" or "Manually". */
    val trigger: String,
    /** The group the automation belongs to, or an empty string. */
    val group: String,
    /** What the automation does, in the user's words (may be empty). */
    val description: String,
)

/**
 * Functions that assistants such as Gemini can call, so the user can run and control automations by voice, in their own
 * words: "when am I working next?", "start my bedtime routine", "turn off the charging alert".
 */
class AutomationFunctions {
    private fun find(context: android.content.Context, name: String): Automation {
        val all = context.autom8.db.automations()
        return dev.autom8.data.AutomationRefs.named(context.autom8.db, name).firstOrNull() ?: all.firstOrNull { it.name.contains(name.trim(), true) || name.contains(it.name, true) }
            ?: throw IllegalArgumentException("No automation called “$name”. Automations: ${all.joinToString { it.name }}")
    }

    /**
     * Lists the user's Autom8 automations with whether each is on, what triggers it and its group.
     *
     * @return Every automation in Autom8.
     */
    @AppFunction(isDescribedByKDoc = true)
    suspend fun listAutomations(appFunctionContext: AppFunctionContext): List<AutomationInfo> =
        appFunctionContext.context.autom8.db.automations().map { AutomationInfo(it.name, it.enabled, dev.autom8.ui.triggerLabel(it.trigger), it.group, AssistantRuns.description(appFunctionContext.context, it)) }

    /**
     * Answers a question or does a task using the user's personal Autom8 automations. Use this for any personal request the
     * user may have set up on their phone (their work schedule or shifts, routines, reminders, checking or changing things on
     * their phone, home or accounts), even when they don't mention Autom8 or automations, for example "when am I working
     * next?", "start my bedtime routine" or "did my package arrive?". Pass the user's words unchanged. Autom8 picks the
     * matching automation, runs it and returns its answer, which should be read back to the user.
     *
     * @param request What the user said, unchanged.
     * @return The automation's answer or result, or why none matched.
     */
    @AppFunction(isDescribedByKDoc = true)
    suspend fun askAutom8(appFunctionContext: AppFunctionContext, request: String): String {
        val context = appFunctionContext.context
        val started = System.currentTimeMillis()
        val a = AssistantRuns.pick(context, request) ?: return "None of the user's Autom8 automations matches that request. Automations: " + context.autom8.db.automations().joinToString { it.name }
        // Assistants give up after about 30 seconds, so the run gets whatever time is left.
        return AssistantRuns.runAndWait(context, a, request, (27 - ((System.currentTimeMillis() - started) / 1000).toInt()).coerceAtLeast(5))
    }

    /**
     * Runs one of the user's Autom8 automations by name right now, whatever its trigger, and returns its result.
     *
     * @param name The name of the automation to run, as listed by listAutomations.
     * @return The automation's result or output, to read back to the user.
     */
    @AppFunction(isDescribedByKDoc = true)
    suspend fun runAutomation(appFunctionContext: AppFunctionContext, name: String): String {
        val a = find(appFunctionContext.context, name)
        return AssistantRuns.runAndWait(appFunctionContext.context, a, null)
    }

    /**
     * Turns an Autom8 automation on or off.
     *
     * @param name The name of the automation.
     * @param enabled True to turn it on, false to turn it off.
     * @return A short confirmation.
     */
    @AppFunction(isDescribedByKDoc = true)
    suspend fun setAutomationEnabled(appFunctionContext: AppFunctionContext, name: String, enabled: Boolean): String {
        val context = appFunctionContext.context
        val a = find(context, name).copy(enabled = enabled)
        context.autom8.db.save(a); Scheduler.configure(context, a); if (!enabled) Scheduler.cancel(context, a.id)
        return "“${a.name}” is now ${if (enabled) "on" else "off"}."
    }

    /**
     * Sends a spoken command to Autom8. Every automation whose trigger is "Voice command" runs with the command text,
     * so the user can build their own voice actions.
     *
     * @param command What the user said, for example "start study mode".
     * @return How many automations received the command.
     */
    @AppFunction(isDescribedByKDoc = true)
    suspend fun sendVoiceCommand(appFunctionContext: AppFunctionContext, command: String): String {
        val n = VoiceCommands.dispatch(appFunctionContext.context, command, "gemini")
        return if (n == 0) "No Autom8 automation uses the Voice command trigger yet." else "Sent to $n automation${if (n == 1) "" else "s"}."
    }
}

object VoiceCommands {
    /** Runs every enabled automation with the Voice command trigger; the words are in event.text. */
    fun dispatch(context: android.content.Context, command: String, source: String): Int {
        val targets = dev.autom8.runtime.TriggerSlots.all(context).filter { it.enabled && it.trigger == "voice.command" }.distinctBy { it.id }.map { it.copy(slot = null) }
        targets.forEach { Scheduler.enqueue(context, it, "voice.command", mapOf("text" to command.take(1000), "source" to source)) }
        return targets.size
    }
}
