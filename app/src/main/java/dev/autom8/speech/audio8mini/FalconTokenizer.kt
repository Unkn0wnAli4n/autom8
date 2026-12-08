// Tokenizer for Edge0/audio8-TTS-0.1B-ONNX-INT8 (Apache-2.0): the Falcon-H1 byte-level BPE in its tokenizer.json.
package dev.autom8.speech.audio8mini

import android.util.JsonReader
import android.util.JsonToken
import java.io.File
import java.io.Reader

/**
 * Byte-level BPE matching the Hugging Face `tokenizers` pipeline of the 0.1B model's tokenizer.json, with
 * add_special_tokens = false:
 *  1. split on added tokens (`<|im_start|>`, `<|voice|>` …; all `normalized: false`), longest match first;
 *  2. no normalizer;
 *  3. pre-tokenizers in order: Punctuation (Contiguous) → Split(Falcon regex, Isolated) → ByteLevel (no regex,
 *     no prefix space) → Split([0-9], Isolated);
 *  4. BPE merges by rank.
 * Checked against the reference library's ids by FalconTokenizerTest / the device test.
 */
class FalconTokenizer private constructor(
    private val vocab: HashMap<String, Int>,
    private val ranks: HashMap<String, Int>,
    private val added: List<Pair<String, Int>>,
) {
    private val byteToChar = CharArray(256)
    private val addedByFirst: Map<Char, List<Pair<String, Int>>> = added.filter { it.first.isNotEmpty() }.groupBy { it.first[0] }
    private val cache = object : LinkedHashMap<String, IntArray>(512, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, IntArray>?) = size > 4096
    }

    init {
        // GPT-2 byte-to-unicode table: printable bytes map to themselves, the rest to U+0100.. in order.
        val direct = (('!'.code..'~'.code) + ('¡'.code..'¬'.code) + ('®'.code..'ÿ'.code)).toHashSet()
        var next = 256
        for (b in 0 until 256) byteToChar[b] = if (b in direct) b.toChar() else (next++).toChar()
    }

    val vocabSize: Int get() = vocab.size

    fun id(token: String): Int = vocab[token] ?: added.firstOrNull { it.first == token }?.second ?: error("no token $token")

    @Synchronized fun encode(text: String): IntArray {
        val out = ArrayList<Int>(text.length / 2 + 4)
        var i = 0
        var start = 0
        while (i < text.length) {
            val hit = addedByFirst[text[i]]?.firstOrNull { text.startsWith(it.first, i) }
            if (hit != null) {
                if (i > start) encodePlain(text.substring(start, i), out)
                out += hit.second
                i += hit.first.length
                start = i
            } else i++
        }
        if (start < text.length) encodePlain(text.substring(start), out)
        return out.toIntArray()
    }

    private fun encodePlain(text: String, out: MutableList<Int>) {
        for (punctPiece in splitPunctuation(text)) {
            for (piece in splitIsolated(PATTERN, punctPiece)) {
                val bytes = piece.toByteArray(Charsets.UTF_8)
                val mapped = StringBuilder(bytes.size).apply { for (b in bytes) append(byteToChar[b.toInt() and 0xFF]) }.toString()
                for (word in splitIsolated(DIGIT, mapped)) {
                    val ids = cache[word] ?: bpe(word).also { cache[word] = it }
                    for (id in ids) out += id
                }
            }
        }
    }

    /** BPE on one pre-tokenized word: merge the lowest-ranked adjacent pair until none is in the merge table. */
    private fun bpe(word: String): IntArray {
        vocab[word]?.let { return intArrayOf(it) }
        val parts = ArrayList<String>(word.length)
        var k = 0
        while (k < word.length) { val n = Character.charCount(word.codePointAt(k)); parts += word.substring(k, k + n); k += n }
        while (parts.size > 1) {
            var best = Int.MAX_VALUE
            var at = -1
            for (j in 0 until parts.size - 1) {
                val r = ranks[parts[j] + " " + parts[j + 1]] ?: continue
                if (r < best) { best = r; at = j }
            }
            if (at < 0) break
            parts[at] = parts[at] + parts[at + 1]
            parts.removeAt(at + 1)
        }
        // The vocabulary holds all 256 byte symbols, so every part has an id.
        return IntArray(parts.size) { vocab[parts[it]] ?: error("token '${parts[it]}' missing from the vocabulary") }
    }

    companion object {
        /** White_Space, as `\s` means in the reference (Oniguruma, Unicode). */
        private const val WS = "\\t\\n\\u000B\\f\\r \\u0085\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000"
        private val PATTERN = Regex(
            "[^\\r\\n\\p{L}\\p{N}]?[\\p{Lu}\\p{Lt}\\p{Lm}\\p{Lo}\\p{M}]*[\\p{Ll}\\p{Lm}\\p{Lo}\\p{M}]+" +
                "|[^\\r\\n\\p{L}\\p{N}]?[\\p{Lu}\\p{Lt}\\p{Lm}\\p{Lo}\\p{M}]+[\\p{Ll}\\p{Lm}\\p{Lo}\\p{M}]*" +
                "|\\p{N}| ?[^$WS\\p{L}\\p{N}]+[\\r\\n/]*|[$WS]*[\\r\\n]+|[$WS]+(?![^$WS])|[$WS]+")
        private val DIGIT = Regex("[0-9]")

        /** The `Isolated` split: matches and the text between them, in order, without empty pieces. */
        internal fun splitIsolated(re: Regex, s: String): List<String> {
            val out = ArrayList<String>()
            var last = 0
            for (m in re.findAll(s)) {
                if (m.range.first > last) out += s.substring(last, m.range.first)
                if (!m.range.isEmpty()) out += m.value
                last = m.range.last + 1
            }
            if (last < s.length) out += s.substring(last)
            return out
        }

        /** Rust's `char::is_ascii_punctuation || is_punctuation` (Unicode P* categories). */
        internal fun isPunct(cp: Int): Boolean {
            if (cp < 128) return cp in 33..47 || cp in 58..64 || cp in 91..96 || cp in 123..126
            return when (Character.getType(cp).toByte()) {
                Character.CONNECTOR_PUNCTUATION, Character.DASH_PUNCTUATION, Character.START_PUNCTUATION, Character.END_PUNCTUATION,
                Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION, Character.OTHER_PUNCTUATION -> true
                else -> false
            }
        }

        /** Punctuation pre-tokenizer, Contiguous: runs of punctuation become one piece, separate from the rest. */
        internal fun splitPunctuation(s: String): List<String> {
            val out = ArrayList<String>()
            var start = 0
            var i = 0
            var prev: Boolean? = null
            while (i < s.length) {
                val cp = s.codePointAt(i)
                val p = isPunct(cp)
                if (prev != null && p != prev) { out += s.substring(start, i); start = i }
                prev = p
                i += Character.charCount(cp)
            }
            if (start < s.length) out += s.substring(start)
            return out
        }

        fun load(file: File): FalconTokenizer = file.bufferedReader(Charsets.UTF_8, 1 shl 16).use { load(it) }

        fun load(reader: Reader): FalconTokenizer {
            val vocab = HashMap<String, Int>(70_000)
            val ranks = HashMap<String, Int>(70_000)
            val added = ArrayList<Pair<String, Int>>()
            JsonReader(reader).use { r ->
                r.beginObject()
                while (r.hasNext()) {
                    when (r.nextName()) {
                        "added_tokens" -> {
                            r.beginArray()
                            while (r.hasNext()) {
                                var id = -1; var content: String? = null
                                r.beginObject()
                                while (r.hasNext()) when (r.nextName()) { "id" -> id = r.nextInt(); "content" -> content = r.nextString(); else -> r.skipValue() }
                                r.endObject()
                                if (content != null && id >= 0) added += content to id
                            }
                            r.endArray()
                        }
                        "model" -> {
                            r.beginObject()
                            while (r.hasNext()) {
                                when (r.nextName()) {
                                    "vocab" -> { r.beginObject(); while (r.hasNext()) vocab[r.nextName()] = r.nextInt(); r.endObject() }
                                    "merges" -> {
                                        r.beginArray()
                                        var rank = 0
                                        while (r.hasNext()) {
                                            val pair = if (r.peek() == JsonToken.BEGIN_ARRAY) {
                                                r.beginArray(); val a = r.nextString(); val b = r.nextString(); r.endArray(); "$a $b"
                                            } else r.nextString()
                                            ranks[pair] = rank++
                                        }
                                        r.endArray()
                                    }
                                    else -> r.skipValue()
                                }
                            }
                            r.endObject()
                        }
                        else -> r.skipValue()
                    }
                }
                r.endObject()
            }
            // Longest first, so "<|im_start|>" wins over any shorter added token that is its prefix.
            return FalconTokenizer(vocab, ranks, added.sortedByDescending { it.first.length })
        }
    }
}
