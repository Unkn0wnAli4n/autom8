// Adapted from litert-community/Audio8-TTS-Realistic-0.6b at dcf477032785f2dda4af08c89a0de8509e511c6f. Apache-2.0.
package dev.autom8.speech.audio8

import dev.autom8.BuildConfig

import org.json.JSONObject

/**
 * The fixed prompt fragments and tokenizer test vectors of `demo/prompt_constants.json` (ids produced by the
 * `tokenizers` library from the shipped tokenizer.json), packaged as an asset at build time.
 */
class PromptConstants(json: String) {
    class Vector(val name: String, val text: String, val ids: IntArray)

    val fragments: Map<String, IntArray>
    val fragmentTexts: Map<String, String>
    val vectors: List<Vector>
    val ids: Map<String, Int>
    val source: String

    init {
        val o = JSONObject(json)
        source = o.optString("source")
        val f = o.getJSONObject("fragments")
        val frag = LinkedHashMap<String, IntArray>()
        val texts = LinkedHashMap<String, String>()
        for (k in f.keys()) {
            val e = f.getJSONObject(k)
            frag[k] = ints(e.getJSONArray("ids"))
            texts[k] = e.getString("text")
        }
        fragments = frag
        fragmentTexts = texts
        val tv = o.getJSONObject("test_vectors")
        vectors = tv.keys().asSequence().map { k ->
            val e = tv.getJSONObject(k)
            Vector(k, e.getString("text"), ints(e.getJSONArray("ids")))
        }.toList()
        val idObj = o.getJSONObject("ids")
        ids = idObj.keys().asSequence().associateWith { idObj.getInt(it) }
    }

    private fun ints(a: org.json.JSONArray) = IntArray(a.length()) { a.getInt(it) }
}
