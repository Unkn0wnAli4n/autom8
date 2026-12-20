package dev.autom8.data

/**
 * The name other scripts use for an automation (automations.Name). Each automation keeps the one it was given for as long
 * as it exists and keeps its name, so a copy with the same name, or editing one of two, never moves the reference to the
 * other one. A later one with a taken name gets Name_ (then Name__).
 */
object AutomationRefs {
    private fun base(name: String) = AssetStore.identifier(name)

    fun assign(db: Database): List<Pair<Automation, String>> {
        val all = db.automations()
        val saved = (db.get("engine", "automation.refs") as? Map<*, *>).orEmpty().mapNotNull { (k, v) -> (k as? String)?.let { it to v.toString() } }.toMap()
        val used = mutableSetOf<String>(); val out = mutableListOf<Pair<Automation, String>>()
        // Kept first: a saved reference that still matches the name.
        val kept = all.mapNotNull { a -> saved[a.id]?.takeIf { it.trimEnd('_') == base(a.name) && used.add(it) }?.let { a to it } }
        out += kept
        val keptIds = kept.map { it.first.id }.toSet()
        // Then the rest, in list order; from then on they keep what they got.
        all.filter { it.id !in keptIds }.forEach { a -> var alias = base(a.name); while (!used.add(alias)) alias += "_"; out += a to alias }
        val now = out.associate { (a, alias) -> a.id to alias }
        if (now != saved) runCatching { db.set("engine", "automation.refs", now) }
        return out
    }

    /** Automations whose names match [name] (ignoring case), the one the plain reference points to first. */
    fun named(db: Database, name: String): List<Automation> = ordered(db, db.automations().filter { it.name.trim().equals(name.trim(), true) })

    /** [list] with the holders of shorter (plainer) references first. */
    fun ordered(db: Database, list: List<Automation>): List<Automation> {
        val refs = (db.get("engine", "automation.refs") as? Map<*, *>).orEmpty()
        return list.sortedBy { refs[it.id]?.toString()?.length ?: Int.MAX_VALUE }
    }

    /** [name], or "name 2", "name 3"… when another automation (not [except]) already has it. */
    fun free(db: Database, name: String, except: String? = null): String {
        val taken = db.automations().filter { it.id != except }.map { it.name.trim().lowercase() }.toSet()
        if (name.trim().lowercase() !in taken) return name
        var n = 2; while ("${name.trim()} $n".lowercase() in taken) n++
        return "${name.trim()} $n"
    }
}
