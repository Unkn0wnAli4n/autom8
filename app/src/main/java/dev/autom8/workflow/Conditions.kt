package dev.autom8.workflow

/**
 * A small, lossless visual model for `if`/`while` conditions.
 * Only expressions that render back to exactly the same shape are parsed; anything else stays a raw Lua expression.
 */
object Conditions {
    enum class Op(val label: String, val unary: Boolean = false) {
        Eq("is"), Ne("is not"), Lt("is less than"), Gt("is more than"), Le("is at most"), Ge("is at least"),
        Contains("contains"), Empty("is empty", true), Exists("has a value", true)
    }
    data class Clause(val left: String, val op: Op, val right: String = "")
    data class Condition(val clauses: List<Clause>, val any: Boolean = false)

    fun render(c: Condition): String = c.clauses.joinToString(if (c.any) " or " else " and ") { render(it) }
    fun render(c: Clause): String = when (c.op) {
        Op.Eq -> "${c.left} == ${c.right}"
        Op.Ne -> "${c.left} ~= ${c.right}"
        Op.Lt -> "${c.left} < ${c.right}"
        Op.Gt -> "${c.left} > ${c.right}"
        Op.Le -> "${c.left} <= ${c.right}"
        Op.Ge -> "${c.left} >= ${c.right}"
        Op.Contains -> "string.find(tostring(${c.left}), ${c.right}, 1, true)"
        Op.Empty -> "(${c.left} == nil or ${c.left} == \"\")"
        Op.Exists -> "${c.left} ~= nil"
    }

    fun parse(expression: String): Condition? {
        val source = expression.trim()
        if (source.isEmpty()) return null
        val parts = splitTopLevel(source) ?: return null
        val clauses = parts.first.map { parseClause(it) ?: return null }
        return Condition(clauses, parts.second).takeIf { render(it) == source }
    }

    /** Splits on top-level `and`/`or`; mixed connectives are not representable and return null. */
    private fun splitTopLevel(source: String): Pair<List<String>, Boolean>? {
        val out = mutableListOf<String>(); var depth = 0; var start = 0; var connective: String? = null
        for (t in LuaSyntax.tokens(source)) {
            when (t.text) {
                "(", "{", "[" -> depth++
                ")", "}", "]" -> depth--
                "and", "or" -> if (depth == 0) {
                    if (connective != null && connective != t.text) return null
                    connective = t.text; out += source.substring(start, t.start).trim(); start = t.end
                }
            }
        }
        out += source.substring(start).trim()
        return if (out.any { it.isEmpty() }) null else out to (connective == "or")
    }

    private fun parseClause(c: String): Clause? {
        Regex("^\\((.+) == nil or (.+) == \"\"\\)$").matchEntire(c)?.let { m -> if (m.groupValues[1] == m.groupValues[2]) return Clause(m.groupValues[1], Op.Empty) }
        if (c.startsWith("string.find(tostring(") && c.endsWith(", 1, true)")) {
            val args = LuaSyntax.split(c.removePrefix("string.find(").removeSuffix(")"))
            if (args.size == 4 && args[0].startsWith("tostring(") && args[0].endsWith(")")) return Clause(args[0].removePrefix("tostring(").removeSuffix(")"), Op.Contains, args[1])
        }
        val tokens = LuaSyntax.tokens(c); var depth = 0
        for ((i, t) in tokens.withIndex()) {
            when (t.text) {
                "(", "{", "[" -> depth++
                ")", "}", "]" -> depth--
            }
            if (depth != 0 || t.text !in setOf("=", "~", "<", ">")) continue
            val next = tokens.getOrNull(i + 1)
            val twoChar = next != null && next.text == "=" && next.start == t.end
            val op = when (t.text) {
                "=" -> if (twoChar) Op.Eq else return null
                "~" -> if (twoChar) Op.Ne else return null
                "<" -> if (twoChar) Op.Le else Op.Lt
                else -> if (twoChar) Op.Ge else Op.Gt
            }
            val left = c.substring(0, t.start).trim(); val right = c.substring(if (twoChar) next!!.end else t.end).trim()
            if (left.isEmpty() || right.isEmpty()) return null
            return if (op == Op.Ne && right == "nil") Clause(left, Op.Exists) else Clause(left, op, right)
        }
        return null
    }

