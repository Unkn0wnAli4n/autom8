package dev.autom8.data

/**
 * What an add-on is about, for the small tags in lists: a handful of fixed categories. An add-on can name its own in
 * addon.json ("categories"); the rest are worked out from the devices it is for, what its code calls and what it reacts to.
 */
object AddonCategories {
    val names: Map<String, String> = linkedMapOf("watch" to "Watch", "health" to "Health", "screen" to "Screen", "earbuds" to "Earbuds", "assistant" to "Assistant",
        "messages" to "Messages", "media" to "Media", "home" to "Smart home", "places" to "Places", "tools" to "Tools")

    fun label(c: String) = names[c] ?: c.replaceFirstChar { it.uppercase() }

    /** The namespaces a piece of Lua calls, such as "watch" for watch.vibrate(…). */
    fun calls(source: String): Set<String> = Regex("""\b([a-z][a-z0-9_]*)\.[A-Za-z_]+\s*\(""").findAll(source).map { it.groupValues[1] }.toSet()

    /** Up to [max] categories, its own first. [uses] may hold namespaces or full calls ("watch.vibrate"); [triggers] are trigger types. */
    fun of(declared: List<String>, devices: Collection<String>, uses: Collection<String>, triggers: Collection<String>, max: Int = 2): List<String> {
        val ns = uses.map { it.substringBefore('.') }.toSet()
        val on = triggers.map { it.substringBefore('.') }.toSet()
        val found = LinkedHashSet<String>()
        declared.map { it.trim().lowercase() }.filter { it in names }.forEach { found += it }
        // The devices it says it is for win; code that only sends something to a watch now and then doesn't make it a watch add-on.
        // An add-on that only reacts to things on the phone and sends one to the watch now and then isn't a watch add-on; one with
        // nothing of its own to react to that talks to the watch (a set of watch functions for others) is.
        if ("watch" in devices || "watch" in on || (devices.isEmpty() && triggers.isEmpty() && "watch" in ns)) found += "watch"
        if ("health" in ns || "health" in on) found += "health"
        if (ns.any { it in setOf("overlay", "island", "gestures") }) found += "screen"
        if ("earbuds" in devices || ns.any { it == "buds" || it.startsWith("buds_") } || triggers.any { it == "bluetooth.battery" } || "headphones" in on) found += "earbuds"
        if (ns.any { it in setOf("ai", "agent", "live") }) found += "assistant"
        if (ns.any { it in setOf("sms", "messages", "whatsapp", "discord", "email", "telegram") }) found += "messages"
        if (ns.any { it in setOf("media", "audio", "sound", "tts") }) found += "media"
        if (ns.any { it in setOf("homeassistant", "home") }) found += "home"
        if ("location" in ns || "location" in on || "geofence" in on) found += "places"
        return found.take(max)
    }

    fun of(db: Database, a: UserAddon, max: Int = 2): List<String> {
        val parts = listOfNotNull(db.automation(a.library)) + a.automations.mapNotNull { db.automation(it) }
        // Needing the Watch add-on makes it one for the watch.
        val devices = a.devices.ifEmpty { if ("watch_link" in a.requires) listOf("watch") else emptyList() }
        return of(a.categories, devices, parts.flatMap { calls(it.source) }.toSet() - a.id, parts.map { it.trigger }.filter { it != "manual" && it != "module" }, max)
    }
}
