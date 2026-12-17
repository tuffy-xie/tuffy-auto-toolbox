package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import com.anapocket.auto.DailyViewing as View

/** User rule 12/16: the official limit message ends the daily ads; ads without growth only pause them (12/17). */
class DailyViewingTest {
    private val limit=View.Page(null,limit=true,watchAvailable=false)
    private fun page(n:Int?,watch:Boolean=true)=View.Page(n,watchAvailable=watch)

    /** [pages]: what each read of the daily page shows; [ads]: how each ad ends (then always ENDED). */
    private class Phone(var saved:View.Day,private val pages:List<View.Page?>,ads:List<View.Playback> = emptyList()):View.Port {
        private val endings=ArrayDeque(ads)
        var reads=0;var sent=0;var restarts=0;var alive=true
        var sends=ArrayDeque<View.Send>()
        var stopDuringAd=false
        override fun live()=alive
        override fun state()=saved
        override fun save(old:View.Day,next:View.Day):Boolean{if(!alive)return false;assertEquals(old,saved);saved=next;return true}
        override suspend fun page()=if(reads<pages.size)pages[reads++] else error("read past the script")
        override fun limitVisible()=false
        override fun send():View.Send{
            assertTrue(saved.inFlight)
            return (sends.removeFirstOrNull()?:View.Send.SENT).also{if(it==View.Send.SENT)sent++}
        }
        override suspend fun await():View.Playback{if(stopDuringAd)alive=false;return endings.removeFirstOrNull()?:View.Playback.ENDED}
        override suspend fun restart(){restarts++}
    }
    private fun run(p:Phone,max:Int?=null)=runBlocking{View.run(p,max)}

    @Test fun watchesUntilTheOfficialLimitMessageAndABare25IsNotTheEnd() {
        val p=Phone(View.Day(),listOf(page(23),page(24),page(25),limit))
        assertTrue(run(p).completed)
        assertEquals(3,p.sent);assertEquals(0,p.restarts);assertTrue(p.saved.done)
        assertTrue(run(p).completed) // a later run starts nothing
        assertEquals(3,p.sent)
    }

    @Test fun theTapThatMeetsTheLimitMessageIsNotCountedAsAViewing() {
        val p=Phone(View.Day(),listOf(page(24),page(25)),listOf(View.Playback.ENDED,View.Playback.OFFICIAL_LIMIT))
        val r=run(p)
        assertTrue(r.completed);assertTrue(p.saved.done)
        assertEquals(2,p.sent);assertEquals(1,r.started);assertEquals(1,r.returned)
    }

    @Test fun threeThenReopenThenOneThenPause() {
        val p=Phone(View.Day(),List(8){page(14)})
        val r=run(p)
        assertEquals(View.STOP_REASON,r.why);assertFalse(r.completed)
        assertEquals(4,p.sent);assertEquals(1,p.restarts);assertTrue(p.saved.stopped)
        assertEquals(View.STOP_REASON,run(p).why);assertEquals(4,p.sent)
    }

    @Test fun growthAfterTheReopenStartsAfreshLikeAd6Of1217() {
        // 2 paid, 3 not, reopen, 1 paid, 3 not: 12/17 stopped here for the day. Now: reopen again and go on.
        val p=Phone(View.Day(),listOf(page(0),page(1),page(2),page(2),page(2),page(2),page(2),page(3),page(3),page(3),page(3),page(3),page(4),limit))
        assertTrue(run(p).completed)
        assertEquals(2,p.restarts);assertEquals(11,p.sent)
    }

    @Test fun aReturnAfterAPauseReopensAndTriesOneAd() {
        val paused=View.Day(flat=1,reopened=true,stopped=true,observed=14)
        val still=Phone(View.resumed(paused),listOf(page(14),page(14)))
        assertEquals(View.STOP_REASON,run(still).why)
        assertEquals(1,still.sent);assertEquals(1,still.restarts);assertTrue(still.saved.stopped)
        val well=Phone(View.resumed(paused),listOf(page(14),page(15),page(15),page(15),page(16),limit))
        assertTrue(run(well).completed);assertEquals(1,well.restarts);assertEquals(5,well.sent)
        // The count already rose while the ads were paused: an ordinary start, with its three chances.
        val late=Phone(View.resumed(paused),listOf(page(16),page(16),page(16),page(17),limit))
        assertTrue(run(late).completed);assertEquals(1,late.restarts)
        assertEquals(View.Day(observed=3),View.resumed(View.Day(observed=3)))
    }

    @Test fun growthClearsTheNoGrowthCount() {
        val p=Phone(View.Day(),listOf(page(14),page(14),page(14),page(15),page(15),page(15),page(16),limit))
        assertTrue(run(p).completed)
        assertEquals(7,p.sent);assertEquals(0,p.restarts)
    }

    @Test fun anUnreadableCountIsNotNoGrowthAndDoesNotStopTheNextAd() {
        val p=Phone(View.Day(),listOf(page(14),page(null),page(null),page(15),page(null),page(null),page(16),limit))
        assertTrue(run(p).completed)
        assertEquals(7,p.sent);assertEquals(0,p.restarts)
        assertEquals(0,p.saved.flat)
        // Three in a row end the run, not the day.
        val gone=Phone(View.Day(),listOf(page(14))+List(9){page(null)})
        assertEquals("daily_count_unreadable",run(gone).why)
        assertEquals(3,gone.sent);assertEquals(0,gone.saved.flat);assertFalse(gone.saved.stopped)
    }

