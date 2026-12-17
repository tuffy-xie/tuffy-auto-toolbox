package com.anapocket.auto

import org.junit.Assert.*
import org.junit.Test
import com.anapocket.auto.DailyAdRetryPolicy as Retry

/** User 12/17: a pause of the daily ads is followed by a limited number of later returns, never by giving up the day at once. */
class DailyAdRetryTest {
    private val day=Retry.Day("2026-12-18")
    private val night=2*60

    @Test fun waitsGrowAndThenTheChancesAreGone() {
        var d=day.copy(countAtStart=3);val waits=mutableListOf<Int>()
        while(true){val w=Retry.delay(d,night)?:break;waits.add(w);d=Retry.ended(d.copy(starts=d.starts+1),3)}
        assertEquals(listOf(10,30,45,60,120),waits);assertEquals(5,d.starts)
    }
    @Test fun growthBeginsTheWaitsAgainButTheDayIsStillBounded() {
        assertEquals(10,Retry.delay(Retry.ended(day.copy(starts=3,misses=3,countAtStart=3),4),night))
        var d=day;var n=3
        while(Retry.delay(d,night)!=null)d=Retry.ended(d.copy(starts=d.starts+1,countAtStart=n),++n)
        assertEquals(Retry.MAX_STARTS,d.starts)
    }
    @Test fun anUnreadableCountIsNoProofOfGrowth() {
        assertEquals(1,Retry.ended(day.copy(countAtStart=3),null).misses)
        assertEquals(1,Retry.ended(day,3).misses) // unknown at the start, only read again
    }
    @Test fun nothingIsPlannedLateInTheEvening() {
        assertEquals(10,Retry.delay(day,22*60+50));assertNull(Retry.delay(day,22*60+51))
    }
}