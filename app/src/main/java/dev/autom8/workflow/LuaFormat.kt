package dev.autom8.workflow

/** Structure-aware Lua indentation used by Format, smart Enter and auto-dedent. */
object LuaFormat {
    const val UNIT = "  "

    /** Per-line summary: words/brackets outside strings and comments, and whether the line begins inside a long string/comment. */
    data class LineInfo(val tokens: List<String>, val protectedStart: Boolean)

    fun scan(source: String): List<LineInfo> {
        val lines = mutableListOf<LineInfo>()
        var tokens = mutableListOf<String>(); var protectedStart = false
        var i = 0; var longClose: String? = null
        fun endLine() { lines += LineInfo(tokens, protectedStart); tokens = mutableListOf(); protectedStart = longClose != null }
        while (i < source.length) {
            val c = source[i]
            if (longClose != null) {
                if (source.startsWith(longClose!!, i)) { i += longClose!!.length; longClose = null; continue }
                if (c == '\n') endLine(); i++; continue
            }
            if (c == '\n') { endLine(); i++; continue }
            if (c == '-' && source.startsWith("--", i)) {
                val open = longOpen(source, i + 2)
                if (open != null) { longClose = "]" + "=".repeat(open - 2) + "]"; i += 2 + open; continue }
                while (i < source.length && source[i] != '\n') i++
                continue
            }
            if (c == '[') { val open = longOpen(source, i); if (open != null) { longClose = "]" + "=".repeat(open - 2) + "]"; i += open; tokens += "string"; continue } }
            if (source.startsWith("\"\"\"", i)) {   // multi-line text: lines inside keep their indentation
                val end = source.indexOf("\"\"\"", i + 3).let { if (it < 0) source.length else it + 3 }
                for (k in i until end) if (source[k] == '\n') { lines += LineInfo(tokens, protectedStart); tokens = mutableListOf(); protectedStart = true }
                tokens += "string"; i = end; continue
            }
            if (c == '`') {
                var j = i + 1; var depth = 0
                while (j < source.length) { val ch = source[j]; if (ch == '\\') { j += 2; continue }; if (ch == '{') depth++ else if (ch == '}') depth-- else if (ch == '`' && depth <= 0) { j++; break }; j++ }
                j = j.coerceAtMost(source.length)
                for (k in i until j) if (source[k] == '\n') { lines += LineInfo(tokens, protectedStart); tokens = mutableListOf(); protectedStart = true }
                tokens += "string"; i = j; continue
            }
            if (c == '"' || c == '\'') {
                i++; while (i < source.length && source[i] != '\n') { if (source[i] == '\\') i += 2 else if (source[i++] == c) break }
                tokens += "string"; continue
            }
            if (c.isLetter() || c == '_') { val s = i; while (i < source.length && (source[i].isLetterOrDigit() || source[i] == '_')) i++; tokens += source.substring(s, i); continue }
            if (c in "(){}[]") tokens += c.toString()
            i++
        }
        lines += LineInfo(tokens, protectedStart)
        return lines
    }
    /** Length of a long-bracket opener `[==[` at `i`, or null. */
    private fun longOpen(s: String, i: Int): Int? {
        if (i >= s.length || s[i] != '[') return null
        var j = i + 1; while (j < s.length && s[j] == '=') j++
        return if (j < s.length && s[j] == '[') j - i + 1 else null
    }

    private val closers = setOf("end", "until", "}", ")", "]")
    /** Number of closing tokens at the start of a line (they belong to the outer level). */
    fun leadingClosers(tokens: List<String>): Int { var n = 0; for (t in tokens) { if (t in closers || t == "else" || t == "elseif") n++ else break }; return n }
    /** Net depth change of a line. */
    fun delta(tokens: List<String>): Int {
        var d = 0; var pendingDo = 0
        for (t in tokens) when (t) {
            "function", "then", "repeat", "{", "(", "[" -> d++
            "for", "while" -> pendingDo++
            "do" -> if (pendingDo > 0) { pendingDo--; d++ } else d++
            "end", "until", "}", ")", "]" -> d--
            "else" -> {}               // closes the then-branch and opens the else-branch
            "elseif" -> d--            // its `then` reopens
        }
        return d
    }

