package dev.autom8.ui

import android.content.Context
import android.os.Bundle
import dev.autom8.core.Diagnostics
import dev.autom8.core.Registry
import dev.autom8.workflow.LuaFormat
import dev.autom8.workflow.Variables
import io.github.rosemoe.sora.lang.Language
import io.github.rosemoe.sora.lang.completion.CompletionItemKind
import io.github.rosemoe.sora.lang.completion.CompletionPublisher
import io.github.rosemoe.sora.lang.smartEnter.NewlineHandleResult
import io.github.rosemoe.sora.lang.smartEnter.NewlineHandler
import io.github.rosemoe.sora.lang.styling.Styles
import io.github.rosemoe.sora.langs.textmate.TextMateLanguage
import io.github.rosemoe.sora.langs.textmate.registry.FileProviderRegistry
import io.github.rosemoe.sora.langs.textmate.registry.GrammarRegistry
import io.github.rosemoe.sora.langs.textmate.registry.ThemeRegistry
import io.github.rosemoe.sora.langs.textmate.registry.model.DefaultGrammarDefinition
import io.github.rosemoe.sora.langs.textmate.registry.provider.AssetsFileResolver
import io.github.rosemoe.sora.text.CharPosition
import io.github.rosemoe.sora.text.Content
import io.github.rosemoe.sora.text.ContentReference
import org.eclipse.tm4e.core.registry.IGrammarSource
import org.eclipse.tm4e.core.registry.IThemeSource

/**
 * TextMate Lua plus: completion that knows the SDK, local variables, the trigger's `event` fields and the fields
 * of SDK results; snippet insertion; smart Enter (indent + auto `end`) and two-space indentation.
 */
class RegistryLanguage(private val base: Language, private val registry: Registry, private val trigger: () -> String, private val modules: () -> Map<String, String> = { emptyMap() }) : Language by base {
    override fun requireAutoComplete(content: ContentReference, position: CharPosition, publisher: CompletionPublisher, extraArguments: Bundle) {
        val source = content.reference.toString()
        val before = source.take(position.index)
        val lineBefore = content.getLine(position.line).substring(0, position.column)
        // require("…") offers saved module names.
        Regex("require\\s*\\(\\s*[\"']([\\w.-]*)$").find(lineBefore)?.let { m ->
            val partial = m.groupValues[1]
            val names = modules().keys.filter { it.startsWith(partial, true) }.sorted()
            publisher.addItems(ArrayList<io.github.rosemoe.sora.lang.completion.CompletionItem>(names.map { LuaCompletionItem(it, "Saved Lua module", CompletionItemKind.Module, partial.length, detail = "module") }))
            publisher.updateList(); return
        }
        if (inStringOrComment(lineBefore)) return
        val prefix = Regex("[A-Za-z_][A-Za-z0-9_.:]*$").find(lineBefore)?.value ?: ""
        val items = completions(source, before.takeLast(6000), prefix)
        publisher.addItems(ArrayList<io.github.rosemoe.sora.lang.completion.CompletionItem>(items.take(80)))
        publisher.updateList()
    }

    private data class Candidate(val item: LuaCompletionItem, val rank: Int)

