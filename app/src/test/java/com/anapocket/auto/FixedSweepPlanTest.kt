package com.anapocket.auto
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
class FixedSweepPlanTest {
    private val p=FixedSweepPlan
    private val d=LocalDate.parse("2026-12-09")
    private val td=FixedSweepPlan.Rail.TODAY
    private val tm=FixedSweepPlan.Rail.TOMORROW
    private fun cfg(today:Int=3,tomorrow:Int=720,g:String="1")=FixedSweepPlan.Config(FixedSweepPlan.Anchor(today,true),FixedSweepPlan.Anchor(tomorrow,true),g)
    private fun m(t:Long)=((t-p.at(d,0))/60000).toInt()
    @Test fun independentAnchors(){ val s=p.slots(cfg(),d)
        assertEquals((123..1323 step 120).toList(),s.filter{td in it.rails}.map{m(it.at)})
        assertEquals(listOf(840,960,1080,1200,1320),s.filter{tm in it.rails}.map{m(it.at)}) }
    @Test fun futureOnlyAndShift(){val s=p.future(cfg(tomorrow=737),p.at(d,1110))
        assertTrue(p.slots(cfg(tomorrow=737),d).any{tm in it.rails&&m(it.at)==857}) // configured 12:17 -> 14:17
        assertEquals(listOf(1217,1337),s.filter{it.day==d.toString()&&tm in it.rails}.map{m(it.at)})}
    @Test fun noRetroactiveOnExactBoundary(){assertFalse(p.future(cfg(),p.at(d,840)).any{it.at<=p.at(d,840)})}
    @Test fun staleGenerationNotAccepted(){val s=p.slots(cfg(),d).first();assertFalse(p.valid(s,cfg(g="2"),s.at))}
    @Test fun earlyLateAndCrossDayRejected(){val c=cfg(1,10);val s=p.slots(c,d).last()
        assertFalse(p.valid(s,c,s.at-1));assertTrue(p.valid(s,c,s.at+p.LATE_MS));assertFalse(p.valid(s,c,s.at+p.LATE_MS+1))
        assertFalse(p.valid(s,c,p.at(d.plusDays(1),3)))}
    @Test fun cutoffAppliesToActualDelivery(){val c=cfg(149,749);val s=p.slots(c,d).single{m(it.at)==1349}
        assertEquals(listOf(td,tm),s.rails);assertEquals(listOf(td),p.liveRails(s,p.at(d,1350)))}
    @Test fun coincidentAnchorsOneSlot(){val s=p.slots(cfg(0,720),d).single{m(it.at)==840};assertEquals(listOf(td,tm),s.rails)}
    @Test fun busySkipsButDoesNotEraseNext(){val s=p.slots(cfg(),d);val a=s.first{m(it.at)==843}
        assertNull(p.choose(a.rails,emptyMap(),true,false).run);assertTrue(s.any{m(it.at)==963&&td in it.rails})}
    @Test fun protectedSkips(){val a=p.choose(listOf(tm),mapOf(tm to FixedSweepPlan.State.ACTIONABLE),false,true);assertNull(a.run);assertEquals("protected_skip",a.result[tm])}
    @Test fun tieGivesToday(){val a=p.choose(listOf(tm,td),mapOf(td to FixedSweepPlan.State.ACTIONABLE,tm to FixedSweepPlan.State.ACTIONABLE),false,false)
        assertEquals(td,a.run);assertEquals("collision_skip",a.result[tm])}
    @Test fun unknownTodayDoesNotStarveTomorrow(){assertEquals(tm,p.choose(listOf(td,tm),mapOf(tm to FixedSweepPlan.State.ACTIONABLE),false,false).run)}
    @Test fun fullyDoneNoAdmission(){assertNull(p.choose(listOf(td),mapOf(td to FixedSweepPlan.State.COMPLETE),false,false).run)}
    @Test fun negativeDoesNotMasqueradeAsCompleted(){assertEquals("busy_skip",p.choose(listOf(tm),emptyMap(),true,false).result[tm])}
}
