package dev.autom8.safety

import android.content.Context
import dev.autom8.system.InputRequests
import java.util.concurrent.ConcurrentHashMap

/**
 * A second line of defence in front of the actions that reach other people or remove things.
 *
 * Grants decide *whether* an automation or add-on may send messages at all; this decides whether a particular send looks
 * like what was meant:
 *  - Rate limits. Something that suddenly sends many messages, makes many calls or deletes a lot in an hour (a bug, or
 *    code that was taken over) is stopped and the person is asked whether it should carry on.
 *  - AI-chosen actions. When the screen agent picks a tool by itself, the text it read on screen could have been written
 *    by anyone. Messages and calls to someone the task doesn't name, replies the task didn't ask for, and deletions the
 *    task didn't ask for need the person's OK first.
 * Nobody answering counts as no.
 */
object Guard {
    enum class Kind(val noun: String, val perHour: Int) { REACH("messages", 15), CALL("calls", 4), DESTROY("deletions", 25) }

    private val REACH_SEND = setOf("messages.sendTo", "sms.sendTo", "sms.send", "whatsapp.sendTo", "discord.sendTo", "email.send")
    private val REACH_REPLY = setOf("messages.send", "messages.reply", "whatsapp.reply", "discord.reply", "notifications.reply")
    private val CALLS = setOf("phone.call")
    private val DESTROY = setOf("calendar.delete", "android.delete", "recordings.delete", "gestures.delete", "agent.memory.clear", "memory.clear")

    fun kind(name: String): Kind? = when (name) {
        in REACH_SEND, in REACH_REPLY -> Kind.REACH
        in CALLS -> Kind.CALL
        in DESTROY -> Kind.DESTROY
        else -> null
    }

    private val recent = ConcurrentHashMap<String, ArrayDeque<Long>>()
    private val allowedUntil = ConcurrentHashMap<String, Long>()
    private const val HOUR = 3_600_000L
    private const val WAIT = 120_000L

    /**
     * Called before [name] runs for real. [owner] groups everything one automation or add-on does; [who] is its name as
     * the person knows it. [aiTask] is set when the screen agent chose this call, with the task it was given.
     * Throws when the action shouldn't go ahead.
     */
    fun before(context: Context, owner: String, who: String, name: String, args: Map<String, Any?>, aiTask: String?, check: () -> Unit, log: (String) -> Unit) {
        val kind = kind(name) ?: return
        if (aiTask != null) aiCheck(context, who, name, kind, args, aiTask, check, log)
        val key = "$owner|$kind"; val now = System.currentTimeMillis()
        val times = recent.getOrPut(key) { ArrayDeque() }
        val over = synchronized(times) { while (times.isNotEmpty() && now - times.first() > HOUR) times.removeFirst(); times.size >= kind.perHour }
        if (over && (allowedUntil[key] ?: 0) < now) {
            log("Paused: $who reached ${kind.perHour} ${kind.noun} in an hour")
            val yes = ask(context, who, "$who has made ${kind.perHour} ${kind.noun} in the last hour. Let it carry on?", check)
            if (!yes) error("Stopped: $who made more ${kind.noun} than usual in an hour and wasn't allowed to carry on")
            allowedUntil[key] = now + HOUR
        }
        synchronized(times) { times.addLast(now) }
    }

    private val REPLY_WORDS = Regex("\\b(reply|replies|respond|answer|send|text|message|tell|let .{1,30} know|email|forward)\\b", RegexOption.IGNORE_CASE)
    private val DELETE_WORDS = Regex("\\b(delete|remove|clear|erase|wipe|forget|cancel)\\b", RegexOption.IGNORE_CASE)

    private fun aiCheck(context: Context, who: String, name: String, kind: Kind, args: Map<String, Any?>, task: String, check: () -> Unit, log: (String) -> Unit) {
        val to = recipient(args)
        val asked = when {
            kind == Kind.DESTROY -> DELETE_WORDS.containsMatchIn(task)
            name in REACH_REPLY -> REPLY_WORDS.containsMatchIn(task)
            else -> to != null && mentions(task, to)
        }
        if (asked) return
        val what = when (kind) {
            Kind.CALL -> "call ${to ?: "someone"}"
            Kind.DESTROY -> "delete something (${name.substringBefore('.')})"
            Kind.REACH -> "send ${to?.let { "$it " } ?: ""}a message" + ((args["text"] as? String)?.takeIf { it.isNotBlank() }?.let { ": \u201c${it.take(160)}\u201d" } ?: "")
        }
        log("Asking first: the AI chose to $what, which the task didn't ask for")
        if (!ask(context, who, "The AI wants to $what. The task didn't ask for that. Allow it?", check))
            error("Not done: the AI wanted to $what and that wasn't allowed. Don't try again; carry on with the task or finish.")
    }

    private fun ask(context: Context, who: String, prompt: String, check: () -> Unit): Boolean =
        runCatching { InputRequests.ask(context, who, prompt, "yesno", emptyList(), null, WAIT, check) == true }.getOrDefault(false)

    /** Who a send or call goes to, as text: a saved person's name, a number or an address. */
    fun recipient(args: Map<String, Any?>): String? {
        fun text(v: Any?): String? = when (v) {
            null -> null
            is Map<*, *> -> (v["__symbol"] as? String)?.substringAfterLast('.') ?: v["name"]?.toString()
            is List<*> -> v.mapNotNull { text(it) }.joinToString(", ").ifBlank { null }
            else -> v.toString().ifBlank { null }
        }
        return text(args["to"] ?: args["contact"] ?: args["number"] ?: args["chat"] ?: args["address"])
    }

    /** Does [task] name [to]? Compared without case, spaces or punctuation, so "people.MumAndDad" matches "mum and dad". */
    fun mentions(task: String, to: String): Boolean {
        fun norm(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N}@+]"), "")
        val t = norm(task)
        return to.split(',').map { norm(it) }.filter { it.isNotEmpty() }.all { r -> t.contains(r) || (r.count { it.isDigit() } >= 6 && t.contains(r.filter { it.isDigit() }.takeLast(9))) }
    }
}
