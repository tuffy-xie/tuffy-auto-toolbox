package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DailyAdInlineReviewTest {
    @Test fun waitsFullOriginalAgeThenRunsExistingReviewOnceBeforeReturningNextBaseline()=runBlocking{
        var elapsed=100L
        var reviewCalls=0
        var settledCalls=0
        val proof=DailyAdInlineReview.run(180_000,{elapsed},{elapsed+=it},{true},{true},{
            assertEquals(180_100,elapsed)
            reviewCalls++
            true
        },{
            settledCalls++
            8
        })
        assertEquals(8,proof)
        assertEquals(1,reviewCalls)
        assertEquals(1,settledCalls)
    }
    @Test fun stoppedChangedOwnerUnsafePageOrFailedReviewCannotReachNewReservation()=runBlocking{
        for(mode in 0..4){
            var elapsed=0L
            var reviews=0
            var commits=0
            var live=true
            val value=DailyAdInlineReview.run(180_000,{elapsed},{
                elapsed+=it
                if(mode==0)live=false
            },{live},{mode!=1},{
                reviews++
                if(mode==3)live=false
                mode!=2
            },{
                commits++
                null // lost fresh native page or absent durable commit
            })
            assertNull(value)
            assertEquals(if(mode<=1)0 else 1,reviews)
            assertEquals(if(mode==4)1 else 0,commits)
        }
    }
    @Test fun naturalNineRetryIsOnlyAReferenceForControlledContinuation(){
        val root=java.io.File(requireNotNull(System.getProperty("b18j.ads.archive")),
            "live-451-retry3-031345-1797358275")
        val log=root.resolve("app.log").readLines()
        val start=log.indexOfFirst { it.contains("removing_ana_task for uncounted receipt index=9 before=8") }
        val commit=log.indexOfFirst { it.contains("index=9 not_counted unchanged=8 originalUnconfirmedKept=true") }
        val new=log.indexOfFirst { it.contains("#10 before=8 after=10 prior_uncounted_counted_late own_receipt_committed") }
        assertTrue(start>=0 && start<commit && commit<new)
        val pair=log.subList(start+1,commit).filter { it.contains("I/ADBASELINE")&&it.contains("refreshed=8->8") }
        assertEquals(2,pair.size)
        fun at(l:String)=java.time.LocalTime.parse(l.substring(6,18))
        assertEquals(134_877L,java.time.Duration.between(at(pair[0]),at(pair[1])).toMillis())
        val result=root.resolve("terminal-1797359234").walkTopDown().single { it.name.endsWith("_12_result.txt") }
        assertTrue(result.useLines { it.first() }.contains("UNCONFIRMED, completed=false, reward=true"))
    }

    @Test fun nativeNavigationDispatchesOnlyKnownTabsAndRejectsChangedSurfaceBetweenInputs()=runBlocking{
        val a=DailyAdInlineNavigation
        val ads=DailyAdInlineNavigation.Frame(DailyAdInlineNavigation.Page.ADS,42,8)
        val earn=DailyAdInlineNavigation.Frame(DailyAdInlineNavigation.Page.EARN,42)
        val home=DailyAdInlineNavigation.Frame(DailyAdInlineNavigation.Page.HOME,42)
        class Scene(var frame:DailyAdInlineNavigation.Frame?,val updates:List<DailyAdInlineNavigation.Frame?>):DailyAdInlineNavigation.Port {
            val calls=mutableListOf<DailyAdInlineNavigation.Control>()
            var i=0
            var atSend:((DailyAdInlineNavigation.Control)->Boolean)?=null
            override fun read()=frame
            override fun send(expected:DailyAdInlineNavigation.Frame,control:DailyAdInlineNavigation.Control):Boolean{
                if(atSend?.invoke(control)==false||read()!=expected)return false
                calls+=control
                return true
            }
            override suspend fun waitForPage(){frame=updates[i++]}
        }
        val ok=Scene(home,listOf(earn,ads,earn,ads))
        assertTrue(a.open(ok));assertTrue(a.refresh(ok))
        assertEquals(listOf(DailyAdInlineNavigation.Control.EARN_TAB,DailyAdInlineNavigation.Control.ADS_TAB,DailyAdInlineNavigation.Control.STEPS_TAB,DailyAdInlineNavigation.Control.ADS_TAB),ok.calls)
        val popup=Scene(ads,listOf(null))
        assertFalse(a.refresh(popup))
        assertEquals(listOf(DailyAdInlineNavigation.Control.STEPS_TAB),popup.calls)
        val otherWindow=Scene(ads,listOf(earn.copy(window=43)))
        assertFalse(a.refresh(otherWindow))
        assertEquals(listOf(DailyAdInlineNavigation.Control.STEPS_TAB),otherWindow.calls)
        val race=Scene(ads,listOf(earn))
        race.atSend={ c->if(c==DailyAdInlineNavigation.Control.ADS_TAB)race.frame=null;true }
        assertFalse(a.refresh(race))
        assertEquals(listOf(DailyAdInlineNavigation.Control.STEPS_TAB),race.calls)
        val unknown=Scene(null,emptyList())
        assertFalse(a.open(unknown))
        assertTrue(unknown.calls.isEmpty())
    }

    @Test fun lateEightToNineUsesSameDurableOriginalNotArbitraryIncreaseOrReceiptRewrite(){
        val a=AdAttempt("AD-old","2026-12-16",9,1000,state=AdState.UNCONFIRMED,
            rewardConfirmed=true,finishedAt=2000,failureReason="completion_not_confirmed",officialBefore=8,
            dispatchPhase="DISPATCHED",adDepartureObserved=true)
        val keys=setOf(OfficialLoadFailurePolicy.key(a))
        assertTrue(DailyAdInlineReview.lateBeforeNext(a,listOf(a),keys,8,9,true))
        assertFalse(DailyAdInlineReview.lateBeforeNext(a,listOf(a),keys,8,10,true))
        assertFalse(DailyAdInlineReview.lateBeforeNext(a,listOf(a),keys,8,9,false))
        assertFalse(DailyAdInlineReview.lateBeforeNext(a,listOf(a),emptySet(),8,9,true))
        val wrong=a.copy(runId="AD-other")
        assertFalse(DailyAdInlineReview.lateBeforeNext(a,listOf(wrong),setOf(OfficialLoadFailurePolicy.key(wrong)),8,9,true))
        assertEquals(AdState.UNCONFIRMED,a.state)
        assertFalse(a.completed)
    }
    @Test fun sameCountFromAnotherWindowIsNotTheContinuationAndLossNeverFallsBack(){
        val a=DailyAdInlineNavigation.Frame(DailyAdInlineNavigation.Page.ADS,42,8)
        assertTrue(DailyAdInlineReview.sameWindow(a,a.copy(count=9)))
        assertFalse(DailyAdInlineReview.sameWindow(a,a.copy(window=43)))
        assertFalse(DailyAdInlineReview.sameWindow(a,a.copy(page=DailyAdInlineNavigation.Page.EARN)))
        assertFalse(DailyAdInlineReview.sameWindow(a,null))
        var sent=0
        var stopped=false
        assertTrue(UiStopGate.sendSemantic({assertTrue(Thread.holdsLock(ReliableLedger));7},{stopped}){
            assertTrue(Thread.holdsLock(ReliableLedger));sent++;true
        })
        assertFalse(UiStopGate.sendSemantic({stopped=true;8},{stopped}){sent++;true})
        assertFalse(UiStopGate.sendSemantic({error("stop must precede resolution")},{stopped}){_:Int->sent++;true})
        stopped=false
        assertFalse(UiStopGate.sendSemantic<Int>({null},{stopped}){sent++;true})
        assertEquals(1,sent)
    }
    @Test fun knownUnsentAfterSuspendedEvidenceUsesExistingRecoveryButArmedOrTerminalDoesNot(){
        val date="2026-12-16"
        val reserved=AdAttempt("AD-next",date,10,1000,officialBefore=8,dispatchPhase="RESERVED")
        for(cause in listOf("stop","locked","disconnected","cancelled","evidence_error","scope_lost")){
            val released=DailyAdInlineReview.interrupted(reserved,reserved,date,2000,cause)!!
            assertTrue(OfficialLoadFailurePolicy.undispatched(released))
            assertEquals(8,released.officialBefore)
            assertFalse(OfficialLoadFailurePolicy.mayReviewBlank(listOf(released),date,date,8,true,false,59999,emptySet(),false))
            assertTrue(OfficialLoadFailurePolicy.mayReviewBlank(listOf(released),date,date,8,true,false,60000,emptySet(),false))
            assertFalse(OfficialLoadFailurePolicy.mayReviewBlank(listOf(released),date,date,8,false,false,60000,emptySet(),false))
        }
        for(later in listOf(reserved.copy(dispatchPhase="ARMED",dispatchArmedAt=1200),
            reserved.copy(dispatchPhase="DISPATCHED",dispatchArmedAt=1200,dispatchCompletedAt=1210),
            reserved.copy(adDepartureObserved=true))){
            assertFalse(OfficialLoadFailurePolicy.undispatched(
                DailyAdInlineReview.interrupted(reserved,later,date,2000,"stopped")!!))
        }
        assertNull(DailyAdInlineReview.interrupted(reserved,reserved.copy(finishedAt=1500),date,2000,"stopped"))
        assertNull(DailyAdInlineReview.interrupted(reserved,reserved.copy(index=11),date,2000,"stopped"))
        assertNull(DailyAdInlineReview.interrupted(reserved,reserved,"2026-12-17",2000,"stopped"))
    }
}