    private fun completions(source: String, before: String, prefix: String): List<LuaCompletionItem> {
        val out = mutableListOf<Candidate>()
        val sep = maxOf(prefix.lastIndexOf('.'), prefix.lastIndexOf(':'))
        val partial = if (sep >= 0) prefix.substring(sep + 1) else prefix
        fun add(label: String, desc: String, kind: CompletionItemKind, insert: String = label, cursor: Int = insert.length, detail: String? = null, boost: Int = 0) {
            if (partial.isNotEmpty() && !label.contains(partial, ignoreCase = true)) return
            val rank = when { label.startsWith(partial) -> 0; label.startsWith(partial, true) -> 1; else -> 3 } * 10 - boost
            out += Candidate(LuaCompletionItem(label, desc, kind, partial.length, insert, cursor, detail), rank)
        }
        if (sep >= 0) {
            val owner = prefix.substring(0, sep); val method = prefix[sep] == ':'
            when {
                method -> stdlib.getValue("string").forEach { (n, d) -> add(n, d, CompletionItemKind.Method, "$n()", n.length + 1) }
                owner == "event" -> eventFields(trigger()).forEach { (f, d) -> add(f.removePrefix("event."), d, CompletionItemKind.Field, boost = 2) }
                owner in stdlib -> stdlib.getValue(owner).forEach { (n, d) -> add(n, d, CompletionItemKind.Function, if (n in constants) n else "$n()", if (n in constants) n.length else n.length + 1) }
                resultFields(source, owner) != null -> resultFields(source, owner)!!.forEach { (f, t) -> add(f, t, CompletionItemKind.Field, detail = t, boost = 2) }
                moduleFunctions(source, owner) != null -> moduleFunctions(source, owner)!!.forEach { (f, params) -> add(f, "($params)", CompletionItemKind.Function, "$f()", f.length + 1, detail = "module", boost = 2) }
                else -> {
                    // Registry: namespaces, functions and symbolic values under `owner`.
                    val expected = Diagnostics(registry).expected(before)
                    registry.complete(prefix.replace(':', '.'), expected).forEach { s ->
                        val leaf = s.text.substringAfterLast('.')
                        val cap = registry.capabilities().find { it.path == s.text }
                        when {
                            cap != null -> { val snip = snippet(cap, registry); add(leaf, cap.description, CompletionItemKind.Function, snip.removePrefix(owner + "."), snippetCursor(snip.removePrefix(owner + ".")), friendlyAction(cap.path)) }
                            s.description.startsWith("Browse ") -> add(leaf, namespaceHint(s.text), CompletionItemKind.Module, detail = "namespace")
                            else -> add(leaf, s.description, CompletionItemKind.EnumMember, boost = if (expected != null) 3 else 0)
                        }
                    }
                }
            }
        } else {
            val expected = Diagnostics(registry).expected(before)
            if (expected != null) registry.complete(prefix, expected).forEach { add(it.text, it.description, CompletionItemKind.EnumMember, boost = 5) }
            Variables.declared(source).forEach { add(it, "Variable in this script", CompletionItemKind.Variable, boost = 4) }
            Regex("function\\s+([A-Za-z_]\\w*)\\s*\\(").findAll(source).map { it.groupValues[1] }.distinct().forEach { add(it, "Function in this script", CompletionItemKind.Function, "$it()", it.length + 1, boost = 3) }
            add("event", "Details of what triggered this run", CompletionItemKind.Variable, boost = 3)
            registry.complete(prefix).filter { '.' !in it.text }.forEach { add(it.text, namespaceHint(it.text), CompletionItemKind.Module, detail = "namespace", boost = 1) }
            stdlib.keys.forEach { add(it, "Lua $it library", CompletionItemKind.Module, detail = "lua") }
            globals.forEach { (n, d) -> add(n, d, CompletionItemKind.Function, "$n()", n.length + 1, detail = "lua") }
            snippets.forEach { (k, d, body) -> add(k, d, CompletionItemKind.Snippet, body, snippetCursor(body), detail = "snippet") }
        }
        return out.distinctBy { it.item.label.toString() + "|" + it.item.kind }.sortedWith(compareBy<Candidate> { it.rank }.thenBy { it.item.label.length }.thenBy { it.item.label.toString() }).map { it.item }
    }

    /** Functions of a saved module when `name` was assigned from `require("module")`. */
    private fun moduleFunctions(source: String, name: String): List<Pair<String, String>>? {
        val module = Regex("(?:local\\s+)?" + Regex.escape(name) + "\\s*=\\s*require\\s*\\(\\s*[\"']([\\w.-]+)").findAll(source).lastOrNull()?.groupValues?.get(1) ?: return null
        val code = modules()[module] ?: return null
        return Regex("(?m)^\\s*function\\s+[A-Za-z_]\\w*[.:]([A-Za-z_]\\w*)\\s*\\(([^)]*)\\)|^\\s*[A-Za-z_]\\w*\\.([A-Za-z_]\\w*)\\s*=\\s*function\\s*\\(([^)]*)\\)").findAll(code)
            .map { m -> (m.groupValues[1].ifEmpty { m.groupValues[3] }) to (m.groupValues[2].ifEmpty { m.groupValues[4] }) }.toList()
    }

    /** What a namespace holds, e.g. "Notifications · 2 functions". */
    private fun namespaceHint(path: String): String {
        val fns = registry.capabilities().count { it.path.startsWith("$path.") }
        val values = registry.symbols().count { it.path.startsWith("$path.") }
        val title = categoryOf(path)?.title ?: path.substringAfterLast('.').replaceFirstChar { it.uppercase() }
        return listOfNotNull(title, fns.takeIf { it > 0 }?.let { "$it function${if (it == 1) "" else "s"}" }, values.takeIf { it > 0 }?.let { "$it value${if (it == 1) "" else "s"}" }).joinToString(" · ")
    }

