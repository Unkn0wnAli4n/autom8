package dev.autom8.runtime

import org.junit.Assert.*
import org.junit.Test

class ConditionsAndChainsTest {
    private val one = listOf(Conditions.Condition("charging"))

    @Test fun waitingConditionsDecide() {
        val none = Conditions.Set()
        assertEquals(Conditions.Decision.Run, Conditions.decide(none, holds = true, recheck = false))
        assertEquals(Conditions.Decision.Run, Conditions.decide(Conditions.Set(list = one), holds = true, recheck = false))
        assertEquals(Conditions.Decision.Skip, Conditions.decide(Conditions.Set(list = one), holds = false, recheck = false))
        val waiting = Conditions.Set(list = one, wait = 10)
        assertEquals(Conditions.Decision.Wait, Conditions.decide(waiting, holds = true, recheck = false))
        assertEquals(Conditions.Decision.Run, Conditions.decide(waiting, holds = true, recheck = true))
        assertEquals(Conditions.Decision.Skip, Conditions.decide(waiting, holds = false, recheck = true))
        assertEquals(Conditions.Decision.Skip, Conditions.decide(waiting, holds = false, recheck = false))
        // A wait without conditions does nothing.
        assertEquals(Conditions.Decision.Run, Conditions.decide(Conditions.Set(wait = 5), holds = true, recheck = false))
    }

    @Test fun chainsRefuseLoops() {
        val links = mapOf("a" to listOf("b"), "b" to listOf("c"))
        assertEquals(listOf("x", "x"), Chains.loop(links, "x", "x"))
        // c after a is fine; a after c would close a → b → c → a.
        assertNull(Chains.loop(links, "a", "c"))
        assertEquals(listOf("a", "b", "c", "a"), Chains.loop(links, "c", "a"))
        assertNull(Chains.loop(links, "c", "d"))
    }

    @Test fun chainsFollowTheChosenOutcome() {
        assertTrue(Chains.wanted("", "succeeded")); assertTrue(Chains.wanted("success", "succeeded")); assertFalse(Chains.wanted("success", "failed"))
        assertTrue(Chains.wanted("failure", "failed")); assertFalse(Chains.wanted("failure", "succeeded"))
        assertTrue(Chains.wanted("either", "failed")); assertTrue(Chains.wanted("either", "succeeded")); assertFalse(Chains.wanted("either", "cancelled"))
    }
}
