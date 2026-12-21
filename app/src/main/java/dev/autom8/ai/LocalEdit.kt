package dev.autom8.ai

import dev.autom8.core.Diagnostics
import dev.autom8.core.Registry
import dev.autom8.data.Json

/**
 * Changing and fixing automations with small on-device models, the same way [LocalComposer] builds them:
 *  - Changing: the script is read back into a plan (trigger, settings, conditions, steps). Times and days in the
 *    request are read without a model; the model gets the plan and the change and answers with the whole new plan,
 *    held to the listed functions by a grammar; code writes the script again. Scripts that aren't a plain list of
 *    steps are only changed where that can be done without a model (when it starts, a step added at the end).
 *  - Fixing: common causes are recognised and wrong names corrected without a model; the model is only asked for a
 *    plain explanation, and sees just the error and the lines around it.
 */
object LocalEdit {
    // ---------------- reading a script back into a plan ----------------

    data class Parsed(val header: List<String>, val conditions: List<LocalComposer.Condition>, val steps: List<LocalComposer.Step>)

    private class Bad : Exception()

    /** A small reader for the Lua values the composer writes: text, templates, numbers, booleans, names, tables. */
    private class Reader(val s: String) {
        var i = 0
        fun ws() { while (i < s.length && s[i].isWhitespace()) i++ }
        fun peek(): Char { ws(); return if (i < s.length) s[i] else '\u0000' }
        fun eat(c: Char): Boolean { if (peek() == c) { i++; return true }; return false }
        fun need(c: Char) { if (!eat(c)) throw Bad() }
        fun done() = peek() == '\u0000'
        fun name(): String? {
            ws(); val m = Regex("[A-Za-z_]\\w*(?:\\.[A-Za-z_]\\w*)*").matchAt(s, i) ?: return null
            i = m.range.last + 1; return m.value
        }
        fun string(q: Char): String {
            i++; val b = StringBuilder()
            while (i < s.length && s[i] != q) {
                if (s[i] == '\\' && i + 1 < s.length) { i++; b.append(when (val c = s[i]) { 'n' -> '\n'; 't' -> '\t'; 'r' -> '\r'; else -> c }) } else b.append(s[i])
                i++
            }
            if (i >= s.length) throw Bad(); i++
            return b.toString()
        }
        fun value(): Any? {
            when (val c = peek()) {
                '"', '\'' -> return string(c)
                // A template: its {event.x} parts stay as they are.
                '`' -> return string('`')
                '{' -> return table()
            }
            Regex("-?\\d+(?:\\.\\d+)?").matchAt(s, i)?.let { m -> i = m.range.last + 1; return m.value.toLongOrNull() ?: m.value.toDouble() }
            val n = name() ?: throw Bad()
            return when {
                n == "true" -> true; n == "false" -> false; n == "nil" -> null
                n.startsWith("event.") && n.count { it == '.' } == 1 -> "{$n}"
                n == "apps.resolve" -> { need('('); val q = peek(); if (q != '"' && q != '\'') throw Bad(); val app = string(q); need(')'); need('.'); if (name() != "app") throw Bad(); app }
                else -> n
            }
        }
        fun table(): Any {
            need('{')
            val map = LinkedHashMap<String, Any?>(); val list = ArrayList<Any?>()
            while (!eat('}')) {
                val save = i
                val key = name()?.takeIf { peek() == '=' && s.getOrNull(i + 1) != '=' }
                    ?: run { i = save; if (peek() == '[') { i++; val q = peek(); if (q != '"' && q != '\'') throw Bad(); string(q).also { need(']'); if (peek() != '=') throw Bad() } } else null }
                if (key != null) { need('='); map[key] = value() } else { i = save; list += value() }
                if (!eat(',') && !eat(';')) { need('}'); break }
            }
            if (map.isNotEmpty() && list.isNotEmpty()) throw Bad()
            return if (list.isNotEmpty()) list else map
        }
    }

