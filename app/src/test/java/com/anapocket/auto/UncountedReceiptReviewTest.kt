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

    @Test fun onlyAReceiptTheCounterNeverTookIsThisKind() {
        assertTrue(P.receiptUncounted(uncounted(8,7)))
        assertFalse(P.receiptUncounted(uncounted(8,7).copy(rewardConfirmed=false)))           // no receipt: the 30-min quiet return
        assertFalse(P.receiptUncounted(uncounted(8,7).copy(failureReason="ad_timeout_95s")))
        assertFalse(P.receiptUncounted(uncounted(8,7).copy(adDepartureObserved=false)))
        assertFalse(P.receiptUncounted(good(8,7)))
        assertFalse(P.quietReturn(uncounted(8,7)))                                              // the two kinds never overlap
    }
}