    // ------------------------------------------------------------ Operands

    enum class Kind(val label: String) { Text("Text"), Template("Text with values"), Number("Number"), Bool("True/false"), Variable("Variable"), Event("Trigger detail"), Shared("Shared value"), App("App"),
        Math("Calculation"), Function("Function"), Random("Random"), Expression("Lua expression") }

    fun kind(src: String): Kind {
        val s = src.trim()
        return when {
            LuaSyntax.unquote(s) != null -> Kind.Text
            Expressions.isTemplate(s) -> Kind.Template
            s.matches(Regex("-?\\d+(\\.\\d+)?")) -> Kind.Number
            s == "true" || s == "false" -> Kind.Bool
            s.matches(Regex("event\\.[A-Za-z_]\\w*")) -> Kind.Event
            s.matches(Regex("data\\.get\\(data\\.keys\\.[A-Za-z_]\\w*\\)")) -> Kind.Shared
            s.matches(Regex("apps\\.[A-Za-z_]\\w*")) -> Kind.App
            s.matches(Regex("[A-Za-z_]\\w*")) && s !in LuaKeywords -> Kind.Variable
            Expressions.parseCall(s, Expressions.RandomKinds.map { it.name }) != null -> Kind.Random
            Expressions.parseCall(s, Expressions.Functions.map { it.name }) != null -> Kind.Function
            Expressions.parseBinary(s) != null -> Kind.Math
            else -> Kind.Expression
        }
    }

    /** Short human wording for an operand, used in block titles. */
    fun describe(src: String): String {
        val s = src.trim()
        return when (kind(s)) {
            Kind.Text -> "“" + LuaSyntax.unquote(s)!!.take(40) + "”"
            Kind.Template -> "“" + Expressions.templateText(s).take(40) + "”"
            Kind.Math -> Expressions.parseBinary(s)!!.let { b -> "${describe(b.left)} ${Expressions.Operators.first { it.first == b.op }.second} ${describe(b.right)}" }
            Kind.Random -> Expressions.parseCall(s, Expressions.RandomKinds.map { it.name })!!.let { c -> "random " + if (c.fn == "random.choice") "item of ${describe(c.args.firstOrNull() ?: "")}" else if (c.fn == "random.chance") "chance ${c.args.firstOrNull()}" else c.args.joinToString("–") }
            Kind.Function -> Expressions.parseCall(s, Expressions.Functions.map { it.name })!!.let { c -> Expressions.Functions.first { it.name == c.fn }.label.lowercase() + " of " + c.args.joinToString(", ") { describe(it) } }
            Kind.Event -> "trigger " + s.removePrefix("event.").replace(Regex("([a-z])([A-Z])"), "$1 $2").lowercase()
            Kind.Shared -> s.removePrefix("data.get(data.keys.").removeSuffix(")")
            Kind.App -> s.removePrefix("apps.")
            else -> when (s) {
                "device.battery().percent" -> "battery %"
                "device.connectivity()" -> "network type"
                // Registered symbolic values such as tts.Engine.Audio8 read as their last segment.
                else -> if (s.matches(Regex("[a-z]\\w*(\\.[A-Za-z_]\\w*){2,}"))) s.substringAfterLast('.').replace(Regex("([a-z])([A-Z])"), "$1 $2") else s.take(48)
            }
        }
    }
    fun describe(c: Condition): String = c.clauses.joinToString(if (c.any) " or " else " and ") { cl ->
        if (cl.op.unary) "${describe(cl.left)} ${cl.op.label}" else "${describe(cl.left)} ${cl.op.label} ${describe(cl.right)}"
    }

    val LuaKeywords = setOf("and", "break", "do", "else", "elseif", "end", "false", "for", "function", "goto", "if", "in", "local", "nil", "not", "or", "repeat", "return", "then", "true", "until", "while")
}

/** Recognised loop headers. Anything else stays an editable raw header. */
object Loops {
    sealed interface Loop
    data class Repeat(val variable: String, val count: String) : Loop
    data class ForEach(val index: String, val item: String, val list: String) : Loop
    data class While(val condition: String) : Loop