    private fun step(registry: Registry, line: String): LocalComposer.Step {
        val r = Reader(line)
        val call = r.name() ?: throw Bad()
        r.need('(')
        if (call == "wait") { val v = r.value() as? Number ?: throw Bad(); r.need(')'); if (!r.done()) throw Bad(); return LocalComposer.Step("wait", mapOf("seconds" to v)) }
        val cap = registry.capabilities().firstOrNull { it.path == call } ?: throw Bad()
        val args = LinkedHashMap<String, Any?>()
        if (!r.eat(')')) {
            if (cap.positional) {
                var k = 0
                while (true) { val p = cap.parameters.getOrNull(k++) ?: throw Bad(); val v = r.value(); if (v != null) args[p.name] = v; if (!r.eat(',')) break }
                r.need(')')
            } else {
                val t = r.value() as? Map<*, *> ?: throw Bad(); r.need(')')
                t.forEach { (k, v) -> if (cap.parameters.none { it.name == k }) throw Bad(); args[k.toString()] = v }
            }
        }
        if (!r.done()) throw Bad()
        return LocalComposer.Step(call, args)
    }

    private fun condition(test: String): LocalComposer.Condition {
        val t = test.trim().removeSurrounding("(", ")").takeIf { it.count { c -> c == '(' } == it.count { c -> c == ')' } } ?: test.trim()
        fun v(x: String): Any? = Reader(x).let { r -> r.value().also { if (!r.done()) throw Bad() } }.let { if (it is String && it.startsWith("{event.")) throw Bad() else it }
        Regex("^tostring\\(event\\.(\\w+) or \"\"\\):lower\\(\\):find\\((\"(?:[^\"\\\\]|\\\\.)*\"), 1, true\\)$").find(t)?.let { return LocalComposer.Condition(it.groupValues[1], "contains", v(it.groupValues[2])) }
        Regex("^\\(?event\\.(\\w+)(?: or 0\\))? *(==|~=|<=|>=|<|>) *(.+)$").find(t)?.let { m ->
            val op = when (m.groupValues[2]) { "==" -> "="; "~=" -> "!="; else -> m.groupValues[2] }
            val value = v(m.groupValues[3])
            // <= and >= become < and > on the next whole number, the only comparisons a plan has.
            return when (op) {
                "<=" -> LocalComposer.Condition(m.groupValues[1], "<", (value as? Number ?: throw Bad()).toDouble().let { if (it % 1.0 == 0.0) it.toLong() + 1 else it })
                ">=" -> LocalComposer.Condition(m.groupValues[1], ">", (value as? Number ?: throw Bad()).toDouble().let { if (it % 1.0 == 0.0) it.toLong() - 1 else it })
                else -> LocalComposer.Condition(m.groupValues[1], op, value)
            }
        }
        Regex("^event\\.(\\w+)$").find(t)?.let { return LocalComposer.Condition(it.groupValues[1], "=", true) }
        Regex("^not event\\.(\\w+)$").find(t)?.let { return LocalComposer.Condition(it.groupValues[1], "=", false) }
        throw Bad()
    }

    /**
     * The script as a plan, when it is one: comments at the top, then steps, optionally all inside one `if … then`
     * on the event's details. Anything else (loops, variables, functions, else branches) gives null.
     */
    fun parse(registry: Registry, source: String): Parsed? = try {
        val lines = source.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val header = lines.takeWhile { it.startsWith("--") }
        var body = lines.drop(header.size)
        if (body.any { it.startsWith("--") }) throw Bad()
        var conditions = emptyList<LocalComposer.Condition>()
        if (body.firstOrNull()?.startsWith("if ") == true) {
            val first = body.first()
            if (!first.endsWith(" then") || body.last() != "end" || body.count { it.startsWith("if ") || it == "end" || it.startsWith("else") } != 2) throw Bad()
            conditions = first.removePrefix("if ").removeSuffix(" then").split(" and ").map { condition(it) }
            body = body.subList(1, body.size - 1)
        }
        if (body.isEmpty()) throw Bad()
        Parsed(header, conditions, body.map { step(registry, it) })
    } catch (_: Bad) { null } catch (_: RuntimeException) { null }

