package dev.autom8

import dev.autom8.data.UserAddons
import org.junit.Assert.assertEquals
import org.junit.Test

class UserAddonsTest {
    @Test fun readsFunctionsFromTheReturnedTable() {
        val f = UserAddons.functions("""
            local M = {}
            local other = {}
            --- Shows the ring.
            --- Call it once.
            function M.show(color, size)
            end
            function M._hidden() end
            function other.skip() end
            function M:method(...) end
            return M
        """.trimIndent())
        assertEquals(listOf("show", "method"), f.map { it.name })
        assertEquals(listOf("color", "size"), f[0].params)
        assertEquals("Shows the ring. Call it once.", f[0].doc)
        assertEquals(emptyList<String>(), f[1].params)
    }
    @Test fun makesAScriptNameFromATitle() {
        assertEquals("camera_ring", UserAddons.idFor("Camera ring!"))
        assertEquals("x9_lives", UserAddons.idFor("9 lives"))
    }
}