    /** Fields of `name` when it was assigned from an SDK call whose result shape is known, e.g. `reply` → text, sender… */
    private fun resultFields(source: String, name: String): List<Pair<String, String>>? {
        val call = Regex("(?:local\\s+)?" + Regex.escape(name) + "\\s*=\\s*([A-Za-z_][\\w.]*)\\s*\\(").findAll(source).lastOrNull()?.groupValues?.get(1) ?: return null
        val returns = registry.capabilities().find { it.path == call }?.returns ?: return null
        if (!returns.startsWith("{")) return null
        return Regex("([A-Za-z_]\\w*)\\s*:\\s*([^,}]+)").findAll(returns).map { it.groupValues[1] to it.groupValues[2].trim() }.toList()
    }

    private fun inStringOrComment(line: String): Boolean {
        var quote: Char? = null; var i = 0; var templateCode = 0
        while (i < line.length) {
            val c = line[i]
            if (quote != null) { if (c == '\\') i++ else if (c == quote) quote = null else if (quote == '`' && c == '{') { quote = null; templateCode++ } }
            else if (templateCode > 0 && c == '}') { templateCode--; quote = '`' }
            else if (c == '"' || c == '\'' || c == '`') quote = c
            else if (line.startsWith("--", i)) return true
            i++
        }
        return quote != null
    }

    override fun getNewlineHandlers(): Array<NewlineHandler> = arrayOf(LuaNewline)
    override fun useTab() = false
    override fun getIndentAdvance(content: ContentReference, line: Int, column: Int): Int =
        if (LuaFormat.delta(LuaFormat.scan(content.getLine(line).substring(0, column)).last().tokens) > 0) LuaFormat.UNIT.length else 0

    private object LuaNewline : NewlineHandler {
        override fun matchesRequirement(text: Content, position: CharPosition, style: Styles?): Boolean = true
        override fun handleNewline(text: Content, position: CharPosition, style: Styles?, tabSize: Int): NewlineHandleResult {
            val line = text.getLineString(position.line)
            val r = LuaFormat.enter(text.toString(), line.substring(0, position.column), line.substring(position.column))
            return NewlineHandleResult(r.text, r.cursorBack)
        }
    }

