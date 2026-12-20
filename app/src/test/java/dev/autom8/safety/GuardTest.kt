package dev.autom8.safety

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GuardTest {
    @Test fun recipients() {
        assertEquals("Mum", Guard.recipient(mapOf("to" to mapOf("__symbol" to "people.Mum"))))
        assertEquals("a@b.com, c@d.com", Guard.recipient(mapOf("to" to listOf("a@b.com", "c@d.com"))))
        assertNull(Guard.recipient(mapOf("text" to "hi")))
    }
    @Test fun taskNamesRecipient() {
        assertTrue(Guard.mentions("Text mum that I'm home", "Mum"))
        assertTrue(Guard.mentions("tell mum and dad dinner's ready", "MumAndDad"))
        assertTrue(Guard.mentions("call 07700 900123 about the parcel", "+447700900123"))
        assertFalse(Guard.mentions("Summarise my unread messages", "Mum"))
        assertFalse(Guard.mentions("Check the weather", "attacker@evil.example"))
        assertFalse(Guard.mentions("email a@b.com the report", "a@b.com, x@evil.example"))
    }
    @Test fun kinds() {
        assertEquals(Guard.Kind.REACH, Guard.kind("sms.sendTo"))
        assertEquals(Guard.Kind.CALL, Guard.kind("phone.call"))
        assertEquals(Guard.Kind.DESTROY, Guard.kind("calendar.delete"))
        assertNull(Guard.kind("alarms.set"))
    }
}
