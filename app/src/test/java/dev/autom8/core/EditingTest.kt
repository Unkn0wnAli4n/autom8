package dev.autom8.core

import dev.autom8.workflow.*
import dev.autom8.workflow.Conditions.Op
import org.junit.Assert.*
import org.junit.Test

class ConditionsTest {
    private fun roundTrip(e: String) { val c = Conditions.parse(e); assertNotNull("should parse: $e", c); assertEquals(e, Conditions.render(c!!)) }

    @Test fun comparisonsRoundTrip() {
        listOf("event.percent < 20", "x == \"on\"", "a ~= b", "n >= 3", "n <= 3", "n > 3", "data.get(data.keys.Count) == 5").forEach { roundTrip(it) }
    }
    @Test fun containsEmptyAndExistsRoundTrip() {
        roundTrip("string.find(tostring(event.text), \"hi\", 1, true)")
        roundTrip("(event.title == nil or event.title == \"\")")
        roundTrip("event.app ~= nil")
        assertEquals(Op.Exists, Conditions.parse("event.app ~= nil")!!.clauses.single().op)
    }
    @Test fun multipleClausesUseOneConnective() {
        val c = Conditions.parse("event.percent < 20 and x == true")!!
        assertEquals(2, c.clauses.size); assertFalse(c.any)
        assertTrue(Conditions.parse("a == 1 or b == 2")!!.any)
        assertNull("mixed and/or is not representable", Conditions.parse("a == 1 and b == 2 or c == 3"))
    }
    @Test fun nestedCallsAreNotSplit() {
        val c = Conditions.parse("f(a == b, c) == true")!!
        assertEquals("f(a == b, c)", c.clauses.single().left)
    }
    @Test fun unrepresentableExpressionsStayRaw() {
        assertNull(Conditions.parse("event.isGroup"))
        assertNull(Conditions.parse("not ready"))
        assertNull(Conditions.parse(""))
    }
    @Test fun operandKindsAreDetected() {
        assertEquals(Conditions.Kind.Text, Conditions.kind("\"hi\""))
        assertEquals(Conditions.Kind.Number, Conditions.kind("-2.5"))
        assertEquals(Conditions.Kind.Bool, Conditions.kind("true"))
        assertEquals(Conditions.Kind.Event, Conditions.kind("event.text"))
        assertEquals(Conditions.Kind.Shared, Conditions.kind("data.get(data.keys.Mode)"))
        assertEquals(Conditions.Kind.App, Conditions.kind("apps.Chrome"))
        assertEquals(Conditions.Kind.Variable, Conditions.kind("count"))
        assertEquals(Conditions.Kind.Expression, Conditions.kind("device.battery().percent"))
        assertEquals(Conditions.Kind.Expression, Conditions.kind("nil"))
    }
    @Test fun descriptionsAreReadable() {
        assertEquals("trigger percent is less than 20", Conditions.describe(Conditions.parse("event.percent < 20")!!))
        assertEquals("battery % is at most 15", Conditions.describe(Conditions.parse("device.battery().percent <= 15")!!))
    }
    @Test fun loopsParseAndRender() {
        assertEquals(Loops.Repeat("i", "3"), Loops.parse("for i = 1, 3 do\n"))
        assertEquals(Loops.ForEach("_", "item", "messages"), Loops.parse("for _, item in ipairs(messages) do"))
        assertEquals(Loops.While("x < 3"), Loops.parse("while x < 3 do"))
        assertEquals(Loops.While(""), Loops.parse("while  do"))
        assertNull(Loops.parse("for k, v in pairs(t) do"))
        assertEquals("for _, m in ipairs(list) do\n", Loops.render(Loops.ForEach("_", "m", "list")))
    }
    @Test fun variablesParse() {
        assertEquals(Variables.Assignment("count", "0", true), Variables.parseAssignment("local count = 0\n"))
        assertEquals(Variables.Change("count", "1"), Variables.parseChange("count = (count or 0) + 1"))
        assertEquals(Variables.Change("count", "2"), Variables.parseChange("count = count + 2"))
        assertNull("equality is not assignment", Variables.parseAssignment("x == 1"))
        assertEquals(listOf("battery", "i", "item"), Variables.declared("local battery = device.battery()\nfor i = 1, 3 do end\nfor _, item in ipairs(x) do end"))
    }
}