    // ---------------- changing ----------------

    data class Change(val trigger: String, val options: Map<String, Any?>, val source: String, val name: String, val changed: String)

    /** Words that say a request is about when it runs. */
    private val WHEN = Regex("\\b(when|whenever|every|instead|at \\d|start|starts|run it|runs|trigger|o'?clock|morning|evening|night|daily|weekdays?|weekends?|mondays?|tuesdays?|wednesdays?|thursdays?|fridays?|saturdays?|sundays?|sunrise|sunset|noon|midnight|hourly)\\b|\\d\\s*(am|pm)\\b", RegexOption.IGNORE_CASE)
    private val RENAME = Regex("\\b(rename|call it|name it)\\b", RegexOption.IGNORE_CASE)
    private val ADDING = Regex("^\\s*(also|and|then|add|plus)\\b|\\b(as well|too)\\s*\\.?\\s*$|\\bafterwards?\\b", RegexOption.IGNORE_CASE)

    const val CHANGE = """You change an automation for an Android phone. You get it as JSON and a change to make. Reply with the whole changed automation as JSON only, in the same shape:
{"trigger": "...", "options": {...}, "only_if": [...], "steps": [{"do": "...", "with": {...}}], "name": "..."}
- Change only what is asked. Keep every other step, value and setting exactly as it is.
- Adding something: put it where it belongs in the order of steps. Removing something: leave out only that step.
- Use only the triggers and actions listed, with their exact argument names."""

    /** When it starts, as the request says (times, intervals, days), without a model; null when the request doesn't say. */
    private fun whenPart(request: String, trigger: String, options: Map<String, Any?>): LocalComposer.Detected? {
        val d = LocalComposer.detect(request)?.takeIf { it.trigger == trigger || WHEN.containsMatchIn(request) }
        val before = (options["days"] as? List<*>)?.mapNotNull { (it as? Number)?.toInt() }.orEmpty()
        val days = LocalComposer.days(request, before)
        return when {
            d != null && d.trigger == trigger -> d.copy(options = options + d.options + (if (days != null && trigger == "time.daily") mapOf("days" to days) else emptyMap()))
            d != null -> d
            days != null && trigger == "time.daily" -> LocalComposer.Detected(trigger, options + ("days" to days))
            else -> null
        }.let { r -> r?.copy(options = r.options.filterValues { v -> !(v is List<*> && v.isEmpty()) }) }
    }

    private fun planJson(trigger: String, options: Map<String, Any?>, p: Parsed, name: String): String {
        val steps = p.steps.map { mapOf("do" to it.call, "with" to it.args) }
        val conds = p.conditions.map { mapOf("field" to it.field, "is" to it.op, "value" to it.value) }
        val keys = LocalComposer.TRIGGERS[trigger]?.options.orEmpty().map { it.first }.toSet()
        return "{\"trigger\": " + Json.encode(trigger) + ", \"options\": " + Json.encode(options.filterKeys { it in keys }) + ", \"only_if\": " + Json.encode(conds) + ", \"steps\": " + Json.encode(steps) + ", \"name\": " + Json.encode(name) + "}"
    }

