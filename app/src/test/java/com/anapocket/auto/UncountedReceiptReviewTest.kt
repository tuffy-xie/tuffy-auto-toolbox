package com.anapocket.auto
import org.junit.Assert.*
import org.junit.Test

/** 11/24 #9 (8/25 for 17 hours) and 11/25 #8 (7/25): receipt seen, official counter unchanged; user-approved 11/25. */
class UncountedReceiptReviewTest {
    private val date="2026-11-25"
    private val P=OfficialLoadFailurePolicy
    private fun good(i:Int,before:Int)=AdAttempt("r",date,i,i.toLong(),AdState.REWARD_CONFIRMED,true,true,100,officialBefore=before,officialAfter=before+1)
    private fun uncounted(i:Int,before:Int)=AdAttempt("r",date,i,i.toLong(),AdState.UNCONFIRMED,false,true,100,"completion_not_confirmed",before,
        dispatchPhase="DISPATCHED",adDepartureObserved=true)
    private val day=(1..7).map{good(it,it-1)}+uncounted(8,7)
    private val old=P.UNCOUNTED_MIN_AGE_MS

    @Test fun onlyAReceiptTheCounterNeverTookIsThisKind() {
        assertTrue(P.receiptUncounted(uncounted(8,7)))
        assertFalse(P.receiptUncounted(uncounted(8,7).copy(rewardConfirmed=false)))           // no receipt: the 30-min quiet return
        assertFalse(P.receiptUncounted(uncounted(8,7).copy(failureReason="ad_timeout_95s")))
        assertFalse(P.receiptUncounted(uncounted(8,7).copy(adDepartureObserved=false)))
        assertFalse(P.receiptUncounted(good(8,7)))
        assertFalse(P.quietReturn(uncounted(8,7)))                                              // the two kinds never overlap
        assertTrue(P.reviewable(uncounted(8,7)))
    }
    /** 11/25 08:58: #8 reviewed at 7, then #9's own receipt and the counter 7 -> 9. */
    private fun jumped(i:Int,before:Int)=AdAttempt("s",date,i,i.toLong(),AdState.UNCONFIRMED,false,true,100,"counter_jump_ambiguous",before,before+2,
        dispatchPhase="DISPATCHED",adDepartureObserved=true)
}