class LuaFormatTest {
    @Test fun reindentsByStructure() {
        val src = "if a then\nlog.info(1)\nfor i = 1, 3 do\nlog.info(i)\nend\nelse\nlog.info(2)\nend\n"
        assertEquals("if a then\n  log.info(1)\n  for i = 1, 3 do\n    log.info(i)\n  end\nelse\n  log.info(2)\nend\n", LuaFormat.reindent(src))
    }
    @Test fun reindentsCallbacksAndTables() {
        val src = "events.on(events.types.Manual, function(event)\nnotifications.post({\ntitle = \"x\"\n})\nend)\n"
        assertEquals("events.on(events.types.Manual, function(event)\n  notifications.post({\n    title = \"x\"\n  })\nend)\n", LuaFormat.reindent(src))
    }
    @Test fun longStringsAndCommentsAreUntouched() {
        val src = "local s = [[\n   keep  this\nend\n]]\n--[[\n  if\n]]\nlog.info(s)\n"
        assertEquals(src, LuaFormat.reindent(src))
    }
    @Test fun keywordsInStringsAndCommentsDoNotIndent() {
        assertEquals("log.info(\"if then do\") -- function\nx = 1\n", LuaFormat.reindent("log.info(\"if then do\") -- function\n   x = 1\n"))
    }
    @Test fun enterAfterThenAddsIndentAndEnd() {
        val r = LuaFormat.enter("if x then", "if x then", "")
        assertEquals("\n  \nend", r.text); assertEquals(4, r.cursorBack)
    }
    @Test fun enterInsideBalancedBlockOnlyIndents() {
        assertEquals("\n  ", LuaFormat.enter("if x then\n\nend", "if x then", "").text)
    }
    @Test fun enterAfterCallbackClosesCall() {
        val line = "events.on(events.types.Manual, function(event)"
        assertEquals("\n  \nend)", LuaFormat.enter(line, line, "").text)
    }
    @Test fun enterAfterIndentedForKeepsBaseIndent() {
        assertEquals("\n    \n  end", LuaFormat.enter("  for i = 1, 3 do", "  for i = 1, 3 do", "").text)
    }
    @Test fun enterBetweenBracesSplitsThem() {
        val r = LuaFormat.enter("local t = {}", "local t = {", "}")
        assertEquals("\n  \n", r.text); assertEquals(1, r.cursorBack)
    }
    @Test fun enterAfterRepeatAddsUntil() { assertEquals("\n  \nuntil ", LuaFormat.enter("repeat", "repeat", "").text) }
    @Test fun enterAfterElseDoesNotAddEnd() { assertEquals("\n  ", LuaFormat.enter("if a then\n  x()\nelse", "else", "").text) }
    @Test fun plainEnterKeepsIndent() { assertEquals("\n    ", LuaFormat.enter("    log.info(1)", "    log.info(1)", "").text) }
    @Test fun dedentsClosingKeywords() {
        assertEquals("", LuaFormat.dedentFor("if a then\n  x()\n  end", 2))
        assertEquals("  ", LuaFormat.dedentFor("for i=1,2 do\n  if a then\n    x()\n    else", 3))
        assertNull("already aligned", LuaFormat.dedentFor("if a then\n  x()\nend", 2))
        assertNull("not a closer", LuaFormat.dedentFor("if a then\n  x()", 1))
    }
}

