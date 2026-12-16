package dev.autom8.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class LineDiffTest {
    @Test fun addedAndRemovedLines() {
        val d = lineDiff("a\nb\nc", "a\nx\nc\nd")
        assertEquals(listOf(' ' to "a", '-' to "b", '+' to "x", ' ' to "c", '+' to "d"), d)
    }
    @Test fun sameScript() = assertEquals(listOf(' ' to "one", ' ' to "two"), lineDiff("one\ntwo", "one\ntwo"))
}