    private val LABELS = mapOf("wait" to "the pause", "tts.speak" to "what it says", "device.flashlight" to "the torch", "device.flash" to "the torch flash", "device.vibrate" to "the vibration",
        "audio.setRinger" to "the sound mode", "audio.setVolume" to "the volume", "device.doNotDisturb" to "Do Not Disturb", "notifications.post" to "the notification", "apps.launch" to "opening an app",
        "apps.openLink" to "opening a link", "media.play" to "playing music", "media.pause" to "pausing music", "media.toggle" to "play/pause", "media.next" to "skipping the track", "messages.sendTo" to "the message it sends",
        "messages.reply" to "the reply", "notifications.reply" to "the reply", "sms.sendTo" to "the text it sends", "phone.call" to "the call", "alarms.set" to "the alarm", "alarms.timer" to "the timer",
        "device.toast" to "the pop-up", "system.set" to "the setting", "clipboard.set" to "copying", "http.request" to "the web request", "log.info" to "the log line", "calendar.add" to "the calendar event")
    /** A step's function in plain words. */
    fun label(call: String) = LABELS[call] ?: call.substringAfterLast('.').replace(Regex("([a-z])([A-Z])"), "$1 $2").lowercase()

    /** "don't …", "remove …", "stop …": which step it means (the one its words fit best), or null when that isn't clear. */
    private fun removal(request: String, steps: List<LocalComposer.Step>): LocalComposer.Step? {
        if (!REMOVE.containsMatchIn(request)) return null
        val asked = LocalComposer.words(request).toSet()
        val scored = steps.distinctBy { it.call }.map { s -> s to LocalComposer.words(s.call.replace('.', ' ').replace(Regex("([a-z])([A-Z])"), "$1 $2") + " " + LocalComposer.ACTION_WORDS[s.call].orEmpty() + " " + label(s.call) + (if (s.call == "wait") " wait pause" else "")).toSet().count { it in asked } }
        val top = scored.maxOfOrNull { it.second } ?: return null
        return scored.filter { it.second == top }.singleOrNull()?.takeIf { top > 0 }?.first
    }
    private val REMOVE = Regex("^\\s*(don'?t|do not|no longer|stop|remove|delete|take out|drop|get rid of|without|skip)\\b|\\b(anymore|any more)\\b", RegexOption.IGNORE_CASE)
    /** Only steps to add, nothing to change: "also …", "and then …", "… too". */
    private val ONLY_ADDING = Regex("^\\s*(also|and also|and then|then|add|plus)\\b", RegexOption.IGNORE_CASE)

    /** What changed between two plans, in one plain sentence. */
    private fun describe(before: Parsed, trigger0: String, options0: Map<String, Any?>, after: LocalComposer.Plan, registry: Registry): String {
        fun label(s: LocalComposer.Step) = label(s.call)
        // Compared as written (30 and 30.0 are the same step).
        fun line(s: LocalComposer.Step) = LocalComposer.render(registry, emptyList(), listOf(s))
        val old = before.steps.toMutableList(); val added = ArrayList<LocalComposer.Step>()
        after.steps.forEach { s -> old.firstOrNull { line(it) == line(s) }?.let { old.remove(it) } ?: added.add(s) }
        val removed = old.filter { o -> added.none { it.call == o.call } }
        val edited = added.filter { a -> old.any { it.call == a.call } }
        val parts = ArrayList<String>()
        if (after.trigger != trigger0) parts += "it now starts ${LocalComposer.TRIGGERS[after.trigger]?.about ?: after.trigger}"
        else if (after.options != options0) parts += "changed when it starts"
        if (after.conditions != before.conditions) parts += if (after.conditions.isEmpty()) "it no longer checks a condition first" else "changed what it checks first"
        (added - edited.toSet()).forEach { parts += "added: ${label(it)}" }
        edited.distinctBy { it.call }.forEach { parts += "changed: ${label(it)}" }
        removed.forEach { parts += "removed: ${label(it)}" }
        if (parts.isEmpty()) return "Nothing needed changing."
        return parts.joinToString("; ").replaceFirstChar { it.uppercase() } + "."
    }