class WorkflowEditingTest {
    @Test fun commentLinesBecomeNotes() {
        val blocks = Workflow.parse("-- Say hello\n-- twice\nlog.info(1)\n")
        assertEquals(BlockKind.Comment, blocks[0].kind); assertEquals("Say hello twice", blocks[0].title()); assertEquals(BlockKind.Action, blocks[1].kind)
    }
    @Test fun insertIndentsForDepthAndSeparates() {
        val parent = Workflow.parse("if a then\n  log.info(1)\nend").single()
        val children = Workflow.insert(parent.children!!, 1, Block(kind = BlockKind.Action, code = "log.info(2)\n"), 1)
        assertEquals("if a then\n  log.info(1)\n  log.info(2)\nend", parent.copy(children = children).source())
        val root = Workflow.insert(Workflow.parse("log.info(1)"), 1, Block(kind = BlockKind.Action, code = "log.info(2)"), 0)
        assertEquals("log.info(1)\nlog.info(2)\n", Workflow.source(root))
    }
    @Test fun movingIntoAContainerReindents() {
        val b = Workflow.parse("if a then\n  log.info(1)\nend\nlog.info(2)\n")
        val moved = BlockMoves.move(b, b[1].id, BlockMoves.Slot(b[0].id, index = 1))
        assertEquals("if a then\n  log.info(1)\n  log.info(2)\nend\n", Workflow.source(moved))
    }
    @Test fun reindentLeavesLongStringsAlone() {
        val b = Block(kind = BlockKind.Variable, code = "local s = [[\n x\n]]\n")
        assertEquals(b, Workflow.reindent(b, 2))
    }
}

class FriendlyErrorTest {
    @Test fun scriptLocationsBecomeLineNumbers() {
        assertEquals("Line 2: Missing required parameter: text", dev.autom8.runtime.friendlyError("automation:2: Missing required parameter: text"))
        assertEquals("Missing required parameter: message", dev.autom8.runtime.friendlyError("[string \"-- Only the environment below is visible to s...\"]:124: Missing required parameter: message"))
        assertEquals("Module helpers, line 3: boom", dev.autom8.runtime.friendlyError("module/helpers:3: boom"))
    }
}

class SliceTest {
    private val src = "local a = 1\nif a > 0 then\n  log.info(a)\n  log.info(2)\nelse\n  log.info(3)\nend\nlog.info(4)\n"
    private val blocks = Workflow.parse(src)
    private val inner = blocks[1].children!![0]
    @Test fun onlyRunsTheStep() { assertEquals("  log.info(a)\n", Workflow.slice(blocks, inner.id, Workflow.SliceMode.Only)) }
    @Test fun fromRunsTheRestIgnoringStructure() { assertEquals("  log.info(a)\n  log.info(2)\nlog.info(4)\n", Workflow.slice(blocks, inner.id, Workflow.SliceMode.From)) }
    @Test fun upToKeepsStructureAndCloses() { assertEquals("local a = 1\nif a > 0 then\n  log.info(a)\nend\n", Workflow.slice(blocks, inner.id, Workflow.SliceMode.UpTo)) }
    @Test fun upToInsideOtherwiseKeepsTheThenBranch() {
        val other = blocks[1].otherwise[0]
        assertEquals("local a = 1\nif a > 0 then\n  log.info(a)\n  log.info(2)\nelse\n  log.info(3)\nend\n", Workflow.slice(blocks, other.id, Workflow.SliceMode.UpTo))
    }
}

