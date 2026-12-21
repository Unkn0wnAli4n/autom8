package dev.autom8.ai

import dev.autom8.core.Diagnostics
import dev.autom8.core.Registry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalEditTest {
    private val registry = Registry.builtins()

    /** A model that answers with a fixed plan, to check what code does around it. */
    private fun answer(json: String) = LocalComposer.Model { _, _, _ -> json }
    private val none = LocalComposer.Model { _, _, _ -> error("the model should not be asked") }

    @Test fun composedScriptsReadBack() {
        val steps = listOf(
            LocalComposer.Step("audio.setRinger", mapOf("mode" to "audio.Ringer.Vibrate")),
            LocalComposer.Step("tts.speak", mapOf("text" to "Missed call from {event.name}")),
            LocalComposer.Step("wait", mapOf("seconds" to 5)),
            LocalComposer.Step("notifications.post", mapOf("title" to "Hi", "message" to "Line \"two\"\nthree")),
        )
        val conds = listOf(LocalComposer.Condition("missed", "=", true), LocalComposer.Condition("percent", "<", 20))
        val source = LocalComposer.render(registry, conds, steps)
        val parsed = LocalEdit.parse(registry, source)
        assertNotNull(source, parsed)
        assertEquals(source, LocalComposer.render(registry, parsed!!.conditions, parsed.steps))
        val contains = LocalComposer.render(registry, listOf(LocalComposer.Condition("text", "contains", "urgent")), steps.take(1))
        assertEquals(contains, LocalEdit.parse(registry, contains)!!.let { LocalComposer.render(registry, it.conditions, it.steps) })
    }

    @Test fun scriptsThatAreMoreThanStepsAreNotPlans() {
        assertNull(LocalEdit.parse(registry, "local n = 3\nfor i = 1, n do\n  device.vibrate(200)\nend\n"))
        assertNull(LocalEdit.parse(registry, "if event.missed then\n  tts.speak(\"a\")\nelse\n  tts.speak(\"b\")\nend\n"))
        assertNull(LocalEdit.parse(registry, "made.up(1)\n"))
        assertNotNull(LocalEdit.parse(registry, "-- Morning\ndevice.flashlight({enabled = true})\n"))
    }

    @Test fun days() {
        assertEquals(listOf(1, 2, 3, 4, 5), LocalComposer.days("not on weekends"))
        assertEquals(listOf(1, 2, 3, 4, 5), LocalComposer.days("only on weekdays"))
        assertEquals(listOf(6, 7), LocalComposer.days("weekends only"))
        assertEquals(emptyList<Int>(), LocalComposer.days("every day"))
        assertEquals(listOf(1, 2, 3, 4), LocalComposer.days("not on fridays", listOf(1, 2, 3, 4, 5)))
        assertEquals(listOf(1, 2, 3, 4, 5, 6), LocalComposer.days("also on saturday", listOf(1, 2, 3, 4, 5)))
        assertNull(LocalComposer.days("turn the torch on"))
        // A time with "not on weekends" is weekdays, not weekends.
        assertEquals(listOf(1, 2, 3, 4, 5), LocalComposer.detect("at 7am but not on weekends")!!.options["days"])
    }

    @Test fun timeChangesNeedNoModel() {
        val source = "audio.setRinger(audio.Ringer.Vibrate)\n"
        val c = LocalEdit.change(registry, source, "time.daily", mapOf("time" to "07:00", "days" to listOf(1, 2, 3, 4, 5)), "Quiet mornings", "change it to 8am", none, grammar = false)!!
        assertEquals("time.daily", c.trigger)
        assertEquals("08:00", c.options["time"]); assertEquals(listOf(1, 2, 3, 4, 5), c.options["days"])
        assertEquals(source, c.source); assertEquals("Quiet mornings", c.name)
        val d = LocalEdit.change(registry, source, "time.daily", mapOf("time" to "07:00"), "Quiet mornings", "only on weekdays", none, grammar = false)!!
        assertEquals(listOf(1, 2, 3, 4, 5), d.options["days"])
        val e = LocalEdit.change(registry, source, "time.daily", mapOf("time" to "07:00", "days" to listOf(1, 2, 3, 4, 5)), "Quiet mornings", "make it every day", none, grammar = false)!!
        assertNull(e.options["days"])
    }

    @Test fun addingAStepKeepsTheRest() {
        val source = "if event.missed == true then\n  audio.setRinger(audio.Ringer.Vibrate)\nend\n"
        val reply = """{"trigger": "call.ended", "options": {}, "only_if": [{"field": "missed", "is": "=", "value": true}], "steps": [{"do": "audio.setRinger", "with": {"mode": "audio.Ringer.Vibrate"}}, {"do": "tts.speak", "with": {"text": "You missed a call"}}], "name": "Something else"}"""
        val c = LocalEdit.change(registry, source, "call.ended", emptyMap(), "Missed calls", "also say you missed a call", answer(reply), grammar = false)!!
        assertEquals("if event.missed == true then\n  audio.setRinger(audio.Ringer.Vibrate)\n  tts.speak({text = \"You missed a call\"})\nend\n", c.source)
        assertEquals("Missed calls", c.name)
        assertTrue(c.changed, c.changed.startsWith("Added"))
    }

    @Test fun complexScriptsOnlyGetWhenChanges() {
        val source = "local n = 3\nfor i = 1, n do\n  device.vibrate(200)\nend\n"
        val c = LocalEdit.change(registry, source, "time.daily", mapOf("time" to "07:00"), "Buzz", "run it at 9pm instead", none, grammar = false)!!
        assertEquals(source, c.source); assertEquals("21:00", c.options["time"])
        assertNull(LocalEdit.change(registry, source, "time.daily", mapOf("time" to "07:00"), "Buzz", "buzz harder", none, grammar = false))
    }

    @Test fun wrongNamesAreCorrected() {
        val source = "device.flashlite({enabled = true})\nnotifications.post({titel = \"Hi\", message = \"There\"})\n"
        val (fixed, said) = LocalEdit.correctNames(registry, source)!!
        assertEquals("device.flashlight({enabled = true})\nnotifications.post({title = \"Hi\", message = \"There\"})\n", fixed)
        assertTrue(said.toString(), said.size == 2)
        assertTrue(Diagnostics(registry).check(fixed).isEmpty())
    }

    @Test fun knownErrorsNeedNoModel() {
        val f = LocalEdit.fix(registry, "http.request({url = \"https://x.test\"})\n", "Unable to resolve host \"x.test\"", null, false)
        assertTrue(f.why, f.why.contains("internet"))
        val g = LocalEdit.fix(registry, "tts.speak(event.title .. \"!\")\n", "[string \"a\"]:1: attempt to concatenate a nil value (field 'title')", null, false)
        assertTrue(g.why, g.why.contains("Line 1") && g.why.contains("title"))
    }
}
