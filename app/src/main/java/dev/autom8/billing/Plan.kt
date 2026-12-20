package dev.autom8.billing

import android.content.Context
import dev.autom8.Edition
import dev.autom8.data.Database
import dev.autom8.data.UserAddon
import dev.autom8.data.UserAddons

/**
 * Which add-ons may be switched on. The GitHub build: all of them. The Play build: all once the one-time unlock is bought;
 * before that, one add-on of the person's choice plus the add-ons it requires. The choice can move to another add-on
 * once every [SWAP_DAYS] days.
 */
object Plan {
    const val PRODUCT = "addons_unlock"
    const val SWAP_DAYS = 7
    private const val CHOSEN = "plan.free"
    private const val CHOSEN_AT = "plan.freeAt"

    class Locked(message: String) : IllegalStateException(message)

    fun unlocked(c: Context): Boolean = !Edition.play || Store.owned(c)

    /** The free add-on: the one picked, or else one that is already on (one switched on before a choice was recorded). */
    fun chosen(db: Database): String? = (db.get("settings", CHOSEN) as? String)?.takeIf { UserAddons.get(db, it) != null }
        ?: UserAddons.all(db).filter { it.on }.let { on -> on.firstOrNull { o -> on.all { it.id in withNeeds(db, o.id) } } ?: on.firstOrNull() }?.id

    /** [id] and every add-on it requires, followed through. */
    fun withNeeds(db: Database, id: String): Set<String> {
        val out = linkedSetOf<String>(); val todo = ArrayDeque(listOf(id))
        while (todo.isNotEmpty()) { val x = todo.removeFirst(); if (out.add(x)) UserAddons.get(db, x)?.requires?.let(todo::addAll) }
        return out
    }

    /** Days until the free choice can move, or 0. */
    fun daysLeft(db: Database, now: Long = System.currentTimeMillis()): Int {
        val at = (db.get("settings", CHOSEN_AT) as? Number)?.toLong() ?: return 0
        val left = at + SWAP_DAYS * 86_400_000L - now
        return if (left <= 0) 0 else ((left + 86_399_999L) / 86_400_000L).toInt()
    }

    /** Null when [a] may be switched on; otherwise why not, in words for the person. */
    fun blocked(c: Context, db: Database, a: UserAddon): String? {
        if (unlocked(c)) return null
        val current = chosen(db)
        if (current == null || a.id in withNeeds(db, current)) return null
        val name = UserAddons.get(db, current)?.name ?: current
        val days = daysLeft(db)
        return if (days > 0) "The free version runs one add-on: $name. You can pick a different one in $days day${if (days == 1) "" else "s"}, or unlock all add-ons."
        else "The free version runs one add-on: $name. Switching ${a.name} on makes it your free add-on instead and switches $name off."
    }

    /** True when switching [a] on would move the free choice away from another add-on (allowed, but worth confirming). */
    fun wouldSwap(c: Context, db: Database, a: UserAddon): Boolean {
        if (unlocked(c)) return false
        val current = chosen(db) ?: return false
        return a.id !in withNeeds(db, current)
    }

    /**
     * Called as [a] is switched on: records it as the free choice when there is none, moves the choice when allowed
     * (switching the old one off through [off]), or throws [Locked].
     */
    fun claim(c: Context, db: Database, a: UserAddon, off: (UserAddon) -> Unit) {
        if (unlocked(c)) return
        val current = chosen(db)
        if (current != null && a.id in withNeeds(db, current)) return
        if (current != null && daysLeft(db) > 0) throw Locked(blocked(c, db, a)!!)
        if (current != null) {
            val keep = withNeeds(db, a.id)
            withNeeds(db, current).filter { it !in keep }.mapNotNull { UserAddons.get(db, it) }.filter { it.on }.forEach(off)
        }
        db.set("settings", CHOSEN, a.id); db.set("settings", CHOSEN_AT, System.currentTimeMillis())
    }

    /** Add-ons that are on but not covered by the plan (after a refund, for example): switched off by the caller. */
    fun over(c: Context, db: Database): List<UserAddon> {
        if (unlocked(c)) return emptyList()
        val free = chosen(db)?.let { withNeeds(db, it) } ?: return emptyList()
        return UserAddons.all(db).filter { it.on && it.id !in free }
    }
}