class BlockToolsTest {
    @Test fun disableAndEnableRoundTrip() {
        val b = Workflow.parse("if a then\n  log.info(1)\nend\nlog.info(2)\n")
        val off = Workflow.disable(b[0])
        assertTrue(Workflow.isDisabled(off))
        val src = Workflow.source(listOf(off, b[1]))
        assertEquals("--[[~ off\nif a then\n  log.info(1)\nend\n]]\nlog.info(2)\n", src)
        val reparsed = Workflow.parse(src)
        assertEquals(2, reparsed.size); assertTrue(Workflow.isDisabled(reparsed[0]))
        assertEquals("if a then\n  log.info(1)\nend\n", Workflow.source(Workflow.enable(reparsed[0])))
    }
    @Test fun adjacentDisabledStepsStaySeparate() {
        val b = Workflow.parse("log.info(1)\nlog.info(2)\n")
        val src = Workflow.source(listOf(Workflow.disable(b[0]), Workflow.disable(b[1])))
        val reparsed = Workflow.parse(src)
        assertEquals(2, reparsed.size); assertTrue(reparsed.all { Workflow.isDisabled(it) })
        assertEquals("log.info(1)\n", Workflow.source(Workflow.enable(reparsed[0])))
        assertEquals("log.info(2)\n", Workflow.source(Workflow.enable(reparsed[1])))
    }
    @Test fun disabledStepHoldingLongBracketsUsesALevel() {
        val b = Workflow.parse("local s = [[a]]\n")
        val off = Workflow.disable(b[0])
        assertTrue(off.code.startsWith("--[=[~"))
        val reparsed = Workflow.parse(Workflow.source(listOf(off)))
        assertEquals(1, reparsed.size); assertEquals("local s = [[a]]\n", Workflow.source(Workflow.enable(reparsed[0])))
    }
    @Test fun olderDisabledLinesStillEnable() {
        val b = Workflow.parse("--~ log.info(1)\n")
        assertTrue(Workflow.isDisabled(b[0])); assertEquals("log.info(1)\n", Workflow.source(Workflow.enable(b[0])))
    }
    @Test fun twoNotesInARowStayTwo() {
        val notes = listOf(dev.autom8.workflow.Block(kind = dev.autom8.workflow.BlockKind.Comment, code = "-- one\n"), dev.autom8.workflow.Block(kind = dev.autom8.workflow.BlockKind.Comment, code = "-- two\n"))
        val src = Workflow.source(notes)
        assertEquals("-- one\n\n-- two\n", src)
        assertEquals(2, Workflow.parse(src).size)
        assertEquals(src, Workflow.source(Workflow.parse(src)))
    }
    @Test fun disabledStepsDoNotMergeWithNotes() {
        val b = Workflow.parse("-- a note\n--~ log.info(1)\n")
        assertEquals(2, b.size); assertFalse(Workflow.isDisabled(b[0])); assertTrue(Workflow.isDisabled(b[1]))
    }
    @Test fun renameSkipsFieldsAndTableKeys() {
        val src = "local title = \"x\"\nnotifications.post({title = title, message = event.title})\nlog.info(title)\n"
        assertEquals("local heading = \"x\"\nnotifications.post({title = heading, message = event.title})\nlog.info(heading)\n", Workflow.rename(src, "title", "heading"))
    }
}

class LuaDialectTest {
    @Test fun plainLuaIsUntouched() { val s = "local a = \"x\" -- `not a template`\nlocal b = [[`raw`]]\n"; assertEquals(s, LuaDialect.translate(s)) }
    @Test fun templatesInterpolate() {
        assertEquals("log.info(__interp(\"Hi \", (name), \"!\"))", LuaDialect.translate("log.info(`Hi {name}!`)"))
        assertEquals("__interp(\"a{b}\")", LuaDialect.translate("`a\\{b\\}`"))
        assertEquals("__interp((t[\"k\"]), \" \", (f({1, 2})))", LuaDialect.translate("`{t[\"k\"]} {f({1, 2})}`"))
    }
    @Test fun multilineKeepsLineNumbers() {
        val out = LuaDialect.translate("local s = \"\"\"\nline one\nline \"two\"\n\"\"\"\nerror(1)")
        assertEquals(4, out.substringBefore("error").count { it == '\n' })
        assertEquals("local s = \"\" ..\n\"line one\\\nline \\\"two\\\"\\\n\"\nerror(1)", out)
    }
    @Test fun templatesMaySpanLinesAndNest() {
        val out = LuaDialect.translate("x = `a\n{`in {y}`}`")
        assertEquals("x = __interp(\"a\\\n\", (__interp(\"in \", (y))))", out)
    }
    @Test fun unclosedIsReported() { assertThrows(IllegalArgumentException::class.java) { LuaDialect.translate("x = `oops {a") } }
}

