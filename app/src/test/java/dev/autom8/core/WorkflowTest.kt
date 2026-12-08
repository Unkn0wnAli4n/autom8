package dev.autom8.core

import dev.autom8.workflow.*
import org.junit.Test
import org.junit.Assert.*

class WorkflowTest {
    private fun roundTrip(source:String) {assertEquals(source,Workflow.source(Workflow.parse(source)))}
    @Test fun emptySourceHasNoBlocks() {assertTrue(Workflow.parse("").isEmpty())}
    @Test fun simpleActionsBecomeSeparateBlocks() {val blocks=Workflow.parse("log.info(\"one\")\nlog.info(\"two\")\n");assertEquals(2,blocks.size);assertTrue(blocks.all {it.kind==BlockKind.Action})}
    @Test fun eventWrapperHasEditableChildren() {val s="events.on(events.types.PowerConnected, function(event)\n  log.info(event)\nend)\n";roundTrip(s);val b=Workflow.parse(s).single();assertEquals(BlockKind.Event,b.kind);assertEquals(BlockKind.Action,b.children!!.first().kind)}
    @Test fun nestedConditionAndElseAreLossless() {val s="if event.app == apps.Discord then\n  log.info('yes')\nelse\n  for i=1,3 do\n    log.info(i)\n  end\nend\n";roundTrip(s);assertEquals(BlockKind.Condition,Workflow.parse(s).single().kind);assertTrue(Workflow.parse(s).single().otherwise.isNotEmpty())}
    @Test fun arbitraryLua54RemainsExact() {roundTrip("-- leading comment\nlocal value <const> = 4\nlocal function f(x) return x // 2 end\n::again::\nif value > 99 then goto again end\nreturn f(value)")}
    @Test fun elseifIsPreservedAsLua() {val s="if x then\n  f()\nelseif y then\n  g()\nelse\n  h()\nend\n";roundTrip(s);assertEquals(BlockKind.Lua,Workflow.parse(s).single().kind)}
    @Test fun multilineCallsDoNotSplit() {val s="notifications.post({\n  title = 'Test',\n  message = 'Hello'\n})\n";roundTrip(s);assertEquals(1,Workflow.parse(s).size)}
    @Test fun longStringsDoNotChangeBlockDepth() {roundTrip("local x = [=[if then end function\nrepeat until]=]\nlog.info(x)\n")}
    @Test fun longCommentsRemainExact() {roundTrip("--[==[\nif true then\n  ignored()\nend\n]==]\nlog.info('ok')\n")}
    @Test fun loopsAndRepeatPreserveBodies() {roundTrip("while ready do\n for i=1,5 do\n  log.info(i)\n end\nend\nrepeat\n x=x+1\nuntil x>5\n")}
    @Test fun commentsAndBlankLinesRemainExact() {roundTrip("\n-- comment\n\nlog.info(1) -- trailing\n\n-- last comment\n")}
    @Test fun nestedArgumentsSplitSafely() {assertEquals(listOf("apps.Chrome","{a='one,two', b=f(1,2)}","true"),LuaSyntax.split("apps.Chrome, {a='one,two', b=f(1,2)}, true"))}
    @Test fun quotingHandlesControlCharactersForLua() {assertEquals("\"hello\\n\\\"\\\\\\001\"",LuaSyntax.quote("hello\n\"\\\u0001"))}
    @Test fun rawSourceWithoutFinalNewlineIsExact() {roundTrip("local x=1\nlog.info(x)")}
    @Test fun editingChildKeepsSiblingAndControlStructure() {val b=Workflow.parse("if true then\n  log.info(1)\nend\n").single();val changed=b.copy(children=listOf(Block(kind=BlockKind.Action,code="  log.info(2)\n")));assertEquals("if true then\n  log.info(2)\nend\n",changed.source())}
    @Test fun literalDecodePreservesEscapesAndDoesNotConsumeExpressions() {assertEquals("it's\n",LuaSyntax.unquote("'it\\'s\\n'"));assertNull(LuaSyntax.unquote("\"a\" .. \"b\""));assertNull(LuaSyntax.unquote("\"\\u{1f600}\""))}
    @Test fun deeplyNestedSourceFallsBackWithoutLoss() {roundTrip("if true then\n".repeat(80)+"log.info(1)\n"+"end\n".repeat(80))}
    @Test fun installedAppCompletionsDoNotIncludeUnrelatedNamespaces() {val r=Registry.builtins();r.register(Symbol("apps.Discord","com.discord","Discord"));val c=r.complete("apps.");assertTrue(c.any {it.text=="apps.Discord"});assertTrue(c.all {it.text.startsWith("apps.")});assertFalse(c.any {it.text.contains("http")})}
    @Test fun appArgumentKnowsExpectedNamespace() {assertEquals("symbol:apps",Diagnostics(Registry.builtins()).expected("apps.launch(\n  "))}
    @Test fun sharedReferenceArgumentKnowsExpectedNamespace() {assertEquals("symbol:data.keys",Diagnostics(Registry.builtins()).expected("data.get("))}
}
