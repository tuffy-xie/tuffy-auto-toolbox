package com.anapocket.auto

import org.junit.Assert.*
import org.junit.Test

class DailyQuotaStage1Test {
    private val date="2026-12-15"
    private val p=OfficialLoadFailurePolicy
    private val prior=(1..5).map{n->
        AdAttempt("ORIGINAL",date,n,n.toLong(),AdState.REWARD_CONFIRMED,true,true,100,
            officialBefore=n-1,officialAfter=n)
    }
    private val sixth=AdAttempt("ORIGINAL",date,6,20,AdState.UNCONFIRMED,false,true,200,
        failureReason="completion_not_confirmed",officialBefore=5,dispatchPhase="DISPATCHED",
        dispatchCompletedAt=25,adDepartureObserved=true,officialBinding="bound")
    private val rows=prior+sixth

    @Test fun freshFiveDoesNotCreditOrReplayOriginal() {
        assertFalse(OfficialAdRecoveryPolicy.recordedReceipt(rows,date,date,5,true))
        assertFalse(p.canReserve(5,5,true,false,rows,emptySet()))
        val age=p.UNCOUNTED_MIN_AGE_MS
        assertFalse(p.mayReviewUncounted(rows,date,date,true,true,true,5,null,age,emptySet(),0))
        assertTrue(p.mayReviewUncounted(rows,date,date,true,true,true,5,5,age,emptySet(),0))
        val reviewed=setOf(p.key(sixth))
        assertTrue(p.canReserve(5,5,true,false,rows,reviewed))
        assertEquals(AdState.UNCONFIRMED,rows.last().state)
        assertFalse(rows.last().completed)
    }

    @Test fun freshSixNeedsTheSameDayAndBoundReceipt() {
        assertTrue(OfficialAdRecoveryPolicy.recordedReceipt(rows,date,date,6,true))
        assertFalse(OfficialAdRecoveryPolicy.recordedReceipt(rows,date,date,6,false))
        assertFalse(OfficialAdRecoveryPolicy.recordedReceipt(rows,date,"2026-12-16",6,true))
        assertFalse(OfficialAdRecoveryPolicy.recordedReceipt(rows,date,date,7,true))
    }
}