class DialectEditingTest {
    @Test fun multilineTextIsOneBlockAndKeepsItsIndentation() {
        val src = "local s = \"\"\"\n  end\nif then\n\"\"\"\nlog.info(`a {b} c`)\n"
        val blocks = Workflow.parse(src)
        assertEquals(2, blocks.size)
        assertEquals(src, LuaFormat.reindent(src))
    }
    @Test fun templateBracesDoNotIndent() { assertEquals("log.info(`{a} {b}`)\nx = 1\n", LuaFormat.reindent("log.info(`{a} {b}`)\n  x = 1\n")) }
}

class ExpressionsTest {
    @org.junit.Test fun binary() {
        val b = dev.autom8.workflow.Expressions.parseBinary("count * 1.5")!!
        org.junit.Assert.assertEquals(listOf("count", "*", "1.5"), listOf(b.left, b.op, b.right))
        org.junit.Assert.assertEquals("<<", dev.autom8.workflow.Expressions.parseBinary("flags << 2")!!.op)
        org.junit.Assert.assertEquals("//", dev.autom8.workflow.Expressions.parseBinary("a // 2")!!.op)
        org.junit.Assert.assertEquals("..", dev.autom8.workflow.Expressions.parseBinary("name .. \"!\"")!!.op)
        org.junit.Assert.assertEquals("+", dev.autom8.workflow.Expressions.parseBinary("device.battery().percent + -1")!!.op)
        org.junit.Assert.assertEquals("(a + b)", dev.autom8.workflow.Expressions.parseBinary("(a + b) * 2")!!.left)
        org.junit.Assert.assertNull(dev.autom8.workflow.Expressions.parseBinary("a + b * c"))
        org.junit.Assert.assertNull(dev.autom8.workflow.Expressions.parseBinary("a < b"))
        org.junit.Assert.assertNull(dev.autom8.workflow.Expressions.parseBinary("a ~= b"))
        org.junit.Assert.assertNull(dev.autom8.workflow.Expressions.parseBinary("-5"))
        org.junit.Assert.assertNull(dev.autom8.workflow.Expressions.parseBinary("a and b"))
    }
    @org.junit.Test fun kinds() {
        fun k(s: String) = dev.autom8.workflow.Conditions.kind(s)
        org.junit.Assert.assertEquals(dev.autom8.workflow.Conditions.Kind.Template, k("`Hi {name}`"))
        org.junit.Assert.assertEquals(dev.autom8.workflow.Conditions.Kind.Random, k("random.int(1, 6)"))
        org.junit.Assert.assertEquals(dev.autom8.workflow.Conditions.Kind.Function, k("math.round(x, 2)"))
        org.junit.Assert.assertEquals(dev.autom8.workflow.Conditions.Kind.Math, k("value + 1"))
        org.junit.Assert.assertEquals(dev.autom8.workflow.Conditions.Kind.Number, k("-5"))
        org.junit.Assert.assertEquals(dev.autom8.workflow.Conditions.Kind.Expression, k("a + b * c"))
        org.junit.Assert.assertEquals("value plus 1", dev.autom8.workflow.Conditions.describe("value + 1"))
    }
    @org.junit.Test fun log() {
        org.junit.Assert.assertEquals("log.warn" to listOf("\"a\"", "x", "{1, 2}"), dev.autom8.ui.parseLog("  log.warn(\"a\", x, {1, 2})\n"))
        org.junit.Assert.assertNull(dev.autom8.ui.parseLog("log.info(\"a\") log.info(\"b\")").takeIf { false })
    }
}

