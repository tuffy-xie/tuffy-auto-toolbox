package com.anapocket.auto
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.util.UUID
class FixedSweepDeadlineTest{
    private val p=FixedSweepPlan
    private val date=LocalDate.parse("2026-12-09")
    private val cfg=FixedSweepPlan.Config(FixedSweepPlan.Anchor(3,true),FixedSweepPlan.Anchor(720,true),"x")
    @Test fun tomorrow2200At2231DeniedNotRolledToNextTarget(){
        val s=p.slots(cfg,date).single{it.at==p.at(date,1320)}
        assertFalse(p.valid(s,cfg,p.at(date,1351)));assertTrue(p.liveRails(s,p.at(date,1351)).isEmpty())
        assertFalse(p.valid(s,cfg,p.at(date.plusDays(1),0)));assertEquals(date.toString(),s.day)
    }
    @Test fun laterBusyToday0203DoesNotMove0403(){
        val slots=p.slots(cfg,date)
        val s=slots.single{it.at==p.at(date,123)}
        val delayed=s.at+95000;assertTrue(p.valid(s,cfg,delayed))
        assertNull(p.choose(s.rails,emptyMap(),true,false).run)
        assertEquals(p.at(date,243),p.future(cfg,delayed).first().at)
    }
    @Test fun boundaryCannotTakeOrReleaseExistingRun(){
        val u=UiOwnership();val run=u.reserveIdleTomorrow("TM"+UUID.randomUUID())!!
        val s=p.slots(cfg,date).single{it.at==p.at(date,1320)}
        assertTrue(p.liveRails(s,p.at(date,1351)).isEmpty())
        assertNull(u.reserveIdleFixed("FX"+UUID.randomUUID()));assertEquals(run,u.owner())
    }
    @Test fun timeRewindDoesNotRecreatePreviouslyConsumedSlot(){
        val at=p.at(date,840);var raw:String?=null;val tokens=mutableMapOf<Long,String>()
        val b=FixedSweepBook({raw},{raw=it},{UUID.randomUUID().toString()})
        fun refresh(n:Long){b.refresh(cfg,n,{tokens[it.slot.at]=it.token},{_,_->})}
        refresh(at-1);val old=tokens.getValue(at);assertNotNull(b.consume(cfg,at,old,at))
        refresh(at+10*60_000);tokens.clear();refresh(at-3_600_000)
        assertFalse(tokens.containsKey(at));assertNull(b.consume(cfg,at,old,at))
    }
}