    /**
     * Indent level of every line. Openers are kept on a stack tagged with their line, and all openers on one
     * line count as a single level, so `events.on(x, function(e)` indents its body once and `end)` closes it.
     */
    fun levels(source: String): List<Int> {
        val stack = mutableListOf<Int>()
        return scan(source).mapIndexed { n, li ->
            val leading = leadingClosers(li.tokens)
            val level = stack.dropLast(leading.coerceAtMost(stack.size)).distinct().size
            var pendingDo = 0
            for (t in li.tokens) when (t) {
                "function", "then", "repeat", "{", "(", "[" -> stack += n
                "for", "while" -> pendingDo++
                "do" -> { if (pendingDo > 0) pendingDo--; stack += n }
                "end", "until", "}", ")", "]" -> stack.removeLastOrNull()
                "else" -> { stack.removeLastOrNull(); stack += n }
                "elseif" -> stack.removeLastOrNull()
            }
            level
        }
    }

    /** Re-indents every line by structure. Lines starting inside long strings/comments are left unchanged. */
    fun reindent(source: String): String {
        val info = scan(source); val levels = levels(source)
        return source.split('\n').mapIndexed { n, line ->
            when {
                info.getOrNull(n)?.protectedStart == true -> line
                line.isBlank() -> ""
                else -> UNIT.repeat(levels.getOrElse(n) { 0 }) + line.trimStart(' ', '\t')
            }
        }.joinToString("\n")
    }

    /** Depth of the block structure (openers minus closers) for the whole document; > 0 means something is unclosed. */
    fun openBalance(source: String): Int = scan(source).sumOf { delta(it.tokens) }

    /** What Enter should insert after `before` (text before the cursor on its line). */
    data class Enter(val text: String, val cursorBack: Int)
    fun enter(document: String, before: String, after: String): Enter {
        val indent = before.takeWhile { it == ' ' || it == '\t' }
        val tokens = scan(before).last().tokens
        val trimmedAfter = after.trim()
        // Cursor between brackets typed as an auto-closed pair: open a new indented line between them.
        if (before.trimEnd().lastOrNull() in listOf('{', '(', '[') && trimmedAfter.firstOrNull() in listOf('}', ')', ']')) {
            return Enter("\n$indent$UNIT\n$indent", indent.length + 1)
        }
        val opens = delta(tokens) > 0 || (tokens.lastOrNull() in setOf("else", "then", "do", "repeat") && delta(tokens) >= 0) || tokens.firstOrNull() == "elseif" && tokens.lastOrNull() == "then"
        if (!opens) return Enter("\n$indent", 0)
        val inner = "\n$indent$UNIT"
        // Only add a closer when the document really is unbalanced and nothing else follows the cursor.
        if (trimmedAfter.isNotEmpty() || openBalance(document) <= 0 || tokens.firstOrNull() == "else" || tokens.firstOrNull() == "elseif") return Enter(inner, 0)
        val last = tokens.lastOrNull()
        val closer = when {
            last == "repeat" -> "until "
            last == "{" -> "}"
            last == "(" -> ")"
            last == "[" -> "]"
            else -> {
                // `events.on(x, function(e)` opens a call bracket before `function`: close both.
                val fn = tokens.lastIndexOf("function")
                val openParens = if (fn >= 0) tokens.take(fn).count { it == "(" } - tokens.take(fn).count { it == ")" } else 0
                val openBraces = if (fn >= 0) tokens.take(fn).count { it == "{" } - tokens.take(fn).count { it == "}" } else 0
                "end" + "}".repeat(openBraces.coerceAtLeast(0)).let { b -> if (openParens > 0) ")".repeat(openParens) else b }
            }
        }
        val tail = "\n$indent$closer"
        return Enter(inner + tail, tail.length)
    }

    /** Indentation a line should get once its content is a closing keyword such as `end` or `else`. */
    fun dedentFor(source: String, lineIndex: Int): String? {
        val line = source.split('\n').getOrNull(lineIndex) ?: return null
        if (line.trim() !in setOf("end", "else", "elseif", "until", "}", ")", "end)", "]", "})")) return null
        val target = UNIT.repeat(levels(source).getOrElse(lineIndex) { 0 })
        return if (line.takeWhile { it == ' ' || it == '\t' } == target) null else target
    }
}
