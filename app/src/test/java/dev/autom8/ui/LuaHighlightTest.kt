package dev.autom8.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class LuaHighlightTest {
    @Test fun keepsTextExactly() {
        val samples = listOf(
            "local x = `Hi {name}, {n + 1} new` -- comment\nprint(\"a\\\"b\") tts.speak({text = [[x]], engine = tts.Engine.Audio8})",
            "local s = \"\"\"\nmulti\n\"\"\" .. 12.5e3 --[[ block\n comment ]] if a then end",
            "`unclosed {x", "\"unclosed", "--[==[ never closed", "`{`nested {y}`}`",
        ) + DocTopics.flatMap { t -> t.content.filterIsInstance<Doc.Code>().map { it.text } }
        for (s in samples) assertEquals(s, LuaHighlight.highlight(s).text)
    }
}