    /**
     * The changed automation, or null when this script can't be changed on the device (it isn't a plain list of steps
     * and the change isn't one code can make by itself).
     */
    fun change(registry: Registry, source: String, trigger: String, options: Map<String, Any?>, name: String, request: String, model: LocalComposer.Model, grammar: Boolean,
               places: List<String> = emptyList(), gestures: List<String> = emptyList(), progress: (String) -> Unit = {}): Change? {
        val parsed = parse(registry, source)
        val sure = whenPart(request, trigger, options)
        progress("Reading the automation")
        if (parsed == null) return changeAnyScript(registry, source, trigger, options, name, request, sure, model, grammar, places, gestures, progress)
        // Only about when it runs: no model needed.
        val base = LocalComposer.shortlist(registry, request)
        val onlyWhen = sure != null && !ADDING.containsMatchIn(request) && !ACTIONS.containsMatchIn(request.replace(WHEN, " "))
        if (onlyWhen && sure != null) {
            val plan = LocalComposer.Plan(name, sure.trigger, sure.options, if (sure.trigger == trigger) parsed.conditions else sure.conditions, parsed.steps, "", "")
            return finish(registry, parsed, trigger, options, plan, name)
        }
        // Taking a step out, or adding steps: the model only plans what's new, so the rest can't change.
        if (!ADDING.containsMatchIn(request)) removal(request, parsed.steps)?.let { gone ->
            val left = parsed.steps.filter { it.call != gone.call }
            check(left.isNotEmpty()) { "That would leave it with nothing to do. Switch it off or delete it instead." }
            val plan = LocalComposer.Plan(name, sure?.trigger ?: trigger, sure?.options ?: options, parsed.conditions, left, "", "")
            return finish(registry, parsed, trigger, options, plan, name)
        }
        if (ONLY_ADDING.containsMatchIn(request) && !Regex("\\b(instead|rather|replace|change|remove)\\b", RegexOption.IGNORE_CASE).containsMatchIn(request)) {
            progress("Working out the new steps")
            val what = request.replace(ONLY_ADDING, " ").let { if (sure != null) it.replace(WHEN, " ") else it }.trim()
            val t = sure?.trigger ?: trigger
            val added = LocalComposer.compose(registry, what.ifBlank { request }, model, grammar, places, gestures, trigger = t).steps.filter { a -> parsed.steps.none { LocalComposer.render(registry, emptyList(), listOf(it)) == LocalComposer.render(registry, emptyList(), listOf(a)) } }
            check(added.isNotEmpty()) { "The on-device model couldn't work out what to add. Try naming the action, like “also turn the torch on”." }
            val first = Regex("\\b(before|first|at the start)\\b", RegexOption.IGNORE_CASE).containsMatchIn(request)
            val plan = LocalComposer.Plan(name, t, sure?.options ?: options, parsed.conditions, if (first) added + parsed.steps else parsed.steps + added, "", "")
            progress("Writing the script")
            return finish(registry, parsed, trigger, options, plan, name)
        }
        val existing = parsed.steps.filter { it.call != "wait" }.mapNotNull { s -> registry.capabilities().firstOrNull { it.path == s.call } }.distinct()
        val actions = (existing + base.actions.filter { it !in existing }).take(maxOf(8, existing.size + 3))
        val used = parsed.steps.groupBy { it.call }.mapValues { (_, v) -> v.flatMap { it.args.keys }.toSet() }
        val apps = (base.apps + parsed.steps.flatMap { it.args.values }.mapNotNull { v -> (v as? String)?.takeIf { it.startsWith("apps.") } }).distinct()
        val triggers = if (sure != null) listOf(sure.trigger) else (listOf(trigger) + if (WHEN.containsMatchIn(request)) base.triggers.filter { it != "manual" }.take(3) else emptyList()).distinct()
        val known = Json.encode(options) + " " + parsed.steps.joinToString(" ") { Json.encode(it.args) }
        val list = base.copy(triggers = triggers, actions = actions, sure = sure, apps = apps, used = used, known = known, wait = parsed.steps.any { it.call == "wait" }, maxSteps = (parsed.steps.size + 4).coerceIn(8, 16))
        val prompt = LocalComposer.prompt(registry, request, list, places, gestures).substringBeforeLast("\nRequest: ")
        val user = prompt + "\n\nNow:\n" + planJson(trigger, options, parsed, name) + "\n\nChange: " + request.trim()
        val messages = listOf(mapOf("role" to "system", "content" to CHANGE), mapOf("role" to "user", "content" to user))
        val rules = if (grammar) LocalComposer.grammar(registry, list, places, gestures) else null
        progress("Working out the change")
        var last: Exception? = null
        repeat(2) {
            try {
                var plan = LocalComposer.read(registry, model.ask(messages, rules, 160 + 60 * list.maxSteps), list)
                // Settings the model left out stay as they were; the request's own times and days win.
                if (plan.trigger == trigger && sure == null) plan = plan.copy(options = options + plan.options)
                progress("Writing the script")
                return finish(registry, parsed, trigger, options, plan, if (RENAME.containsMatchIn(request)) plan.name else name)
            } catch (e: Exception) { if (e is java.util.concurrent.CancellationException) throw e; last = e }
        }
        throw last ?: IllegalStateException("The on-device model couldn't change it")
    }