    companion object {
        /** Cursor goes into the first empty string, else after the first `(`, else to the end. */
        internal fun snippetCursor(s: String): Int = s.indexOf("\"\"").takeIf { it >= 0 }?.plus(1) ?: s.indexOf("  \n").takeIf { it >= 0 }?.plus(2) ?: s.indexOf('(').takeIf { it >= 0 && s.getOrNull(it + 1) == ')' }?.plus(1) ?: s.length

        private val constants = setOf("pi", "huge", "maxinteger", "mininteger")
        private val stdlib = mapOf(
            "string" to listOf("format" to "Build text from a pattern: format(\"%d items\", n)", "find" to "Position of text, or nil", "sub" to "Part of text: sub(s, from, to)", "gsub" to "Replace matches", "match" to "Capture a pattern", "gmatch" to "Iterate pattern matches",
                "lower" to "Lower-case copy", "upper" to "Upper-case copy", "len" to "Length", "rep" to "Repeat text", "reverse" to "Reverse text", "byte" to "Character codes", "char" to "Text from codes",
                "split" to "Split into a list: split(s, \",\")", "trim" to "Remove spaces at both ends", "startsWith" to "Does text start with…", "endsWith" to "Does text end with…", "contains" to "Does text contain… (plain text)",
                "replace" to "Replace plain text: replace(s, find, with)", "join" to "Join a list: join(list, \", \")", "capitalize" to "First letter upper-case", "padStart" to "Pad on the left to a length", "padEnd" to "Pad on the right to a length"),
            "math" to listOf("floor" to "Round down", "ceil" to "Round up", "max" to "Largest value", "min" to "Smallest value", "abs" to "Absolute value", "random" to "Random number", "sqrt" to "Square root", "fmod" to "Remainder", "tointeger" to "Convert to integer",
                "round" to "Round to nearest: round(x, places)", "clamp" to "Keep between: clamp(x, min, max)", "sign" to "-1, 0 or 1", "lerp" to "Blend between: lerp(a, b, t)", "map" to "Rescale: map(x, inMin, inMax, outMin, outMax)", "randomseed" to "Seed math.random", "pi" to "π", "huge" to "Infinity", "maxinteger" to "Largest integer", "mininteger" to "Smallest integer"),
            "table" to listOf("insert" to "Add to a list", "remove" to "Remove from a list", "concat" to "Join a list into text", "sort" to "Sort a list", "unpack" to "Spread a list into values", "pack" to "Collect values into a list",
                "find" to "Position of a value in a list", "clear" to "Remove everything", "clone" to "Copy a table (deep)", "create" to "List of n copies: create(n, value)", "count" to "Number of keys", "keys" to "List of keys"),
            "random" to listOf("int" to "Whole number: int(min, max)", "number" to "Decimal: number(min, max)", "chance" to "True with probability: chance(0.25)", "choice" to "Random item of a list", "shuffle" to "Shuffle a list in place", "sample" to "n different items: sample(list, n)", "seed" to "Make random repeatable"),
            "Random" to listOf("new" to "Generator with its own seed: Random.new(42) → :NextInteger(1, 6), :NextNumber(), :Shuffle(list)"),
            "bit32" to listOf("band" to "Bitwise AND", "bor" to "Bitwise OR", "bxor" to "Bitwise XOR", "bnot" to "Bitwise NOT", "lshift" to "Shift left", "rshift" to "Shift right (logical)", "arshift" to "Shift right (keeps sign)",
                "btest" to "Any bits in common?", "extract" to "Read bits: extract(n, field, width)", "replace" to "Write bits: replace(n, v, field, width)", "countlz" to "Leading zero bits"),
            "task" to listOf("wait" to "Pause: task.wait(seconds)"),
            "utf8" to listOf("char" to "Text from code points", "len" to "Number of characters", "codepoint" to "Code points of text"),
        )
        private val globals = listOf("tostring" to "Convert any value to text", "tonumber" to "Convert text to a number", "type" to "Name of a value's type", "ipairs" to "Iterate a list in order", "pairs" to "Iterate all keys of a table",
            "pcall" to "Call a function, catching errors", "error" to "Stop with an error", "assert" to "Stop if a condition is false", "select" to "Pick from arguments", "require" to "Load a saved Lua module", "print" to "Write values to the log", "next" to "Next key of a table",
            "wait" to "Pause this run: wait(seconds)", "typeof" to "Type name, e.g. \"string\" or \"Asset\"")
        private val snippets = listOf(
            Triple("if", "If … then … end", "if  then\n  \nend"), Triple("ifelse", "If … else … end", "if  then\n  \nelse\n  \nend"),
            Triple("for", "Repeat a number of times", "for i = 1, 10 do\n  \nend"), Triple("foreach", "Loop over a list", "for _, item in ipairs() do\n  \nend"),
            Triple("forpairs", "Loop over a table's keys", "for key, value in pairs() do\n  \nend"), Triple("while", "Loop while a condition holds", "while  do\n  \nend"),
            Triple("repeat", "Repeat until a condition holds", "repeat\n  \nuntil "), Triple("function", "Define a function", "local function name()\n  \nend"),
            Triple("local", "Declare a variable", "local "), Triple("return", "Return a value", "return "), Triple("elseif", "Another condition", "elseif  then\n  "),
            Triple("ask", "Ask the user and keep the answer", "local answer = input.ask({prompt = \"\", kind = input.Kind.Text})"),
            Triple("multiline", "Text over several lines", "\"\"\"\n\n\"\"\""), Triple("template", "Text with {values}", "`{}`"),
            Triple("trycatch", "Run code and catch errors", "local ok, err = pcall(function()\n  \nend)\nif not ok then\n  log.error(err)\nend"),
        )

        @Synchronized fun create(context: Context, registry: Registry, trigger: () -> String = { "manual" }, modules: () -> Map<String, String> = { emptyMap() }): RegistryLanguage {
            val grammar = GrammarRegistry.getInstance()
            if (grammar.findGrammar("source.lua") == null) {
                FileProviderRegistry.getInstance().addFileProvider(AssetsFileResolver(context.assets))
                grammar.loadGrammar(DefaultGrammarDefinition.withLanguageConfiguration(IGrammarSource.fromInputStream(context.assets.open("lua.tmLanguage.json"), "lua.tmLanguage.json", Charsets.UTF_8), "lua-language.json", "lua", "source.lua"))
                ThemeRegistry.getInstance().loadTheme(IThemeSource.fromInputStream(context.assets.open("editor-theme.json"), "editor-theme.json", Charsets.UTF_8))
            }
            return RegistryLanguage(TextMateLanguage.create("source.lua", true), registry, trigger, modules)
        }
    }
}
