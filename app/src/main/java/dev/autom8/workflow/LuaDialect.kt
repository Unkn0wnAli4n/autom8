package dev.autom8.workflow

/**
 * Autom8's small additions to Lua, translated to plain Lua 5.4 before running. Every line stays on the same line
 * number, so error messages point at the right place.
 *
 *  - Multi-line text:      """two
 *                          lines"""            → a normal string (escapes like \n still work)
 *  - Text with values:     `Hi {name}, {n + 1} new` → __interp("Hi ", name, ", ", n + 1, " new")
 *                          (\{ \} \` give literal characters; tables inside {} are shown as JSON)
 */
object LuaDialect {
    fun translate(source: String): String {
        if (!source.contains("\"\"\"") && !source.contains('`')) return source
        val out = StringBuilder(source.length + 32)
        var i = 0
        while (i < source.length) {
            val c = source[i]
            when {
                source.startsWith("--", i) -> {                         // comments are copied untouched
                    val long = longOpen(source, i + 2)
                    val end = if (long != null) source.indexOf("]" + "=".repeat(long - 2) + "]", i + 2 + long).let { if (it < 0) source.length else it + long }
                              else source.indexOf('\n', i).let { if (it < 0) source.length else it }
                    out.append(source, i, end); i = end
                }
                c == '[' && longOpen(source, i) != null -> {            // long strings are copied untouched
                    val n = longOpen(source, i)!!
                    val close = source.indexOf("]" + "=".repeat(n - 2) + "]", i + n).let { if (it < 0) source.length else it + n }
                    out.append(source, i, close); i = close
                }
                source.startsWith("\"\"\"", i) -> {
                    val end = source.indexOf("\"\"\"", i + 3)
                    require(end >= 0) { "Unclosed \"\"\" text that starts on line ${line(source, i)}" }
                    out.append(multiline(source.substring(i + 3, end))); i = end + 3
                }
                c == '"' || c == '\'' -> { val end = quotedEnd(source, i); out.append(source, i, end); i = end }
                c == '`' -> { val (code, end) = template(source, i); out.append(code); i = end }
                else -> { out.append(c); i++ }
            }
        }
        return out.toString()
    }

    private fun line(s: String, i: Int) = s.take(i).count { it == '\n' } + 1
    private fun longOpen(s: String, i: Int): Int? {
        if (i >= s.length || s[i] != '[') return null
        var j = i + 1; while (j < s.length && s[j] == '=') j++
        return if (j < s.length && s[j] == '[') j - i + 1 else null
    }
    private fun quotedEnd(s: String, start: Int): Int {
        val q = s[start]; var i = start + 1
        while (i < s.length) { val c = s[i]; if (c == '\\') i += 2 else if (c == q || c == '\n') return i + 1 else i++ }
        return s.length
    }

    /** Body of a quoted Lua string: newlines become backslash-newline (same meaning, same line count). */
    private fun quoted(text: String, unescape: (String) -> String = { it }): String {
        val sb = StringBuilder("\"")
        var i = 0
        val t = unescape(text)
        while (i < t.length) {
            val c = t[i]
            when {
                c == '\\' && i + 1 < t.length -> { sb.append(c).append(t[i + 1]); i += 2; continue }
                c == '"' -> sb.append("\\\"")
                c == '\n' -> sb.append("\\\n")
                c == '\r' -> {}
                else -> sb.append(c)
            }
            i++
        }
        return sb.append('"').toString()
    }

    /** A leading newline right after the opening """ is dropped (but kept as a line break in the code). */
    private fun multiline(body: String): String =
        if (body.startsWith("\n")) "\"\" ..\n" + quoted(body.substring(1)) else if (body.startsWith("\r\n")) "\"\" ..\r\n" + quoted(body.substring(2)) else quoted(body)

    /** `text {expr} text` → __interp("text ", expr, " text"). Returns the code and the index after the closing backtick. */
    private fun template(s: String, start: Int): Pair<String, Int> {
        val parts = mutableListOf<String>()
        val lit = StringBuilder()
        var i = start + 1
        fun flush() { if (lit.isNotEmpty()) { parts += quoted(lit.toString()); lit.clear() } }
        while (true) {
            require(i < s.length) { "Unclosed ` text that starts on line ${line(s, start)}" }
            val c = s[i]
            when {
                c == '\\' && i + 1 < s.length && s[i + 1] in "`{}" -> { lit.append(s[i + 1]); i += 2 }
                c == '\\' && i + 1 < s.length -> { lit.append(c).append(s[i + 1]); i += 2 }
                c == '`' -> { i++; break }
                c == '{' -> {
                    flush()
                    val end = exprEnd(s, i + 1) ?: throw IllegalArgumentException("Unclosed { in ` text on line ${line(s, i)}")
                    val expr = s.substring(i + 1, end)
                    require(expr.isNotBlank()) { "Empty {} in ` text on line ${line(s, i)}" }
                    parts += "(" + translate(expr) + ")"
                    i = end + 1
                }
                else -> { lit.append(c); i++ }
            }
        }
        flush()
        return (if (parts.isEmpty()) "\"\"" else "__interp(" + parts.joinToString(", ") + ")") to i
    }

    /** Index of the } that closes an interpolation, skipping nested braces, strings and templates. */
    private fun exprEnd(s: String, from: Int): Int? {
        var depth = 0; var i = from
        while (i < s.length) {
            val c = s[i]
            when {
                c == '"' || c == '\'' -> { i = quotedEnd(s, i); continue }
                c == '`' -> { i = runCatching { template(s, i).second }.getOrElse { return null }; continue }
                c == '{' -> depth++
                c == '}' -> { if (depth == 0) return i; depth-- }
            }
            i++
        }
        return null
    }
}
