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
    /** What the screen agent asks about first while its guardrails are on (Settings → Screen agent). */
    enum class Rail(val key: String, val title: String, val detail: String, val always: Boolean) {
        PAYMENTS("payments", "Payments and purchases", "Paying, buying, ordering, subscribing, donating, booking, sending money or entering card details", true),
        MESSAGES("messages", "Messages and posts", "Sending, replying, posting, sharing or uploading when the task didn't ask for it", false),
        DELETING("deleting", "Deleting", "Deleting, removing, clearing, erasing, uninstalling or resetting when the task didn't ask for it", false),
        CALLS("calls", "Calls", "Calling or video calling when the task didn't ask for it", false),
        ACCOUNTS("accounts", "Accounts and security", "Signing out, changing passwords or security settings, granting permissions, accepting terms", true),
        PRIVATE("private", "Personal details", "Typing a card number, ID number, address or other personal details into a form", true);
    }
    private fun settings(context: Context) = (context.applicationContext as dev.autom8.Autom8App).db
    /** Guardrails as a whole; off gives the agent free rein. */
    fun railsOn(context: Context) = settings(context).get("settings", "agent.guard") as? Boolean ?: true
    fun railOn(context: Context, r: Rail) = railsOn(context) && (settings(context).get("settings", "agent.guard.${r.key}") as? Boolean ?: true)

    private val RAIL_WORDS = mapOf(
        Rail.PAYMENTS to listOf("pay", "pay now", "buy", "buy now", "purchase", "order", "place order", "checkout", "check out", "subscribe", "donate", "transfer", "send money", "top up", "tip", "add card", "add payment", "book now", "reserve", "rent", "bid", "confirm and pay", "complete purchase", "upgrade", "get premium", "start trial", "free trial", "add to basket", "add to cart", "proceed to payment"),
        Rail.MESSAGES to listOf("send", "reply", "post", "publish", "share", "tweet", "comment", "upload", "forward", "submit"),
        Rail.DELETING to listOf("delete", "remove", "clear", "erase", "uninstall", "wipe", "reset", "empty trash", "empty bin", "discard"),
        Rail.CALLS to listOf("call", "voice call", "video call", "dial", "ring"),
        Rail.ACCOUNTS to listOf("sign out", "log out", "logout", "change password", "reset password", "delete account", "close account", "allow", "grant", "permit", "accept", "agree", "i agree", "two factor", "2fa", "factory reset", "turn off protection", "disable security", "trust this device"),
    )
    private val FIELD_WORDS = mapOf(
        Rail.PAYMENTS to listOf("card number", "card no", "cvv", "cvc", "security code", "expiry", "expiration", "iban", "sort code", "account number", "routing"),
        Rail.PRIVATE to listOf("passport", "national insurance", "social security", "ssn", "driving licence", "driver's license", "id number", "date of birth", "address", "postcode", "zip code", "phone number"),
    )
    private val TASK_WORDS = mapOf(
        Rail.MESSAGES to REPLY_WORDS_TEXT, Rail.DELETING to "\\b(delete|remove|clear|erase|wipe|uninstall|reset|discard|cancel)\\b", Rail.CALLS to "\\b(call|ring|dial|phone)\\b",
    )
    private fun has(text: String, word: String) = Regex("(^|[^\\p{L}])" + Regex.escape(word) + "($|[^\\p{L}])", RegexOption.IGNORE_CASE).containsMatchIn(text)
    private val approved = ConcurrentHashMap<String, Long>()

    /**
     * Before the screen agent taps [label] or types into a field called [label]: asks the person first when that falls under a
     * guardrail that's on. Returns null to go ahead, or why it must not.
     */
    fun screenCheck(context: Context, owner: String, who: String, task: String, action: String, label: String, typed: String?, check: () -> Unit): String? {
        if (!railsOn(context) || label.isBlank()) return null
        val l = label.trim().take(120)
        val rail = if (action == "type") FIELD_WORDS.entries.firstOrNull { (_, words) -> words.any { has(l, it) } }?.key
            else RAIL_WORDS.entries.firstOrNull { (_, words) -> words.any { has(l, it) } }?.key
        if (rail == null || !railOn(context, rail)) return null
        if (!rail.always) TASK_WORDS[rail]?.let { if (Regex(it, RegexOption.IGNORE_CASE).containsMatchIn(task)) return null }
        val key = "$owner|$task|${rail.key}|${l.lowercase()}"
        if ((approved[key] ?: 0) > System.currentTimeMillis()) return null
        val what = if (action == "type") "type into \u201c$l\u201d" else "tap \u201c$l\u201d"
        val prompt = "The screen agent wants to $what (${rail.title.lowercase()}). Allow it?"
        if (!ask(context, who, prompt, check)) return "refused: the user didn't allow you to $what. Don't try it another way; carry on with the rest of the task, or finish and say it needs their OK."
        approved[key] = System.currentTimeMillis() + 10 * 60_000L
        return null
    }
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
        val rail = when (kind) { Kind.REACH -> Rail.MESSAGES; Kind.CALL -> Rail.CALLS; Kind.DESTROY -> Rail.DELETING }
        if (aiTask != null && railOn(context, rail)) aiCheck(context, who, name, kind, args, aiTask, check, log)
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

    private const val REPLY_WORDS_TEXT = "\\b(reply|replies|respond|answer|send|text|message|tell|let .{1,30} know|email|forward|post|share|upload|publish|comment)\\b"
    private val REPLY_WORDS = Regex(REPLY_WORDS_TEXT, RegexOption.IGNORE_CASE)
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
