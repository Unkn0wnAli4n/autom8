package dev.autom8.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class RunStoryTest {
    private fun story(trigger: String, event: Map<String, Any?>, vararg calls: Pair<String, String>) = RunStory.Story(trigger, event, calls.toList())

    @Test fun leadsWithWhatItDidAndWhy() {
        assertEquals("Turned on Do Not Disturb because it was 23:00",
            RunStory.sentence(story("time.daily", mapOf("time" to "23:00"), "device.battery" to "", "device.doNotDisturb" to "priority"), "succeeded", ""))
        assertEquals("Showed a notification “Plugged in” because the charger was plugged in",
            RunStory.sentence(story("power.connected", emptyMap(), "notifications.post" to "Plugged in · Charging"), "succeeded", ""))
    }

    @Test fun joinsSeveralActions() {
        assertEquals("Turned off Do Not Disturb, opened YouTube and vibrated because you started it",
            RunStory.sentence(story("manual", emptyMap(), "device.doNotDisturb" to "off", "apps.launch" to "YouTube", "device.vibrate" to "", "device.vibrate" to ""), "succeeded", ""))
        assertEquals("Turned on the flashlight, vibrated, showed a message “Hi” and 2 more things because Morning routine finished",
            RunStory.sentence(story("automation.finished", mapOf("name" to "Morning routine", "succeeded" to true), "device.flashlight" to "true", "device.vibrate" to "", "device.toast" to "Hi", "apps.openLink" to "x", "audio.setVolume" to "3"), "succeeded", ""))
    }

    @Test fun failuresSayWhatItTried() {
        assertEquals("Tried to send a message, but no reply action is available",
            RunStory.sentence(story("messages.received", emptyMap(), "messages.send" to "Alex · hi"), "failed", "No reply action is available."))
        assertEquals("Tried to run, but execution timeout", RunStory.sentence(story("manual", emptyMap()), "failed", "Execution timeout"))
        assertEquals("Tried to turn on Do Not Disturb, but allow Do Not Disturb access",
            RunStory.sentence(story("manual", emptyMap(), "device.doNotDisturb" to "priority"), "failed", "Line 2: Allow Do Not Disturb access."))
    }

    @Test fun readingOnlyChangesNothing() {
        assertEquals("Checked things because the battery was at 15%, and changed nothing",
            RunStory.sentence(story("battery.changed", mapOf("percent" to 15), "device.battery" to ""), "succeeded", ""))
        assertEquals("Ran because the screen turned on", RunStory.sentence(story("screen.on", emptyMap()), "succeeded", ""))
    }

    @Test fun wouldDoUsesTheSameWording() {
        assertEquals("turn on Do Not Disturb", RunStory.todo("device.doNotDisturb", "silent"))
        assertEquals("send a web request to example.com", RunStory.todo("http.request", "https://example.com/x · GET"))
        assertEquals("send a message", RunStory.todo("messages.send", ""))
    }
}
