package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import com.anapocket.auto.DailyViewing as View

class DailyViewingUnknownReturnTest {
    private fun page(count:Int?,watch:Boolean=true,source:String?="official") =
        View.Page(11,count,watchAvailable=watch,source=source)

    private class Scene(initial:View.Day=View.Day(),vararg pages:View.Page?):View.Port {
        var stored=initial
        private val pages=pages.toList()
        var reads=0
        val sent=mutableListOf<View.Page>()
        var reopened=0
        var terminal:View.Playback?=null
        override fun live()=true
        override fun state()=stored
        override fun save(old:View.Day,next:View.Day):Boolean {
            assertEquals(old,stored)
            stored=next
            return true
        }
        override suspend fun page()=pages.getOrNull(reads++)
        override fun limitVisible()=false
        override fun send(expected:View.Page):View.Send {
            assertTrue(stored.inFlight)
            assertTrue(expected.watchAvailable)
            sent.add(expected)
            return View.Send.SENT
        }
        override suspend fun await(before:View.Page)=terminal?:View.Playback.NORMAL_RETURN
        override suspend fun reopen(expected:View.Page):View.Reopen {
            reopened++
            return View.Reopen.REOPENED
        }
    }

    @Test fun verifiedReturnCanUseFreshNewWatchWithoutCounter()=runBlocking {
        val s=Scene(View.Day(),page(14),page(null),page(15))
        val r=View.run(s,maxStarts=2)
        assertEquals(listOf(14,null),s.sent.map{it.count})
        assertEquals(3,s.reads) // one entry read and one read per return, no redundant re-read
        assertEquals(2,r.returned)
        assertEquals(0,s.stored.flat)
        assertEquals(0,s.reopened)
        assertFalse(s.stored.inFlight)
        assertFalse(r.completed)
    }

    @Test fun selectedOfficialSurfaceWithoutWatchDoesNotSendAgain()=runBlocking {
        val s=Scene(View.Day(),page(14),page(null,watch=false))
        val r=View.run(s)
        assertEquals(1,s.sent.size)
        assertEquals(1,r.returned)
        assertEquals(0,s.reopened)
        assertFalse(s.stored.inFlight)
        assertFalse(r.completed)
    }

    @Test fun noContinuationWithoutVerifiedDepartureAndReturn()=runBlocking {
        val noInitialCount=Scene(View.Day(),page(null))
        assertEquals(0,View.run(noInitialCount).started)
        val pending=Scene(View.Day(inFlight=true),page(null))
        assertEquals("daily_dispatch_outcome_unknown",View.run(pending).why)
        assertEquals(0,pending.reads)
        val unknown=Scene(View.Day(),page(14),page(null))
        unknown.terminal=View.Playback.UNPROVEN
        assertEquals("daily_dispatch_outcome_unknown",View.run(unknown).why)
        assertEquals(1,unknown.reads)
        assertTrue(unknown.stored.inFlight)
    }

    @Test fun onlyAConsecutiveKnownPairCanSatisfyTheThirdFlat()=runBlocking {
        val d=View.Day(flat=2,observed=14,source="official")
        val interrupted=Scene(d,page(14),page(null),page(14),page(14))
        assertEquals(3,View.run(interrupted,maxStarts=3).started)
        assertEquals(1,interrupted.stored.flat)
        assertEquals(0,interrupted.reopened)
        val firstStage=Scene(d,page(14),page(14),page(14))
        View.run(firstStage,maxStarts=1)
        assertEquals(1,firstStage.reopened)
        val secondStage=Scene(d.copy(reopened=true),page(14),page(14))
        assertEquals(View.STOP_REASON,View.run(secondStage).why)
        assertTrue(secondStage.stored.stopped)
        assertEquals(0,secondStage.reopened)
    }

    @Test fun hardSourceLossOrOtherWindowCannotInheritTheReturn()=runBlocking {
        val transitions=listOf(page(null,source="unrelated"),page(null).copy(window=22),
            page(15,source="unrelated"),page(15).copy(window=22))
        for(next in transitions){
            val s=Scene(View.Day(),page(14),next)
            val r=View.run(s)
            assertEquals("daily_official_source_changed",r.why)
            assertEquals(1,s.sent.size)
            assertEquals(1,r.returned)
            assertFalse(s.stored.inFlight)
            assertFalse(r.completed)
        }
    }

    @Test fun preciseOfficialLimitStillWinsOnTheReturn()=runBlocking {
        val cap=View.Page(-1,null,limit=true)
        val s=Scene(View.Day(),page(25),cap)
        val r=View.run(s)
        assertEquals(1,s.sent.size)
        assertTrue(r.completed)
        assertTrue(s.stored.done)
    }
}