    fun parse(header: String): Loop? {
        val h = header.trim()
        Regex("^for\\s+([A-Za-z_]\\w*)\\s*=\\s*1\\s*,\\s*(.+?)\\s+do$").matchEntire(h)?.let { return Repeat(it.groupValues[1], it.groupValues[2]) }
        Regex("^for\\s+([A-Za-z_]\\w*)\\s*,\\s*([A-Za-z_]\\w*)\\s+in\\s+ipairs\\((.+)\\)\\s+do$").matchEntire(h)?.let { return ForEach(it.groupValues[1], it.groupValues[2], it.groupValues[3]) }
        Regex("^while\\b\\s*(.*?)\\s*\\bdo$").matchEntire(h)?.let { return While(it.groupValues[1]) }
        return null
    }
    fun render(l: Loop): String = when (l) {
        is Repeat -> "for ${l.variable} = 1, ${l.count} do\n"
        is ForEach -> "for ${l.index}, ${l.item} in ipairs(${l.list}) do\n"
        is While -> "while ${l.condition} do\n"
    }
}

/** `local name = value` and `name = name + n` statements shown as variable blocks. */
object Variables {
    data class Assignment(val name: String, val value: String, val local: Boolean)
    data class Change(val name: String, val amount: String)
    fun parseAssignment(code: String): Assignment? =
        Regex("^\\s*(local\\s+)?([A-Za-z_]\\w*)\\s*=\\s*([\\s\\S]+?)\\s*$").matchEntire(code)?.let { m ->
            Assignment(m.groupValues[2], m.groupValues[3], m.groupValues[1].isNotBlank()).takeIf { it.name !in Conditions.LuaKeywords && !m.groupValues[3].startsWith("=") }
        }
    fun parseChange(code: String): Change? = Regex("^\\s*([A-Za-z_]\\w*)\\s*=\\s*\\(?\\s*\\1\\s*(or\\s*0\\s*\\))?\\s*\\+\\s*(.+?)\\s*$").matchEntire(code)?.let { Change(it.groupValues[1], it.groupValues[3]) }
    fun renderChange(c: Change) = "${c.name} = (${c.name} or 0) + ${c.amount}\n"
    fun renderAssignment(a: Assignment) = "${if (a.local) "local " else ""}${a.name} = ${a.value}\n"
    /** Names declared anywhere in the source, offered as variable suggestions. */
    fun declared(source: String): List<String> = listOf(
        Regex("(?m)(?:^|[^\\w.])local\\s+([A-Za-z_]\\w*)"), Regex("for\\s+([A-Za-z_]\\w*)\\s*="), Regex("for\\s+[A-Za-z_]\\w*\\s*,\\s*([A-Za-z_]\\w*)\\s+in")
    ).flatMap { r -> r.findAll(source).map { it.range.first to it.groupValues[1] } }.sortedBy { it.first }.map { it.second }.filter { it != "_" && it != "function" }.distinct()
}

/** Calculations, functions, random values and text templates used by block value fields. */
object Expressions {
    val Operators = listOf("+" to "plus", "-" to "minus", "*" to "times", "/" to "divided by", "//" to "whole-divided by", "%" to "remainder after dividing by", "^" to "to the power of",
        ".." to "joined with", "&" to "bitwise AND", "|" to "bitwise OR", "~" to "bitwise XOR", "<<" to "shifted left by", ">>" to "shifted right by")
    data class Binary(val left: String, val op: String, val right: String)
    private val opChars = "+-*/%^&|~<>."