    @Test fun anAdThatNeverComesBackReopensAnaAndTheNextAdGoesOn() {
        val p=Phone(View.Day(),listOf(page(14),page(14),page(15),limit),listOf(View.Playback.NOT_BACK))
        val r=run(p)
        assertTrue(r.completed);assertEquals(3,p.sent);assertEquals(2,r.returned);assertEquals(1,p.restarts)
    }

    @Test fun adsThatNeverComeBackAreBoundedTheSameWay() {
        val p=Phone(View.Day(),List(20){page(14)},List(20){View.Playback.NOT_BACK})
        assertEquals(View.STOP_REASON,run(p).why)
        assertEquals(4,p.sent)
    }

    @Test fun adsThatNeverComeBackWithoutAnyCountEndTheRunButNotTheDay() {
        val p=Phone(View.Day(),List(20){page(null)},List(20){View.Playback.NOT_BACK})
        assertEquals("daily_ad_not_returned",run(p).why)
        assertEquals(3,p.sent);assertFalse(p.saved.stopped)
    }

    @Test fun leftoversOfAnEarlierRunNeverBlockTheDay() {
        for(old in listOf(View.Day(inFlight=true,dispatchAt=5,observed=14),View.Day(reopened=true,reopenPending=true,observed=14))){
            val p=Phone(old,listOf(page(14),page(15),limit))
            assertTrue(run(p).completed)
            assertEquals(1,p.restarts);assertEquals(2,p.sent)
        }
    }

    @Test fun aStopDuringAnAdKeepsItForTheNextRun() {
        val p=Phone(View.Day(),listOf(page(14)),listOf(View.Playback.NOT_BACK)).apply{stopDuringAd=true}
        assertEquals("daily_stopped",run(p).why)
        assertTrue(p.saved.inFlight);assertEquals(0,p.restarts)
    }

    @Test fun aMissingButtonReopensAnaAndOnlyThenEndsTheRun() {
        val back=Phone(View.Day(),listOf(page(14,false),page(14),limit))
        assertTrue(run(back).completed);assertEquals(1,back.restarts)
        val gone=Phone(View.Day(),List(9){page(14,false)})
        assertEquals("daily_official_watch_not_available",run(gone).why)
        assertEquals(2,gone.restarts);assertEquals(0,gone.sent);assertFalse(gone.saved.stopped)
    }

    @Test fun anUnreachablePageBeforeAnyAdIsLeftToTheNormalRetry() {
        val p=Phone(View.Day(),listOf(null))
        assertEquals("official_daily_page_unavailable",run(p).why);assertEquals(0,p.restarts)
        val after=Phone(View.Day(),listOf(page(14),null,page(15),limit))
        assertTrue(run(after).completed);assertEquals(1,after.restarts)
    }

    @Test fun aTapThatWasNotSentIsNotAnAd() {
        val p=Phone(View.Day(),List(3){page(14)}).apply{sends=ArrayDeque(List(3){View.Send.NOT_SENT})}
        assertEquals("daily_watch_not_dispatched",run(p).why)
        assertEquals(0,p.sent);assertEquals(0,p.saved.flat);assertFalse(p.saved.inFlight)
    }

    @Test fun aRunCapIsRespected(){
        val p=Phone(View.Day(),List(3){page(14)})
        assertEquals("daily_run_start_cap",run(p,1).why);assertEquals(1,p.sent)
    }

    @Test fun waitsForTheButtonWithinItsBudget()=runBlocking {
        var reads=0;var ticks=0
        assertEquals(page(14),View.awaitWatch({true},{ticks<3},{page(14,++reads>=2)},{ticks++}))
        assertEquals(1,ticks)
        ticks=0
        assertEquals(page(14,false),View.awaitWatch({true},{ticks<2},{page(14,false)},{ticks++}))
        assertEquals(2,ticks)
        ticks=0
        assertNull(View.awaitWatch({ticks==0},{true},{page(14,false)},{ticks++}))
    }

    @Test fun onlyTheExactOfficialPhraseIsTheLimit() {
        assertFalse(View.limit(listOf("25/25","ordinary error","1日の視聴回数")))
        assertTrue(View.limit(listOf(View.LIMIT_MESSAGE)))
    }

    @Test fun startUpClosesOnlyTheLimitNoticeLeftFromAnEarlierRun() {
        val ana=StartupPolicy.ANA
        assertTrue(StartupPolicy.leftoverLimitNotice(ana,View.LIMIT_MESSAGE,"OK",false))
        assertFalse(StartupPolicy.leftoverLimitNotice("com.android.vending",View.LIMIT_MESSAGE,"OK",false))
        assertFalse(StartupPolicy.leftoverLimitNotice(ana,ReserveHandover.RESUME_MESSAGE,"OK",false))
        assertFalse(StartupPolicy.leftoverLimitNotice(ana,View.LIMIT_MESSAGE,"OK",true))
        assertFalse(StartupPolicy.leftoverLimitNotice(ana,null,null,false))
    }

    @Test fun aStoppedAdWaitIsNotAReturn()=runBlocking {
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
        assertEquals("user_stopped",r.reason);assertFalse(r.completed)
    }
}
