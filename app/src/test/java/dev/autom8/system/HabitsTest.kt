package dev.autom8.system

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class HabitsTest {
    private val zone = TimeZone.getTimeZone("UTC")
    /** A time on a day of December 2026 (the 7th is a Monday). */
    private fun at(day: Int, h: Int, m: Int) = Calendar.getInstance(zone).apply { clear(); set(2026, Calendar.DECEMBER, day, h, m) }.timeInMillis

    @Test fun weekdayNights() {
        val times = listOf(at(7, 22, 55), at(8, 23, 5), at(9, 23, 0), at(10, 23, 10), at(11, 22, 50), at(14, 23, 2))
        val t = Habits.typical(times, zone)!!
        assertEquals("23:00", t.time); assertEquals(listOf(1, 2, 3, 4, 5), t.days); assertEquals("on weekdays", t.words)
    }

    @Test fun aroundMidnight() {
        val times = listOf(at(7, 23, 50), at(8, 0, 10), at(9, 23, 55), at(10, 0, 5), at(12, 0, 0), at(13, 23, 58))
        val t = Habits.typical(times, zone)!!
        assertEquals(listOf<Int>(), t.days); assertEquals("most nights", t.words)
        assert(t.time == "00:00" || t.time == "23:55") { t.time }
    }

    @Test fun scatteredTimesAreNoHabit() {
        assertNull(Habits.typical(listOf(at(7, 8, 0), at(8, 13, 0), at(9, 18, 0), at(10, 22, 0), at(11, 3, 0), at(12, 10, 0)), zone))
        // Five times on two days is not five days.
        assertNull(Habits.typical(listOf(at(7, 8, 0), at(7, 8, 10), at(7, 8, 20), at(8, 8, 0), at(8, 8, 5)), zone))
    }
}
