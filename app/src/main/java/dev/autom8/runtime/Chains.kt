package dev.autom8.runtime

import android.content.Context
import dev.autom8.autom8
import dev.autom8.data.Automation

/**
 * "When another automation finishes": one automation starting after another, as a run of its own. Options (trigger.<id>):
 * automation (the one it follows), name (its name when picked), when ("success" | "failure" | "either").
 * The event carries name, id, succeeded, result (what it returned, as text), error, and how deep the chain is.
 */
object Chains {
    const val TRIGGER = "automation.finished"
    /** How many automations may start each other in a row before the chain is cut. */
    const val MAX_DEPTH = 8

    /** Whether a run that ended in [state] should start a follower set to [whenOpt]. */
    fun wanted(whenOpt: String, state: String): Boolean = when (state) {
        "succeeded" -> whenOpt != "failure"
        "failed", "interrupted" -> whenOpt == "failure" || whenOpt == "either"
        else -> false
    }

    /** Who follows whom: source automation id → the automations that run after it. */
    fun links(context: Context): Map<String, List<String>> = TriggerSlots.all(context).filter { it.trigger == TRIGGER }
        .mapNotNull { a -> TriggerOptions.text(TriggerOptions.get(context, a.optionsId), "automation").ifEmpty { null }?.let { it to a.id } }
        .groupBy({ it.first }, { it.second }).mapValues { it.value.distinct() }

    /** Making [target] run after [source] would loop back: [target] is [source], or [source] already runs after [target] somewhere down the line. The loop, or null. */
    fun loop(links: Map<String, List<String>>, source: String, target: String): List<String>? {
        if (source == target) return listOf(source, target)
        // Path from target to source through existing links: target → … → source, then source → target closes it.
        val previous = HashMap<String, String>(); val queue = ArrayDeque(listOf(target)); val seen = hashSetOf(target)
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            if (n == source) {
                val path = ArrayList<String>(); var c: String? = n
                while (c != null) { path += c; c = previous[c] }
                return path.reversed() + target
            }
            links[n].orEmpty().forEach { m -> if (seen.add(m)) { previous[m] = n; queue += m } }
        }
        return null
    }

    /** The automations that run after [id]. */
    fun followers(context: Context, id: String): List<Automation> {
        val ids = links(context)[id].orEmpty(); if (ids.isEmpty()) return emptyList()
        return context.autom8.db.automations().filter { it.id in ids }
    }

    /** Called when a run ends: starts whatever follows it. */
    fun finished(context: Context, a: Automation, run: String, state: String, error: String, event: Map<String, Any?>) {
        if (state !in setOf("succeeded", "failed", "interrupted")) return
        if (TriggerOptions.using(context, TRIGGER).isEmpty()) return
        val db = context.autom8.db
        val depth = ((event["chainDepth"] as? Number)?.toInt() ?: 0) + 1
        val chain = ((event["chain"] as? List<*>).orEmpty().map { it.toString() } + a.name).takeLast(MAX_DEPTH + 2)
        val result = if (state == "succeeded") db.logs(run).lastOrNull { it.level == "RESULT" }?.message else null
        val payload = mapOf("name" to a.name, "id" to a.id, "succeeded" to (state == "succeeded"), "result" to result, "error" to error.ifEmpty { null },
            "chainDepth" to depth, "chain" to chain)
        if (depth > MAX_DEPTH) {
            // Cut here, and say so where it shows: a failed run for each one that would have started.
            TriggerOptions.using(context, TRIGGER).filter { TriggerOptions.matches(context, it, TRIGGER, payload) }.distinctBy { it.id }.forEach { t ->
                val id = java.util.UUID.randomUUID().toString(); val why = "Stopped: ${(chain + t.name).distinct().joinToString(" and ")} kept starting each other. A chain can be $MAX_DEPTH automations long."
                val story = dev.autom8.data.Json.encode(mapOf("t" to TRIGGER, "e" to mapOf("name" to a.name, "succeeded" to (state == "succeeded")), "c" to emptyList<Any>()))
                db.start(t, id); db.log(id, "ERROR", why); db.finish(id, "failed", why, story)
            }
            return
        }
        Scheduler.dispatch(context, TRIGGER, payload, "finished:$run")
    }
}
