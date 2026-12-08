package dev.autom8.core
import dev.autom8.workflow.*
import org.junit.Test
import org.junit.Assert.*
class BlockMovesTest {
    @Test fun reorderAdjustsDestinationIndex() {val b=Workflow.parse("log.info('a')\nlog.info('b')\nlog.info('c')\n");val out=BlockMoves.move(b,b[0].id,BlockMoves.Slot(index=3));assertEquals("log.info('b')\nlog.info('c')\nlog.info('a')\n",Workflow.source(out))}
    @Test fun movingIntoConditionAndOutPreservesCode() {val b=Workflow.parse("if true then\nlog.info('a')\nend\nlog.info('b')\n");val moved=BlockMoves.move(b,b[1].id,BlockMoves.Slot(b[0].id,index=0));assertEquals(2,moved.single().children!!.size);val out=BlockMoves.move(moved,b[1].id,BlockMoves.Slot(index=1));assertEquals(Workflow.source(b),Workflow.source(out))}
    @Test fun cannotDropIntoDescendant() {val b=Workflow.parse("if true then\nif false then\nlog.info(1)\nend\nend\n");assertFalse(BlockMoves.allows(b,b[0].id,BlockMoves.Slot(b[0].children!![0].id,index=0)))}
    @Test fun otherwiseBranchCanReceiveBlock() {val b=Workflow.parse("if true then\nlog.info('a')\nelse\nlog.info('b')\nend\nlog.info('c')\n");val out=BlockMoves.move(b,b[1].id,BlockMoves.Slot(b[0].id,true,1));assertTrue(out.single().otherwise.any {it.code.contains("'c'")})}
    @Test fun aFinalStatementGainsSeparatorWhenMovedBeforeAnother() {val b=Workflow.parse("log.info('a')\nlog.info('b')");val out=BlockMoves.move(b,b[1].id,BlockMoves.Slot(index=0));assertEquals("log.info('b')\nlog.info('a')\n",Workflow.source(out))}
    @Test fun duplicateGetsFreshIdsThroughoutTree() {val b=Workflow.parse("if true then\nlog.info('a')\nend\n").single();val d=BlockMoves.duplicate(b);assertNotEquals(b.id,d.id);assertNotEquals(b.children!!.single().id,d.children!!.single().id);assertEquals(b.source(),d.source())}
}
