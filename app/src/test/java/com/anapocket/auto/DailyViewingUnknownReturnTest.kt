package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import com.anapocket.auto.DailyViewing as View

class DailyViewingUnknownReturnTest {
    private fun page(count:Int?,watch:Boolean=true,source:String?="official",window:Int=11) =
        View.Page(window,count,watchAvailable=watch,source=source)

    private class Scene(initial:View.Day=View.Day(),vararg pages:View.Page?):View.Port {
        var saved=initial
        private val pages=pages.toList()
        private var current:View.Page?=null
        var reads=0
        var opens=0
        var alive=true
        var issued=0
        var refuseFreshTarget=false
        var actualBefore:View.Page?=null
        var outcome=View.Playback.NORMAL_RETURN
        var stopOnAwait=false
        override fun live()=alive
        override fun state()=saved
        override fun save(old:View.Day,next:View.Day):Boolean{
            assertEquals(old,saved);saved=next;return true
        }
        override suspend fun page()=pages.getOrNull(reads++).also{current=it}
        override fun limitVisible()=false
        override fun send():View.Dispatch{
            assertTrue(saved.inFlight)
            if(refuseFreshTarget)return View.Dispatch(View.Send.NOT_SENT)
            assertTrue(current?.watchAvailable==true)
            issued++
            return View.Dispatch(View.Send.SENT,actualBefore?:current)
        }
        override suspend fun await():View.Playback{
            if(stopOnAwait)alive=false
            return outcome
        }
        override suspend fun reopen(expected:View.Page):View.Reopen{
            assertTrue(saved.reopenPending)
            opens++
            return View.Reopen.REOPENED
        }
    }

    @Test fun normalLoopUsesFreshWatchAndPreciselyRecognizedLimit()=runBlocking {
        val cap=View.Page(-1,null,limit=true)
        val s=Scene(View.Day(),page(23),page(24),page(25),cap)
        val r=View.run(s)
        assertEquals(3,s.issued) // bare 25 did not complete or prevent the real cap control
        assertEquals(4,s.reads)
        assertEquals(3,r.returned)
        assertTrue(r.completed)
        assertTrue(s.saved.done)
    }

    @Test fun knownReturnContinuesWithoutCountAfterNativeWindowRecreation()=runBlocking {
        val s=Scene(View.Day(flat=2,observed=14,source="official"),page(14),
            page(null,source=null,window=22),page(14,source="other-marker",window=22))
        val r=View.run(s,maxStarts=2)
        assertEquals(2,s.issued)
        assertEquals(3,s.reads)
        assertEquals(2,r.returned)
        assertEquals(0,s.saved.flat)
        assertEquals(0,s.opens)
        assertFalse(s.saved.inFlight)
        assertFalse(r.completed)
    }

    @Test fun emptySelectedPageOrWatchVanishingAtSendDoesNotTap()=runBlocking {
        val absent=Scene(View.Day(),page(14),page(null,watch=false,source=null,window=22))
        assertEquals("daily_official_watch_not_available",View.run(absent).why)
        assertEquals(1,absent.issued)
        val vanished=Scene(View.Day(),page(null,source=null)).apply{refuseFreshTarget=true}
        assertEquals("daily_watch_not_dispatched",View.run(vanished).why)
        assertFalse(vanished.saved.inFlight)
        assertEquals(0,vanished.issued)
    }

    @Test fun unknownOrStoppedInFlightNeverRepeatsDispatch()=runBlocking {
        val waiting=Scene(View.Day(inFlight=true),page(null,source=null))
        assertEquals("daily_dispatch_outcome_unknown",View.run(waiting).why)
        assertEquals(0,waiting.issued)
        val first=Scene(View.Day(),page(14),page(null,window=22)).apply{
            outcome=View.Playback.UNPROVEN
            stopOnAwait=true
        }
        assertEquals("daily_dispatch_outcome_unknown",View.run(first).why)
        assertEquals(1,first.issued)
        assertEquals(1,first.reads)
        assertTrue(first.saved.inFlight)
        assertEquals(0,first.opens)
    }

    @Test fun playbackLongWaitAndCancellationDoNotCertifyReturn()=runBlocking {
        val clock=object:AdInteractionPort{
            var elapsed=0L
            override fun now()=elapsed
            override fun stopped()=elapsed>=24_000L
            override suspend fun frame():AdFrame=AdFrame(true,false,adSurface=true)
            override suspend fun pause(ms:Long){elapsed+=ms}
            override suspend fun close()=false
            override suspend fun dismissReceipt(){}
            override suspend fun state(state:AdState){}
        }
        val r=AdInteraction(clock).awaitReceipt(-1,normalReturnOnly=true)
        assertEquals("user_stopped",r.reason)
        assertFalse(r.completed)
        assertTrue(clock.elapsed>=24_000L)
    }

    @Test fun onlyThreeKnownEqualPairsUseTheOneReopenAndTheNextThreeStop()=runBlocking {
        val s=Scene(View.Day(),page(14),page(14),page(14),page(14),
            page(14,source="after-reopen"),page(14,source="after-reopen"),
            page(14,source="after-reopen"),page(14,source="after-reopen"))
        val r=View.run(s)
        assertEquals(6,s.issued)
        assertEquals(1,s.opens)
        assertEquals(View.STOP_REASON,r.why)
        assertTrue(s.saved.stopped)
        assertFalse(r.completed)
        val freshController=Scene(s.saved,page(14))
        assertEquals(View.STOP_REASON,View.run(freshController).why)
        assertEquals(0,freshController.issued)
    }

