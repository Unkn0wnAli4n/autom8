package dev.autom8.core

/** Writes each built-in library, translated to plain Lua, to build/tmp so it can be checked with luac. */
class LibrarySyntaxTest {
    @org.junit.Test fun translateLibraries() {
        java.io.File("src/main/assets/lib").listFiles()!!.filter { it.extension == "lua" }.forEach {
            java.io.File("build/tmp/lib-${it.name}").writeText(dev.autom8.workflow.LuaDialect.translate(it.readText()))
        }
    }
}
