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