package dev.autom8.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.withStyle

/**
 * Syntax colours for Lua code in the docs and API reference, matching the editor's "Autom8 Night" theme.
 * Understands Autom8's additions: """ multi-line text and `text {expr}` templates.
 */
internal object LuaHighlight {
    private val keyword = SpanStyle(color = Color(0xFFC8ABF2))
    private val string = SpanStyle(color = Color(0xFF8ED6C8))
    private val number = SpanStyle(color = Color(0xFFF2BF6C))
    private val comment = SpanStyle(color = Color(0xFF7F8396), fontStyle = FontStyle.Italic)
    private val call = SpanStyle(color = Color(0xFF8FB8F5))
    private val sdk = SpanStyle(color = Color(0xFFF0A988))
    private val brace = SpanStyle(color = Color(0xFFF2BF6C))
    private val keywords = setOf("and", "break", "do", "else", "elseif", "end", "for", "function", "goto", "if", "in", "local", "not", "or", "repeat", "return", "then", "until", "while", "continue")
    private val constants = setOf("true", "false", "nil")
    private val globals = setOf("print", "wait", "pairs", "ipairs", "tostring", "tonumber", "type", "typeof", "assert", "error", "pcall", "select", "require", "next", "setmetatable", "getmetatable")

    fun highlight(code: String): AnnotatedString = buildAnnotatedString { append(this, code, 0, code.length) }

    private fun append(b: AnnotatedString.Builder, s: String, from: Int, to: Int) {
        var i = from
        fun styled(style: SpanStyle, end: Int) { b.withStyle(style) { append(s.substring(i, end)) }; i = end }
        while (i < to) {
            val c = s[i]
            when {
                s.startsWith("--", i) -> {
                    val block = Regex("^--\\[(=*)\\[").find(s.substring(i, minOf(to, i + 8)))
                    val end = if (block != null) s.indexOf("]" + block.groupValues[1] + "]", i).let { if (it < 0) to else minOf(to, it + block.groupValues[1].length + 2) }
                    else s.indexOf('\n', i).let { if (it < 0 || it > to) to else it }
                    styled(comment, end)
                }
                s.startsWith("\"\"\"", i) -> styled(string, s.indexOf("\"\"\"", i + 3).let { if (it < 0) to else minOf(to, it + 3) })
                s.startsWith("[[", i) || Regex("^\\[=+\\[").containsMatchIn(s.substring(i, minOf(to, i + 6))) -> {
                    val eq = s.substring(i + 1).takeWhile { it == '=' }
                    styled(string, s.indexOf("]$eq]", i + 2).let { if (it < 0) to else minOf(to, it + eq.length + 2) })
                }
                c == '"' || c == '\'' -> {
                    var j = i + 1
                    while (j < to && s[j] != c && s[j] != '\n') { if (s[j] == '\\') j++; j++ }
                    styled(string, minOf(to, j + 1))
                }
                c == '`' -> {
                    // Template: literal parts as strings, {expr} parts highlighted as code.
                    b.withStyle(string) { append('`') }; i++
                    while (i < to && s[i] != '`') {
                        if (s[i] == '\\' && i + 1 < to) { b.withStyle(string) { append(s.substring(i, i + 2)) }; i += 2; continue }
                        if (s[i] == '{') {
                            var depth = 1; var j = i + 1
                            while (j < to && depth > 0) { if (s[j] == '{') depth++ else if (s[j] == '}') depth--; if (depth > 0) j++ }
                            b.withStyle(brace) { append('{') }
                            append(b, s, i + 1, minOf(j, to))
                            if (j < to) b.withStyle(brace) { append('}') }
                            i = minOf(to, j + 1); continue
                        }
                        val next = (i until to).firstOrNull { s[it] == '`' || s[it] == '{' || s[it] == '\\' } ?: to
                        b.withStyle(string) { append(s.substring(i, maxOf(next, i + 1))) }; i = maxOf(next, i + 1)
                    }
                    if (i < to) { b.withStyle(string) { append('`') }; i++ }
                }
                c.isDigit() || (c == '.' && i + 1 < to && s[i + 1].isDigit()) -> {
                    var j = i + 1
                    while (j < to && (s[j].isLetterOrDigit() || s[j] == '.' || s[j] == '_')) j++
                    styled(number, j)
                }
                c.isLetter() || c == '_' -> {
                    var j = i + 1
                    while (j < to && (s[j].isLetterOrDigit() || s[j] == '_' || (s[j] == '.' && j + 1 < to && (s[j + 1].isLetter() || s[j + 1] == '_')))) j++
                    val word = s.substring(i, j)
                    var k = j; while (k < to && s[k] == ' ') k++
                    val calls = k < to && (s[k] == '(' || s[k] == '{' || s[k] == '"' || s[k] == '`')
                    when {
                        word in keywords -> styled(keyword, j)
                        word in constants -> styled(number, j)
                        word.contains('.') && !calls -> styled(sdk, j)          // tts.Engine.Audio8, apps.Settings …
                        calls || word in globals -> styled(call, j)
                        else -> { b.append(word); i = j }
                    }
                }
                else -> { b.append(c); i++ }
            }
        }
    }
}