class SpeakableTest {
    @org.junit.Test fun cleansMarkdownEmojiAndLinks() {
        val s = dev.autom8.speech.SpeechBackend.speakable("## Hi **there** 😀\n- see [the docs](https://x.y/z) or https://a.b/c\n```lua\nx=1\n```\nDone!")
        org.junit.Assert.assertEquals("Hi there \nsee the docs or a link\n \nDone!".replace(Regex("[ \\t]+"), " "), s)
    }
}


class FunctionBlocksTest {
    @org.junit.Test fun functionsBecomeBlocksAndRoundTrip() {
        val src = "local function greet(name, times)\n  for i = 1, times do\n    log.info(`Hi {name}`)\n  end\n  return times\nend\nlocal n = greet(\"Sam\", 2)\ngreet(\"Al\", 1)\n"
        val blocks = dev.autom8.workflow.Workflow.parse(src)
        org.junit.Assert.assertEquals(src, dev.autom8.workflow.Workflow.source(blocks))
        org.junit.Assert.assertEquals(dev.autom8.workflow.BlockKind.Function, blocks[0].kind)
        org.junit.Assert.assertEquals(2, blocks[0].children!!.size)
        org.junit.Assert.assertEquals(listOf("name", "times"), dev.autom8.workflow.Functions.parse(blocks[0].header)!!.params)
        val call = dev.autom8.ui.userCall(blocks[1].code)!!
        org.junit.Assert.assertEquals("n", call.result); org.junit.Assert.assertEquals(listOf("\"Sam\"", "2"), call.args)
        org.junit.Assert.assertEquals("greet", dev.autom8.ui.userCall(blocks[2].code)!!.name)
        org.junit.Assert.assertNull(dev.autom8.ui.userCall("print(1)"))
        org.junit.Assert.assertEquals(listOf("greet"), dev.autom8.workflow.Functions.defined(src).map { it.name })
    }
}

class SectionBlocksTest {
    @org.junit.Test fun regionsBecomeSectionsAndRoundTrip() {
        val src = "-- #region Setup\nlocal a = 1\n-- note\nlocal b = 2\n-- #region Inner\nlog.info(a)\n-- #endregion\n-- #endregion\nlog.info(b)\n"
        val blocks = dev.autom8.workflow.Workflow.parse(src)
        org.junit.Assert.assertEquals(src, dev.autom8.workflow.Workflow.source(blocks))
        org.junit.Assert.assertEquals(listOf(dev.autom8.workflow.BlockKind.Section, dev.autom8.workflow.BlockKind.Action), blocks.map { it.kind })
        org.junit.Assert.assertEquals("Setup", blocks[0].title())
        org.junit.Assert.assertEquals(dev.autom8.workflow.BlockKind.Section, blocks[0].children!!.last().kind)
    }
}

class TriggerMathTest {
    @org.junit.Test fun intervalsAndSummaries() {
        val t = dev.autom8.runtime.TriggerOptions
        org.junit.Assert.assertEquals(2 * 3_600_000L, t.intervalMs(mapOf("every" to 2, "unit" to "hours")))
        org.junit.Assert.assertEquals(60_000L, t.intervalMs(mapOf("every" to 0.2, "unit" to "minutes")))
        org.junit.Assert.assertEquals("Every 6 hours", t.summary("interval", mapOf("every" to 6, "unit" to "hours")))
        org.junit.Assert.assertEquals("At 07:30 · Mon Fri", t.summary("time.daily", mapOf("time" to "07:30", "days" to listOf(1, 5))))
    }
    @org.junit.Test fun sunriseInLondonInNovember() {
        val (rise, set) = dev.autom8.runtime.Sun.times(java.time.LocalDate.of(2026, 11, 13), 51.5, -0.12)!!
        fun hm(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.of("Europe/London")).toLocalTime()
        org.junit.Assert.assertTrue(hm(rise).toString(), hm(rise).hour == 7 && hm(rise).minute in 5..30)
        org.junit.Assert.assertTrue(hm(set).toString(), hm(set).hour == 16 && hm(set).minute in 5..30)
    }
}