    /** Verbs that ask for something to be done, not for when. */
    private val ACTIONS = Regex("\\b(say|speak|announce|open|launch|play|pause|vibrate|torch|flashlight|notify|notification|remind|text|message|send|reply|timer|alarm|volume|ringer|silent|mute|brightness|copy|call|remove|delete|stop|don'?t|instead of)\\b", RegexOption.IGNORE_CASE)

    private fun finish(registry: Registry, parsed: Parsed, trigger: String, options: Map<String, Any?>, plan: LocalComposer.Plan, name: String): Change {
        val body = LocalComposer.render(registry, plan.conditions, plan.steps)
        val source = (if (parsed.header.isEmpty()) "" else parsed.header.joinToString("\n") + "\n") + body
        return Change(plan.trigger, plan.options, source, name.ifBlank { plan.name }, describe(parsed, trigger, options, plan, registry))
    }

    /** A script that isn't a plain list of steps: only when it starts, or steps added at the end. */
    private fun changeAnyScript(registry: Registry, source: String, trigger: String, options: Map<String, Any?>, name: String, request: String, sure: LocalComposer.Detected?,
                                model: LocalComposer.Model, grammar: Boolean, places: List<String>, gestures: List<String>, progress: (String) -> Unit): Change? {
        val adding = ADDING.containsMatchIn(request)
        if (!adding && sure == null) return null
        var newSource = source
        val said = ArrayList<String>()
        if (adding) {
            progress("Working out the new steps")
            val what = request.replace(WHEN, " ").replace(ADDING, " ").trim()
            val plan = LocalComposer.compose(registry, what.ifBlank { request }, model, grammar, places, gestures)
            val lines = LocalComposer.render(registry, plan.conditions.takeIf { plan.trigger == trigger }.orEmpty(), plan.steps)
            newSource = source.trimEnd() + "\n" + lines
            said += "added at the end: " + plan.steps.joinToString { it.call }
        }
        if (sure != null && (sure.trigger != trigger || sure.options != options)) said += if (sure.trigger != trigger) "it now starts ${LocalComposer.TRIGGERS[sure.trigger]?.about ?: sure.trigger}" else "changed when it starts"
        if (said.isEmpty()) return null
        return Change(sure?.trigger ?: trigger, sure?.options ?: options, newSource, name, said.joinToString("; ").replaceFirstChar { it.uppercase() } + ".")
    }

    // ---------------- fixing ----------------

    data class Fix(val why: String, val changed: String, val source: String?)

