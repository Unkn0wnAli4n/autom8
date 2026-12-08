package dev.autom8.ai

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Finds the thing on screen that a planned step means ("the battery section" → the row labelled "Battery"), on the
 * phone, for free. It only answers when it's sure, so the screen agent can carry out a plan's steps itself and hand the
 * rest to the AI:
 *   1. Words: the step's words are exactly a label's words, or all inside exactly one label.
 *   2. Needle 3, twice over: its sentence vectors pick the nearest label, and separately it picks a label as a tool
 *      call; the answer counts only when both pick the same one (on test screens they were never wrong together).
 * Anything else returns null.
 */
object NeedleMatcher {
    private val stop = setOf("the", "a", "an", "my", "to", "of", "and", "s", "on", "in", "for")
    /** Words a step uses to describe what kind of thing it is; they aren't part of its name. */
    private val generic = setOf("button", "tab", "section", "switch", "toggle", "setting", "settings", "option", "icon", "menu", "page", "screen", "bar", "item", "row", "link", "field", "box", "tap", "open", "press", "go", "select", "choose", "click")
    private fun words(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N} ]"), " ").split(' ').filter { it.isNotBlank() && it !in stop }.toSet()

    private val vectors = object : LinkedHashMap<String, FloatArray>(256, 0.75f, true) { override fun removeEldestEntry(e: MutableMap.MutableEntry<String, FloatArray>?) = size > 600 }
    private fun vector(context: Context, text: String): FloatArray = synchronized(vectors) { vectors[text] } ?: NeedleEngine.embed(context, text).also { synchronized(vectors) { vectors[text] = it } }
    private fun dot(a: FloatArray, b: FloatArray): Float { var s = 0f; for (i in a.indices) s += a[i] * b[i]; return s }

    data class Match(val index: Int, val label: String, val method: String)

    fun match(context: Context, step: String, labels: List<String>, screen: String? = null): Match? {
        if (step.isBlank() || labels.isEmpty()) return null
        val want = (words(step) - generic).ifEmpty { words(step) }
        if (want.isEmpty()) return null
        val sets = labels.map { words(it) }
        // 1. Words. The same words as one label (several rows with the same label: the first).
        sets.indexOfFirst { it == want }.takeIf { it >= 0 }?.let { return Match(it, labels[it], "words") }
        // All the step's words inside exactly one label ("Schedule" → "My Schedule"), unless a shorter label also fits
        // part of the step ("Dark mode" with both "Dark" and "Dark mode settings" on screen is anyone's guess).
        val inside = sets.indices.filter { sets[it].containsAll(want) && sets[it].size - want.size <= 2 }
        val partOf = sets.indices.any { sets[it].isNotEmpty() && want.containsAll(sets[it]) && sets[it] != want }
        if (inside.size == 1 && !partOf) return Match(inside[0], labels[inside[0]], "words")
        // 2. Needle: nearest by meaning, confirmed by its own tool call.
        return runCatching {
            val usable = labels.indices.filter { labels[it].length in 1..48 }.distinctBy { labels[it].lowercase() }.take(80)
            if (usable.isEmpty()) return null
            val v = vector(context, step)
            val ranked = usable.map { it to dot(v, vector(context, labels[it])) }.sortedByDescending { it.second }.take(8)
            val options = ranked.map { labels[it.first] }
            val tools = JSONArray().put(JSONObject().put("name", "tap_item").put("description", "Tap one item that is on the screen")
                .put("parameters", JSONObject().put("type", "object").put("properties", JSONObject().put("item", JSONObject().put("type", "string").put("description", "The item to tap").put("enum", JSONArray(options)))).put("required", JSONArray().put("item"))))
            val m = NeedleEngine.complete(context, "Tap ${step.take(200)}", tools.toString(), screen?.let { "screen: ${it.take(60)}" }.orEmpty()).getJSONObject("model")
            val call = m.optJSONArray("function_calls")?.optJSONObject(0) ?: return null
            val picked = call.optJSONObject("arguments")?.optString("item").orEmpty()
            if (call.optString("name") != "tap_item" || picked != options[0]) return null
            Match(ranked[0].first, picked, "needle")
        }.getOrNull()
    }
}
