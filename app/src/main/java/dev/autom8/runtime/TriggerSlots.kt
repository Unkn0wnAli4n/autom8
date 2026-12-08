package dev.autom8.runtime

import android.content.Context
import dev.autom8.autom8
import dev.autom8.data.Automation

/**
 * Automations can have more than one trigger. The main one is Automation.trigger; the others are kept in
 * settings → triggers.extra.<id> as [{type, key}], with their options in trigger.<id>#<key>.
 * The engine works on "slots": one Automation copy per trigger (copy.trigger = that trigger, copy.slot = key), so
 * every trigger check stays a check on a.trigger and every options read uses a.optionsId.
 */
object TriggerSlots {
    data class Extra(val type: String, val key: String)

    fun extras(context: Context, id: String): List<Extra> = (context.autom8.db.get("settings", "triggers.extra.$id") as? List<*>).orEmpty().mapNotNull { e ->
        val m = e as? Map<*, *> ?: return@mapNotNull null
        Extra(m["type"] as? String ?: return@mapNotNull null, m["key"] as? String ?: return@mapNotNull null)
    }

    fun setExtras(context: Context, id: String, list: List<Extra>) =
        context.autom8.db.set("settings", "triggers.extra.$id", list.map { mapOf("type" to it.type, "key" to it.key) }.ifEmpty { null })

    fun add(context: Context, id: String, type: String): Extra {
        val e = Extra(type, java.util.UUID.randomUUID().toString().take(8))
        setExtras(context, id, extras(context, id) + e)
        return e
    }

    fun remove(context: Context, id: String, key: String) {
        setExtras(context, id, extras(context, id).filter { it.key != key })
        context.autom8.db.set("settings", "trigger.$id#$key", null)
        context.autom8.db.removeValue("trigger_state", "trigger.$id#$key")
    }

    /** Every trigger of [a]: itself, then a copy per additional trigger. */
    fun of(context: Context, a: Automation): List<Automation> = listOf(a) + extras(context, a.id).map { a.copy(trigger = it.type, slot = it.key) }

    /** Every trigger of every automation. */
    fun all(context: Context): List<Automation> = context.autom8.db.automations().flatMap { of(context, it) }

    /** All trigger types an automation uses (for labels and checks). */
    fun types(context: Context, a: Automation): List<String> = of(context, a).map { it.trigger }.distinct()
}
