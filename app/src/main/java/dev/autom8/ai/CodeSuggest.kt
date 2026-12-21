package dev.autom8.ai

import android.content.Context
import dev.autom8.autom8
import dev.autom8.core.Diagnostics
import dev.autom8.core.Registry

/**
 * The next line of a script, suggested by an on-device model while you type. The model sees only the last lines
 * before the cursor and the few functions they point to, and (with downloaded models) a grammar lets it write only a
 * call to one of those functions, a wait, an if or an end. A suggestion that doesn't pass the checks is never shown.
 */
object CodeSuggest {
    fun enabled(context: Context) = context.autom8.db.get("settings", "aiSuggest") != false && model(context) != null

    /**
     * The model already in memory when it's not too big (loading another would cost more than it saves), else a
     * downloaded model around 1B (good enough, fast, little memory), else the smallest one, else Gemini Nano.
     */
    fun model(context: Context): String? = OnDevice.downloaded(context).let { all -> all.firstOrNull { it.bundle == LocalChat.loaded && it.ramGb <= 4.0 } ?: all.filter { it.ramGb in 1.1..1.5 }.maxByOrNull { it.ramGb } ?: all.minByOrNull { it.ramGb } }?.bundle
        ?: OnDevice.NANO.takeIf { OnDevice.nanoAvailable(context) }

    /** Not while the battery is low or saving power, or while the model is busy with something else. */
    fun allowedNow(context: Context): Boolean {
        val power = context.getSystemService(android.os.PowerManager::class.java)
        if (power?.isPowerSaveMode == true) return false
        val battery = context.getSystemService(android.os.BatteryManager::class.java)
        val pct = battery?.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: 100
        if (pct in 0..19 && battery?.isCharging != true) return false
        return !LocalChat.busy()
    }

    /** The indent for the next line: the last line's, one deeper after then/do/else. */
    fun indent(before: String): String = before.lines().lastOrNull { it.isNotBlank() }?.let { l -> l.takeWhile { it == ' ' || it == '\t' } + if (Regex("\\b(then|do|else|function\\s*\\([^)]*\\))\\s*$").containsMatchIn(l.trim())) "  " else "" } ?: ""

    /** A suggested line, or null when there's nothing sound to suggest. */
    fun next(registry: Registry, before: String, trigger: String, name: String, model: LocalComposer.Model, grammar: Boolean): String? {
        val lines = before.lines().takeLast(14).joinToString("\n")
        if (lines.isBlank() && name.isBlank()) return null
        val line = LocalComposer.nextStep(registry, lines, trigger, name, model, grammar) ?: return null
        if (before.lines().takeLast(2).any { it.trim() == line.trim() }) return null
        if (Diagnostics(registry).check(line).isNotEmpty()) return null
        return indent(before) + line.trim()
    }

    fun suggest(context: Context, before: String, trigger: String, name: String, cancelled: () -> Boolean): String? {
        if (!allowedNow(context)) return null
        val model = model(context) ?: return null
        val registry = context.autom8.registry
        val deadline = System.nanoTime() + 20_000_000_000L
        val m = LocalComposer.Model { messages, grammar, max ->
            if (model == OnDevice.NANO) NanoBridge.whileForeground(context) { GeminiNano.chat(messages, max.coerceAtMost(256), 0.0, deadline) }
            else LocalChat.chat(context, messages, max, 0.0, cancelled, deadline, model, grammar)
        }
        return next(registry, before, trigger, name, m, model != OnDevice.NANO).takeIf { !cancelled() }
    }
}
