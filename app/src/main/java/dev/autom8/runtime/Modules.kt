package dev.autom8.runtime

import dev.autom8.data.Automation
import dev.autom8.data.Database

/**
 * Modules: shared Lua code. A module is an automation whose trigger is "module": it lives on the home screen, is
 * edited in the full editor (blocks or Lua, version history) and never runs by itself. Load it with
 * require("Name") (its name, or the name with spaces as underscores, case-insensitive). Older modules saved as text
 * in Developer tools (db "modules") still load first.
 */
object Modules {
    const val TRIGGER = "module"
    fun isModule(a: Automation) = a.trigger == TRIGGER
    fun key(name: String) = name.trim().lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_')
    fun all(db: Database): List<Automation> = db.automations().filter { isModule(it) }
    /** When two modules share a name, the one holding the plain reference (the older one) loads, so it doesn't change when the other is edited. */
    fun find(db: Database, name: String): Automation? = dev.autom8.data.AutomationRefs.named(db, name).firstOrNull { isModule(it) }
        ?: dev.autom8.data.AutomationRefs.ordered(db, all(db).filter { key(it.name) == key(name) }).firstOrNull()
    fun source(db: Database, name: String): String? = find(db, name)?.let { if (it.source.isBlank()) "return {}" else it.source }
    /** For editor completion: every module's name → source. */
    fun sources(db: Database): Map<String, String> = db.values("modules").mapValues { it.value.toString() } + all(db).associate { it.name to it.source }

    const val STARTER = """-- A module: functions other automations can use.
-- Load it with:  local tools = require("NAME")
local M = {}

--- Says hello. Doc comments like this show up in the editor's suggestions.
function M.greet(name)
  return `Hello, {name}!`
end

return M
"""
}
