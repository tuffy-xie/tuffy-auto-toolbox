package com.anapocket.auto
import org.junit.Assert.*
import org.junit.Test
class FixedSweepFgsIdsTest{
    @Test fun timeoutAThenBAckThenDelayedAUpdatesFinishIdNotNotification(){
        val g=FixedSweepFgsIds()
        assertEquals(FixedSweepFgsIds.Act.PUBLISH,g.command(1,"B","B",true,false))
        assertEquals(FixedSweepFgsIds.Act.KEEP,g.command(2,"A","B",false,false))
        assertEquals("B",g.owner);assertNull(g.release("A"));assertEquals(2,g.release("B"))
    }
    @Test fun cancelledBeforeAckHasNoNotificationAndStaleStopCannotReleaseSuccessor(){
        val g=FixedSweepFgsIds()
        assertEquals(FixedSweepFgsIds.Act.IGNORE_AND_STOP,g.command(1,"A",null,false,false))
        assertEquals(FixedSweepFgsIds.Act.PUBLISH,g.command(2,"B","B",true,false))
        assertEquals(FixedSweepFgsIds.Act.KEEP,g.command(3,"A","B",false,true));assertNull(g.release("A"))
        assertEquals(3,g.release("B"))
    }
}
