package dev.autom8.core

/** Used by in-app export and the checked-in SDK reference. No parallel API catalogue. */
fun Registry.reference(): String = buildString {
    appendLine("# Autom8 SDK 1")
    appendLine("\nGenerated from the capability registry. Symbolic values are immutable and type checked at runtime.\n")
    capabilities().forEach { c ->
        appendLine("## `${c.path}`\n\n${c.description}\n\n`${signature(c)}`\n")
        c.permission?.let {appendLine("Required flow grant: `$it`.\n")}
        if(c.parameters.isNotEmpty()) {
            appendLine("| Parameter | Type | Required | Description |\n|---|---|---|---|")
            c.parameters.forEach {p->appendLine("| `${p.name}` | `${p.type}` | ${p.required} | ${p.description} |")}
            appendLine()
        }
        if(c.example.isNotBlank()) appendLine("```lua\n${c.example}\n```\n")
    }
    appendLine("## Symbolic values\n\n| Name | Canonical identifier | Availability |\n|---|---|---|")
    symbols().forEach {s->appendLine("| `${s.path}` | `${s.canonical}` | ${if(s.available)"Available" else "Unavailable"} |")}
}
