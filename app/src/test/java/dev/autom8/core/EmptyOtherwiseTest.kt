package dev.autom8.core
import dev.autom8.workflow.Workflow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
class EmptyOtherwiseTest {
    @Test fun emptyOtherwiseHasNoSteps() {
        val src = "if event.percent < 20 then\nelse\nend\n"
        val b = Workflow.parse(src)
        assertTrue(b[0].otherwise.isEmpty())
        assertEquals(src, Workflow.source(b))
    }
    @Test fun otherwiseStepsKeepTheirText() {
        val src = "if a then\n  log.info(1)\nelse\n  log.info(2)\nend\n"
        val b = Workflow.parse(src)
        assertEquals(1, b[0].otherwise.size)
        assertEquals(src, Workflow.source(b))
    }
}