    /** `a op b` with exactly one top-level operator (unary minus and decimals are fine). Null for anything more complex. */
    fun parseBinary(src: String): Binary? {
        val s = src.trim()
        val tokens = LuaSyntax.tokens(s); var depth = 0; var found: Binary? = null; var i = 0
        var prevOperand = false
        while (i < tokens.size) {
            val t = tokens[i]; val next = tokens.getOrNull(i + 1)
            when (t.text) { "(", "{", "[" -> { depth++; prevOperand = false; i++; continue }; ")", "}", "]" -> { depth--; prevOperand = true; i++; continue } }
            if (depth > 0) { i++; continue }
            if (t.text in setOf("and", "or", "not", "=", "\n", ",", ";")) return null
            if (t.text.length == 1 && t.text[0] in opChars) {
                var op = t.text; var end = t.end
                if (next != null && next.start == end && (op + next.text) in setOf("//", "<<", ">>", "..", "==", "<=", ">=", "~=")) { op += next.text; end = next.end; i++ }
                if (op == ".") { prevOperand = false; i++; continue }                 // field access or a decimal point
                if (op in setOf("<", ">", "==", "<=", ">=", "~=")) return null          // comparisons belong to conditions
                if (!prevOperand) { if (op == "-") { i++; continue } else return null } // unary minus
                if (found != null) return null                                          // more than one operator: keep it as Lua
                val left = s.substring(0, t.start).trim(); val right = s.substring(end).trim()
                if (right.isEmpty()) return null
                found = Binary(left, op, right); prevOperand = false; i++; continue
            }
            prevOperand = true; i++
        }
        return found
    }
    fun renderBinary(b: Binary) = "${b.left} ${b.op} ${b.right}"
    private fun balanced(s: String): Boolean { var d = 0; for (t in LuaSyntax.tokens(s)) { when (t.text) { "(" -> d++; ")" -> { d--; if (d < 0) return false } } }; return d == 0 }

    data class Fn(val name: String, val label: String, val args: List<String>)
    val Functions = listOf(
        Fn("math.round", "Round", listOf("number")), Fn("math.floor", "Round down", listOf("number")), Fn("math.ceil", "Round up", listOf("number")),
        Fn("math.abs", "Absolute value", listOf("number")), Fn("math.sqrt", "Square root", listOf("number")), Fn("math.max", "Larger of", listOf("a", "b")), Fn("math.min", "Smaller of", listOf("a", "b")),
        Fn("math.clamp", "Keep between", listOf("number", "min", "max")), Fn("tonumber", "Text to number", listOf("text")), Fn("tostring", "To text", listOf("value")),
        Fn("string.upper", "UPPERCASE", listOf("text")), Fn("string.lower", "lowercase", listOf("text")), Fn("string.trim", "Trim spaces", listOf("text")), Fn("string.len", "Length of text", listOf("text")),
        Fn("string.sub", "Part of text", listOf("text", "from", "to")), Fn("string.replace", "Replace in text", listOf("text", "find", "with")), Fn("string.contains", "Text contains", listOf("text", "part")),
        Fn("string.split", "Split text into a list", listOf("text", "separator")), Fn("string.join", "Join a list into text", listOf("list", "separator")), Fn("string.rep", "Repeat text", listOf("text", "times")),
        Fn("table.find", "Position in list", listOf("list", "value")), Fn("table.count", "Count items", listOf("table")), Fn("bit32.band", "Bitwise AND", listOf("a", "b")), Fn("bit32.bor", "Bitwise OR", listOf("a", "b")), Fn("bit32.bxor", "Bitwise XOR", listOf("a", "b")),
    )
    data class Call(val fn: String, val args: List<String>)
    fun parseCall(src: String, names: Collection<String>): Call? {
        val m = Regex("^([A-Za-z_][\\w.]*)\\s*\\(([\\s\\S]*)\\)$").matchEntire(src.trim()) ?: return null
        if (m.groupValues[1] !in names || !balanced("(" + m.groupValues[2] + ")")) return null
        return Call(m.groupValues[1], LuaSyntax.split(m.groupValues[2]))
    }
    fun renderCall(c: Call) = "${c.fn}(${c.args.joinToString(", ")})"
    val RandomKinds = listOf(Fn("random.int", "Whole number between", listOf("min", "max")), Fn("random.number", "Decimal between", listOf("min", "max")),
        Fn("random.choice", "Random item from", listOf("list")), Fn("random.chance", "True with chance (0–1)", listOf("chance")))

    /** `text {value}` templates: the visible text and back. */
    fun isTemplate(src: String) = src.trim().let { it.length >= 2 && it.startsWith("`") && it.endsWith("`") && LuaSyntax.tokens(it).size == 1 }
    fun templateText(src: String) = src.trim().removeSurrounding("`")
    fun template(text: String) = "`" + text.replace("`", "\\`") + "`"
}
