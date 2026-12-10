package com.anapocket.auto
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test
class DayFirstGridTest {
    val day=LocalDate.parse("2026-12-10")
    fun at(minute:Int)=FixedSweepPlan.at(day,minute)
    @Test fun scopeAndCurrentNativeMissionAreRequiredToEvenReportOriginalRecheck(){
        val a=OfficialChallengeIdentity(124,null,0);val b=OfficialChallengeIdentity(125,null,0);val p=OfficialChallengeIdentity(124,9,0)
        assertEquals("same_original_unjoined_no_input",FixedOriginalRecheck.classify(124,a,a,true))
        for(v in listOf(FixedOriginalRecheck.classify(null,a,a,true),FixedOriginalRecheck.classify(124,a,a,false),
            FixedOriginalRecheck.classify(124,a,b,true),FixedOriginalRecheck.classify(124,b,b,true)))assertEquals("inconclusive_no_input",v)
        assertEquals("same_mission_now_has_participant_no_attribution",FixedOriginalRecheck.classify(124,p,p,true))
        assertNull(DayFirstGrid.arrival(at(22*60+25),at(22*60+25),22*60+25))
    }
    @Test fun trueConfiguredAnchorOwnsTheGridNoNightKickOrOldTicketPermission(){
        assertEquals(listOf(720,840,960,1080,1200,1320),DayFirstGrid.minutes(720))
        assertEquals(at(877),DayFirstGrid.next(at(757)+60_000,757))
        assertEquals(emptyList<Int>(),DayFirstGrid.minutes(1350))
        assertTrue(DayFirstGrid.arrival(at(720),at(720),720)!!.primary)
        assertFalse(DayFirstGrid.arrival(at(840),at(840),720)!!.primary)
        assertNull(DayFirstGrid.arrival(at(840),at(846),720))
        assertNull(DayFirstGrid.arrival(at(1350),at(1350),720))
        assertNull(DayFirstGrid.arrival(at(1320),at(1320)+86400000,720))
    }
}
