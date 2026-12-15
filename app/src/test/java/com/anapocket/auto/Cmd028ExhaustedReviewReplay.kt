package com.anapocket.auto

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class Cmd028ExhaustedReviewReplay {
    @Test fun aSingleTwentyFiveAfterCommittedFifteenIsARequestToStabilizeNotAQuotaResult(){
        val before=DailyAdInlineNavigation.Frame(DailyAdInlineNavigation.Page.ADS,42,15)
        assertEquals(Cmd028ExactSettlement.Handoff.CONFIRMED,Cmd028ExactSettlement.handoff(before,before))
        assertEquals(Cmd028ExactSettlement.Handoff.HOLD,Cmd028ExactSettlement.handoff(before,before.copy(count=16)))
        assertEquals(Cmd028ExactSettlement.Handoff.HOLD,Cmd028ExactSettlement.handoff(before,before.copy(window=43,count=25)))
        assertEquals(Cmd028ExactSettlement.Handoff.CHECK_STABLE_QUOTA,
            Cmd028ExactSettlement.handoff(before,before.copy(count=25)))
    }

    @Test fun stopBetweenNativeProofAndDurableWritePreventsAnySettlement(){
        var stopped=false
        var writes=0
        assertFalse(Cmd028ExactSettlement.commit({stopped},{
            assertTrue(Thread.holdsLock(ReliableLedger));stopped=true;true
        }){writes++;true})
        assertEquals(0,writes)
        assertFalse(Cmd028ExactSettlement.commit({stopped},{error("stopped before resolver")}){writes++;true})
        stopped=false
        assertFalse(Cmd028ExactSettlement.commit({stopped},{false}){writes++;true})
        assertTrue(Cmd028ExactSettlement.commit({stopped},{true}){
            assertTrue(Thread.holdsLock(ReliableLedger));writes++;true
        })
        assertEquals(1,writes)
    }

    @Test fun genuineTwoReviewsAndThirdPendingStaySeparateFromNativeRecovery() {
        val d=File(System.getProperty("b18j.ads.archive"),"live-451-retry4-041101-1797361686")
        val log=d.resolve("app.log").readLines()
        val nine=log.indexOfFirst { it.contains("index=9 not_counted unchanged=8 originalUnconfirmedKept=true") }
        val twelve=log.indexOfFirst { it.contains("index=12 not_counted unchanged=11 originalUnconfirmedKept=true") }
        val third=log.indexOfLast { it.contains("refreshed=14->14") }
        assertTrue(nine>=0&&nine<twelve&&twelve<third)
        val evidence=d.resolve("terminal-1797362439").walkTopDown().single{it.name.endsWith("_15_result.txt")}
        assertTrue(evidence.useLines{it.first()}.contains("state=UNCONFIRMED, completed=false, reward=true"))
        val date="2026-12-16"
        fun original(child:String,index:Int,before:Int)=AdAttempt(child,date,index,1000L+index,
            state=AdState.UNCONFIRMED,rewardConfirmed=true,finishedAt=2000L,failureReason="completion_not_confirmed",
            officialBefore=before,dispatchPhase="DISPATCHED",adDepartureObserved=true,officialBinding="explicit replay input")
        val a=original("AD-first",9,8)
        val b=original("AD-second",12,11)
        val last=original("AD-third",15,14)
        val rows=listOf(a,b,last)
        val reviews=setOf(OfficialLoadFailurePolicy.key(a),OfficialLoadFailurePolicy.key(b))
        val age=OfficialLoadFailurePolicy.UNCOUNTED_MIN_AGE_MS
        assertFalse(OfficialLoadFailurePolicy.mayStartUncounted(rows,date,date,true,age,reviews,2))
        assertFalse(OfficialLoadFailurePolicy.mayReviewUncounted(rows,date,date,true,true,true,14,14,age,reviews,2))
        assertFalse(OfficialAdQuota.canReserve(14,14,true,false,rows))
        assertFalse(OfficialLoadFailurePolicy.canReserve(14,14,true,false,rows,reviews))
        val filtered=rows.filterNot { OfficialLoadFailurePolicy.key(it) in reviews }
        // Fresh direct evidence is simulated here; the real archived third read remained 14.
        assertTrue(OfficialAdRecoveryPolicy.recordedReceipt(filtered,date,date,15,true))
        assertFalse(OfficialAdRecoveryPolicy.recordedReceipt(filtered,date,date,15,false))
        assertFalse(OfficialAdRecoveryPolicy.recordedReceipt(filtered,date,date,14,true))
        assertFalse(OfficialAdRecoveryPolicy.recordedReceipt(filtered,date,date,16,true))
        assertEquals(Cmd028ExactSettlement.Route.QUOTA,Cmd028ExactSettlement.classify(14,25))
        assertEquals(Cmd028ExactSettlement.Route.HOLD,Cmd028ExactSettlement.classify(14,14))
        assertEquals(Cmd028ExactSettlement.Route.ORIGINAL_EXACT,Cmd028ExactSettlement.classify(14,15))
        assertEquals(Cmd028ExactSettlement.Route.HOLD,Cmd028ExactSettlement.classify(14,16))
        assertEquals(Cmd028ExactSettlement.Route.HOLD,Cmd028ExactSettlement.classify(14,13))
        assertEquals(AdState.UNCONFIRMED,last.state)
    }
    @Test fun cappedExitAfterContinuationRequiresItsCurrentSameWindowAndNoInterleavedStop(){
        val old=DailyAdInlineNavigation.Frame(DailyAdInlineNavigation.Page.ADS,42,15)
        val cap=old.copy(count=25)
        assertSame(cap,Cmd028ExactSettlement.quotaFrame(old,cap))
        assertNull(Cmd028ExactSettlement.quotaFrame(old,old))
        assertNull(Cmd028ExactSettlement.quotaFrame(old,cap.copy(window=43)))
        var published=0
        var stopped=false
        fun finish(current:DailyAdInlineNavigation.Frame?)=Cmd028ExactSettlement.commit({stopped},
            {Cmd028ExactSettlement.quotaFrame(old,current)!=null},{published++;true})
        assertFalse(finish(cap.copy(window=43)))
        stopped=true
        assertFalse(finish(cap))
        assertEquals(0,published)
        stopped=false
        assertTrue(finish(cap))
        assertEquals(1,published)
    }
    @Test fun passiveSettlementCannotInventADifferentOrMissingFreshPage(){
        val original=DailyAdInlineNavigation.Frame(DailyAdInlineNavigation.Page.ADS,42,14)
        assertNull(Cmd028ExactSettlement.bindRefresh(null,original))
        assertNull(Cmd028ExactSettlement.bindRefresh(14,null))
        assertNull(Cmd028ExactSettlement.bindRefresh(15,original))
        assertNull(Cmd028ExactSettlement.bindRefresh(14,original.copy(page=DailyAdInlineNavigation.Page.EARN)))
        val anchor=Cmd028ExactSettlement.bindRefresh(14,original)!!
        assertTrue(DailyAdInlineReview.sameWindow(anchor,original.copy(count=15)))
        assertFalse(DailyAdInlineReview.sameWindow(anchor,original.copy(window=43,count=15)))
    }
    @Test fun actualRefreshReadAndEvidenceHandoffCannotRebindEqualCountToAnotherWindow(){
        val a=DailyAdInlineNavigation.Frame(DailyAdInlineNavigation.Page.ADS,42,14)
        val b=a.copy(window=43)
        var current:DailyAdInlineNavigation.Frame?=a
        fun witness()=Cmd028ExactSettlement.RefreshWitness{current}
        val atCompletion=witness()
        repeat(4){atCompletion.sample(14)}
        current=b
        atCompletion.settled(14)
        assertNull(atCompletion.afterEvidence())
        current=a
        val afterCapture=witness()
        repeat(4){afterCapture.sample(14)}
        afterCapture.settled(14)
        current=b
        assertNull(afterCapture.afterEvidence())
        current=a
        val mixed=witness()
        mixed.sample(14)
        current=b
        mixed.sample(14)
        current=a
        repeat(3){mixed.sample(14)}
        mixed.settled(14)
        assertNull(mixed.afterEvidence())
        val same=witness()
        repeat(4){same.sample(14)}
        same.settled(14)
        assertSame(a,same.afterEvidence())
        current=null
        assertNull(same.afterEvidence())
    }
}