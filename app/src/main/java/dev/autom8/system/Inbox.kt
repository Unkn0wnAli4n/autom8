package dev.autom8.system

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import dev.autom8.autom8

/**
 * What the bell at the top shows: things worth a look that aren't urgent enough for a phone notification, such as
 * Autom8 having stopped unexpectedly, an add-on that was switched off after errors, or the battery saver holding things
 * back. Library and app updates are added when it's opened (they come from their own checks). Kept 14 days.
 */
object Inbox {
    data class Note(val id: String, val kind: String, val title: String, val text: String, val at: Long, val open: String? = null, val read: Boolean = false)

    /** Bumped when notes change, so the bell's badge redraws. */
    val changed = mutableStateOf(0)

    fun all(c: Context): List<Note> = (c.autom8.db.get("engine", "inbox") as? List<*>).orEmpty().mapNotNull { m -> (m as? Map<*, *>)?.let {
        Note(it["id"].toString(), it["kind"]?.toString().orEmpty(), it["title"]?.toString().orEmpty(), it["text"]?.toString().orEmpty(), (it["at"] as? Number)?.toLong() ?: 0L, it["open"]?.toString(), it["read"] == true) } }
        .filter { System.currentTimeMillis() - it.at < 14 * 86_400_000L }

    private fun save(c: Context, list: List<Note>) {
        c.autom8.db.set("engine", "inbox", list.take(40).map { mapOf("id" to it.id, "kind" to it.kind, "title" to it.title, "text" to it.text, "at" to it.at, "open" to it.open, "read" to it.read) })
        changed.value++
    }

    /** Adds a note, replacing one with the same id (it comes back unread). */
    @Synchronized fun add(c: Context, id: String, kind: String, title: String, text: String, open: String? = null) =
        save(c, listOf(Note(id, kind, title, text, System.currentTimeMillis(), open)) + all(c).filter { it.id != id })

    @Synchronized fun remove(c: Context, id: String) = save(c, all(c).filter { it.id != id })
    @Synchronized fun clear(c: Context) = save(c, emptyList())
    @Synchronized fun markRead(c: Context) = all(c).takeIf { l -> l.any { !it.read } }?.let { save(c, it.map { n -> n.copy(read = true) }) }
    fun unread(c: Context) = all(c).count { !it.read }
}
