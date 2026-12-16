package dev.autom8.runtime

import dev.autom8.core.Capability
import dev.autom8.core.Parameter
import org.junit.Assert.*
import org.junit.Test

class TryModeTest {
    @Test fun readsRunAndEverythingElseCountsAsAnEffect() {
        listOf("device.battery", "time.now", "data.get", "storage.get", "calendar.events", "log.info").forEach { assertFalse(it, Effects.hasEffect(it)) }
        listOf("notifications.post", "http.request", "data.set", "storage.set", "device.doNotDisturb", "automations.run", "messages.send").forEach { assertTrue(it, Effects.hasEffect(it)) }
        // Unknown calls (new capabilities, add-ons) are treated as changing something.
        assertTrue(Effects.hasEffect("something.new"))
        assertTrue(Effects.hasEffect("myaddon.doThing"))
    }

    @Test fun stubsLookLikeTheRealAnswer() {
        assertEquals(mapOf("on" to true, "levels" to 0), Effects.stub("device.flashlight", "{on: boolean, levels: number}", emptyMap()))
        assertEquals(true, (Effects.stub("http.request", "{ok: boolean}", emptyMap()) as Map<*, *>)["ok"])
        assertNull(Effects.stub("device.vibrate", "nil", emptyMap()))
        assertEquals("Yes", Effects.stub("input.ask", "string", mapOf("choices" to listOf("Yes", "No"))))
    }

    @Test fun writesStayInTheLayer() {
        val layer = TryLayer()
        var realReads = 0
        val read = { _: String, _: Map<String, Any?> -> realReads++; 5.0 }
        fun cap(path: String) = Capability(path, "", listOf(Parameter("key", "string", ""), Parameter("value", "any", "")))
        layer.call("storage.set", mapOf("key" to "n", "value" to 3), cap("storage.set"), read)
        assertEquals(3, layer.call("storage.get", mapOf("key" to "n"), cap("storage.get"), read))
        assertEquals(5.0, layer.call("storage.get", mapOf("key" to "other"), cap("storage.get"), read))
        assertEquals(1, realReads)
        assertEquals(listOf("storage.set" to "n · 3"), layer.effects.calls)
    }

    @Test fun traceKeepsItShortAndCapped() {
        val t = CallTrace(2)
        val c = Capability("notifications.post", "", listOf(Parameter("title", "string", ""), Parameter("message", "string", ""), Parameter("priority", "symbol:notifications.Priority", "")))
        t.record("log.info", mapOf("message" to "x"), null)
        t.record("notifications.post", mapOf("priority" to mapOf("__symbol" to "notifications.Priority.High"), "message" to "Body\ntext", "title" to "Hi"), c)
        t.record("device.vibrate", emptyMap(), null); t.record("device.vibrate", emptyMap(), null)
        assertEquals(listOf("notifications.post" to "Hi · Body text", "device.vibrate" to ""), t.calls)
        assertEquals(1, t.more)
        assertEquals("High", CallTrace.render(mapOf("__symbol" to "notifications.Priority.High")))
    }
}
