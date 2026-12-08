package dev.autom8.runtime

import android.content.Context
import dev.autom8.autom8

/**
 * Named places (Home, Work, Gym…) for "when I arrive at / leave …" triggers. Saved from where the phone is now
 * or picked on the map in a trigger's settings. Stored as settings "places".
 */
object Places {
    data class Place(val name: String, val lat: Double, val lon: Double, val radius: Double = 150.0)

    fun all(context: Context): List<Place> = (context.autom8.db.get("settings", "places") as? List<*>).orEmpty().mapNotNull { p ->
        (p as? Map<*, *>)?.let { m -> val lat = (m["lat"] as? Number)?.toDouble(); val lon = (m["lon"] as? Number)?.toDouble()
            if (lat == null || lon == null) null else Place(m["name"].toString(), lat, lon, (m["radius"] as? Number)?.toDouble() ?: 150.0) }
    }

    fun save(context: Context, p: Place) {
        val list = all(context).filterNot { it.name.equals(p.name, true) } + p
        context.autom8.db.set("settings", "places", list.map { mapOf("name" to it.name, "lat" to it.lat, "lon" to it.lon, "radius" to it.radius) })
    }

    fun delete(context: Context, name: String) =
        context.autom8.db.set("settings", "places", all(context).filterNot { it.name.equals(name, true) }.map { mapOf("name" to it.name, "lat" to it.lat, "lon" to it.lon, "radius" to it.radius) })

    fun find(context: Context, name: String?): Place? = name?.trim()?.takeIf { it.isNotEmpty() }?.let { n -> all(context).firstOrNull { it.name.equals(n, true) } ?: all(context).firstOrNull { it.name.contains(n, true) || n.contains(it.name, true) } }

    /** Saves where the phone is now under [name] (asks Android for a fresh position: not on the main thread). */
    fun saveHere(context: Context, name: String, radius: Double = 150.0): String {
        val here = TriggerOptions.currentLocation(context) ?: return "I can't get your location right now (allow Location for Autom8 and turn Location on)."
        if (here.ageMs > 5 * 60_000) return "I couldn't get a fresh position just now (the last one is ${here.ageMs / 60_000} minutes old), so I didn't save it. Try again with Location on, ideally outdoors or on Wi-Fi."
        val clash = all(context).firstOrNull { !it.name.equals(name.trim(), true) && distance(it.lat, it.lon, here.lat, here.lon) < 60 }
        save(context, Place(name.trim().replaceFirstChar { it.uppercase() }, here.lat, here.lon, radius))
        return "Saved this spot as “${name.trim()}” (accurate to about ${here.accuracy.toInt()} m). Automations can now run when you arrive or leave." +
            (clash?.let { " Note: it's the same spot as “${it.name}”." } ?: "")
    }

    fun distance(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Float { val d = FloatArray(1); android.location.Location.distanceBetween(lat1, lon1, lat2, lon2, d); return d[0] }
    /** The saved place the position is inside, if any. */
    fun at(context: Context, lat: Double, lon: Double): Place? = all(context).filter { distance(it.lat, it.lon, lat, lon) <= it.radius }.minByOrNull { distance(it.lat, it.lon, lat, lon) }

    /** Trigger options for arriving at / leaving a named place. */
    fun options(p: Place): Map<String, Any?> = mapOf("place" to p.name, "lat" to p.lat, "lon" to p.lon, "radius" to p.radius)
}