    @Test fun measuredGrowthClearsFlatWhileUnknownOrDropDoesNotPretendAnything()=runBlocking {
        val growing=Scene(View.Day(flat=2,observed=14,source="official"),page(14),page(15))
        View.run(growing,maxStarts=1)
        assertEquals(0,growing.saved.flat)
        assertEquals(15,growing.saved.observed)
        val sawStalePage=Scene(View.Day(flat=2,observed=14,source="official"),page(14),page(14)).apply{
            actualBefore=page(15)
        }
        assertEquals(1,View.run(sawStalePage,maxStarts=1).started)
        assertEquals(0,sawStalePage.saved.flat)
        assertEquals(0,sawStalePage.opens)
    }

    @Test fun liveWatchOnDifferentSourceDoesNotCarryOldTwoEqualPairs()=runBlocking {
        val fresh=page(14,source="actual-watch",window=22)
        val s=Scene(View.Day(flat=2,observed=14,source="official"),page(14),fresh).apply{
            actualBefore=fresh
        }
        assertEquals(1,View.run(s,maxStarts=1).started)
        assertEquals(1,s.saved.flat)
        assertEquals(0,s.opens)
    }
    @Test fun existingOfficialTargetCanBeUsedEvenIfFirstMeasurementIsMissing()=runBlocking {
        val cap=View.Page(-1,null,limit=true)
        val s=Scene(View.Day(),page(null,source=null),cap)
        assertTrue(View.run(s).completed)
        assertEquals(1,s.issued)
        assertEquals(0,s.opens)
    }


    @Test fun passiveHomeRebuildStillTriggersThreePlusThree()=runBlocking {
        val chain=DailyViewingContinuity()
        fun snapshot(id:Int)=page(14,source=chain.observedSource(id,chain.stamp()),window=id)
        val pages=mutableListOf<View.Page>(snapshot(10))
        for(id in 11..13){
            chain.begin(id-1)
            chain.event(DailyViewingContinuity.Change.ORIGINAL,id)
            chain.finish()
            chain.event(DailyViewingContinuity.Change.CONTENT,id)
            pages+=snapshot(id)
        }
        chain.observeChange() // the controlled app reopen starts a new observation source
        pages+=snapshot(20)
        for(id in 21..23){
            chain.begin(id-1)
            chain.finish()
            val oldFrame=chain.stamp()
            chain.event(DailyViewingContinuity.Change.FOCUS,id)
            assertNull(chain.observedSource(id,oldFrame))
            pages+=snapshot(id)
        }
        val s=Scene(View.Day(),*pages.toTypedArray())
        assertEquals(View.STOP_REASON,View.run(s).why)
        assertEquals(6,s.issued)
        assertEquals(1,s.opens)
        assertTrue(s.saved.stopped)
    }

    @Test fun hardInterruptionDoesNotCountAnEqualPair()=runBlocking {
        val chain=DailyViewingContinuity()
        val before=page(14,source=chain.observedSource(10,chain.stamp()),window=10)
        chain.begin(10)
        chain.event(DailyViewingContinuity.Change.HARD,11)
        chain.finish()
        val after=page(14,source=chain.observedSource(11,chain.stamp()),window=11)
        assertNotEquals(before.source,after.source)
        val s=Scene(View.Day(flat=2,observed=14,source=before.source),before,after)
        assertEquals(1,View.run(s,maxStarts=1).started)
        assertEquals(0,s.saved.flat)
        assertEquals(0,s.opens)
    }

    @Test fun firstCounterDoesNotCutOffWaitForOfficialWatch()=runBlocking {
        var reads=0
        var ticks=0
        val result=View.awaitWatch({true},{ticks<3},{
            page(14,watch=++reads>=2)
        },{ticks++})
        assertEquals(2,reads)
        assertEquals(1,ticks)
        assertEquals(page(14),result)
    }

    @Test fun watchWaitRespectsBudgetStopAndExactCap()=runBlocking {
        var ticks=0
        val withoutWatch=page(14,watch=false)
        assertEquals(withoutWatch,View.awaitWatch({true},{ticks<2},{withoutWatch},{ticks++}))
        assertEquals(2,ticks)

        ticks=0
        assertNull(View.awaitWatch({ticks==0},{true},{withoutWatch},{ticks++}))
        assertEquals(1,ticks)

        val cap=View.Page(-1,null,limit=true,watchAvailable=false)
        ticks=0
        assertEquals(cap,View.awaitWatch({true},{true},{if(ticks==0)withoutWatch else cap},{ticks++}))
        assertEquals(1,ticks)
    }
    @Test fun onlyThePreciseOfficialPhraseCanReportCompletion() {
        assertFalse(View.limit(listOf("25/25","ordinary error","1日の視聴回数")))
        assertTrue(View.limit(listOf(View.LIMIT_MESSAGE)))
    }
}