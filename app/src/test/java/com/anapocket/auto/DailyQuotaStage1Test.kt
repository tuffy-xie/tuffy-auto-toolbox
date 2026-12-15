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

    @Test fun safeQuotaLeavesOldUnknownIntactAndNeverStartsAnotherAd() {
        val quota=DailyQuotaProof()
        assertTrue(quota.sample(7))
        quota.settled(24)
        assertFalse(quota.mayLeave(7,"NEW",date,rows,emptySet()))
        quota.settled(25)
        assertTrue(quota.mayLeave(7,"NEW",date,rows,emptySet()))
        assertFalse(quota.mayLeave(8,"NEW",date,rows,emptySet()))
        assertFalse(quota.mayLeave(7,"ORIGINAL",date,rows,emptySet()))
        assertFalse(quota.mayLeave(7,"NEW","2026-12-16",rows,emptySet()))
        assertEquals(AdState.UNCONFIRMED,sixth.state)
        assertFalse(p.canReserve(25,25,true,false,rows,setOf(p.key(sixth))))
    }

    @Test fun capReachedDuringAnOldReceiptReviewIsOnlyADailyCount() {
        val signal=DailyAdReceiptReviewCount.Companion
        assertEquals(DailyAdReceiptReviewCount.QUOTA_ONLY,signal.fromStableOfficial(25,23))
        assertEquals(DailyAdReceiptReviewCount.QUOTA_ONLY,signal.fromStableOfficial(25,24))
        assertEquals(DailyAdReceiptReviewCount.EXACT_ONE,signal.fromStableOfficial(6,5))
        assertEquals(DailyAdReceiptReviewCount.UNRESOLVED,signal.fromStableOfficial(5,5))
        assertEquals(DailyAdReceiptReviewCount.UNRESOLVED,signal.fromStableOfficial(7,5))
        assertEquals(DailyAdReceiptReviewCount.UNRESOLVED,signal.fromStableOfficial(26,25))
    }

    @Test fun controlledBatchIsNotBlockedOrDone() {
        val stage=DailyAdRoutineStage
        assertEquals("PARTIALLY_COMPLETED",stage.state(false,false,"","controlled_run_finished",true))
        assertEquals("LIMIT_REACHED",stage.state(true,false,"","official_limit",true))
        assertEquals("BLOCKED",stage.state(true,false,"official_limit_pending_review","official_limit",false))
        assertEquals("BLOCKED",stage.state(false,false,"","completion_not_confirmed",false))
        assertEquals("BLOCKED",stage.state(true,true,"","official_limit",true))
    }
}