    /** Plain words for the errors scripts usually hit; null when it isn't one of them. */
    fun known(error: String, source: String): Fix? {
        val e = error.lineSequence().firstOrNull().orEmpty()
        val line = Regex(":(\\d+):").find(e)?.groupValues?.get(1)?.toIntOrNull()
        val code = line?.let { source.lines().getOrNull(it - 1)?.trim() }?.takeIf { it.isNotEmpty() }
        val at = if (line != null) "Line $line" + (code?.let { " (${it.take(60)})" } ?: "") else "A step"
        fun f(why: String, todo: String) = Fix(why, todo, null)
        return when {
            e.contains("Permission required:") -> f("It isn't allowed to use “${e.substringAfter("Permission required:").trim().substringBefore('.').substringBefore(" (")}” yet.", "Open the automation's settings and switch that access on.")
            Regex("Unable to resolve host|UnknownHost|timed? ?out|Failed to connect|No address associated|Network is unreachable|SocketTimeout", RegexOption.IGNORE_CASE).containsMatchIn(e) -> f("It couldn't reach the internet, or the server didn't answer.", "Check the phone is online and try again. If it keeps happening, the website or service may be down.")
            e.contains("No app called") -> f("It asks for an app that isn't on this phone: ${e.substringAfter("No app called").substringBefore('.').trim()}.", "Install that app, or change the step to one that is installed.")
            e.contains("Execution timeout") -> f("It ran out of time before it finished.", "Give it a longer time limit in its settings, or make it do less in one run.")
            e.contains("Shizuku") -> f("$at needs Shizuku, which isn't running or allowed.", "Start Shizuku and allow Autom8 in it (Settings, Permissions, Shizuku).")
            e.contains("Accessibility") || e.contains("UI automation") -> f("$at needs Autom8's UI automation, which is off.", "Switch it on in Settings, Permissions, Accessibility.")
            e.contains("Notification access") -> f("$at needs notification access.", "Switch it on in Settings, Permissions.")
            Regex("attempt to index a nil value \\(field '(\\w+)'\\)").find(e) != null -> Regex("attempt to index a nil value \\(field '(\\w+)'\\)").find(e)!!.groupValues[1].let { fld -> f("$at reads $fld, which was empty this time.", "Check that $fld exists before using it, for example: if $fld then … end.") }
            Regex("attempt to (concatenate|perform arithmetic on|compare)").containsMatchIn(e) && e.contains("nil") -> {
                val what = Regex("\\((?:field|global|local) '(\\w+)'\\)").find(e)?.groupValues?.get(1) ?: "a value"
                f("$at uses $what, which was empty this time.", "Give it a fallback, for example (value or \"\") for text or (value or 0) for numbers.")
            }
            else -> null
        }
    }

    /** Wrong function, argument or value names in the script, matched to the real ones. Null when there's nothing to correct. */
    fun correctNames(registry: Registry, source: String): Pair<String, List<String>>? {
        val issues = Diagnostics(registry).check(source)
        if (issues.isEmpty()) return null
        val lines = source.lines().toMutableList(); val said = ArrayList<String>()
        val paths = registry.capabilities().map { it.path }
        val symbols = registry.symbols().filter { it.available }.map { it.path }
        for (line in issues.map { it.line }.distinct()) {
            val text = lines.getOrNull(line - 1) ?: continue
            var fixed = text
            // Unknown function or value names: the nearest real one, when it's close.
            Regex("\\b[a-z][A-Za-z0-9]*(?:\\.[A-Za-z_][A-Za-z0-9_]*)+").findAll(text).map { it.value }.distinct().forEach { n ->
                if (n in paths || n in symbols || n.startsWith("event.")) return@forEach
                val isCall = Regex(Regex.escape(n) + "\\s*\\(").containsMatchIn(text)
                val near = LocalComposer.closest(n, if (isCall) paths else symbols.filter { it.substringBeforeLast('.') == n.substringBeforeLast('.') }.ifEmpty { symbols })
                if (near != null && near != n) { fixed = fixed.replace(Regex("(?<![\\w.])" + Regex.escape(n) + "(?![\\w])"), near); said += "$n → $near" }
            }
            // Unknown argument names in a call's table.
            Regex("([a-z][\\w.]*)\\s*\\(\\s*\\{([^}]*)\\}").find(fixed)?.let { m ->
                val cap = registry.capabilities().firstOrNull { it.path == m.groupValues[1] } ?: return@let
                var inner = m.groupValues[2]
                Regex("(?<![\\w.])([A-Za-z_]\\w*)\\s*=(?!=)").findAll(m.groupValues[2]).map { it.groupValues[1] }.distinct().forEach { k ->
                    if (cap.parameters.any { it.name == k }) return@forEach
                    LocalComposer.closest(k, cap.parameters.map { it.name })?.let { near -> inner = inner.replace(Regex("(?<![\\w.])" + Regex.escape(k) + "(\\s*=)"), "$near$1"); said += "$k → $near" }
                }
                fixed = fixed.replaceRange(m.groups[2]!!.range, inner)
            }
            lines[line - 1] = fixed
        }
        val out = lines.joinToString("\n")
        if (said.isEmpty() || out == source || Diagnostics(registry).check(out).size >= issues.size) return null
        return out to said.distinct()
    }

    const val EXPLAIN = """An automation on an Android phone failed. Say why in one short sentence a non-programmer understands, and what to do about it in another. Reply with JSON only:
{"why": "...", "todo": "..."}"""

    /** Why a run failed: plain causes first, wrong names corrected, and only then the model with the few lines that matter. */
    fun fix(registry: Registry, source: String, error: String, model: LocalComposer.Model?, grammar: Boolean, progress: (String) -> Unit = {}): Fix {
        progress("Looking at the error")
        known(error, source)?.let { return it }
        correctNames(registry, source)?.let { (fixed, said) -> return Fix("Some names in the script aren't ones Autom8 knows: ${said.take(4).joinToString()}.", if (said.size == 1) "Corrected that name to the nearest real one." else "Corrected those names to the nearest real ones.", fixed) }
        model ?: return Fix("It stopped with: ${error.lineSequence().first().take(160)}", "", null)
        val line = Regex(":(\\d+):").find(error)?.groupValues?.get(1)?.toIntOrNull()
        val lines = source.lines()
        val around = if (line != null) (maxOf(1, line - 3)..minOf(lines.size, line + 2)).joinToString("\n") { n -> (if (n == line) "> " else "  ") + lines[n - 1].take(160) } else lines.take(8).joinToString("\n") { it.take(160) }
        val functions = Regex("\\b([a-z][A-Za-z0-9]*(?:\\.[A-Za-z_]\\w*)+)\\s*\\(").findAll(around).mapNotNull { m -> registry.capabilities().firstOrNull { it.path == m.groupValues[1] } }.distinct().take(4).toList()
        val user = "Error: " + error.lineSequence().first().take(300) + "\n\nScript" + (if (line != null) " (line $line marked)" else "") + ":\n" + around +
            (if (functions.isEmpty()) "" else "\n\nFunctions used there:\n" + functions.joinToString("\n") { "- " + LocalComposer.shape(it) + ": " + it.description.substringBefore(". ").take(100) })
        val rules = if (grammar) "root ::= \"{\" ws \"\\\"why\\\":\" ws s \",\" ws \"\\\"todo\\\":\" ws s ws \"}\"\nws ::= [ \\t\\n]{0,3}\ns ::= \"\\\"\" ( [^\"\\\\\\x7F\\x00-\\x1F] | \"\\\\\" [\"\\\\/nt] ){1,200} \"\\\"\"\n" else null
        progress("Asking the on-device model")
        val o = LocalComposer.json(model.ask(listOf(mapOf("role" to "system", "content" to EXPLAIN), mapOf("role" to "user", "content" to user)), rules, 140))
        return Fix(o.optString("why").ifBlank { "It stopped with: ${error.lineSequence().first().take(160)}" }, o.optString("todo"), null)
    }
}
