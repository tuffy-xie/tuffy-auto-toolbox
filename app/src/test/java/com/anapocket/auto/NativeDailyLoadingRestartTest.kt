
package com.anapocket.auto

import org.junit.Assert.*
import org.junit.Test

class NativeDailyLoadingRestartTest {
    private val row=AdAttempt("AD-source","2026-12-09",1,100_000L,AdState.UNCONFIRMED,
        finishedAt=195_000L,failureReason=AdSignals.NATIVE_LOADING_TIMEOUT,officialBefore=0,
        dispatchPhase="DISPATCHED")
    @Test fun onlyFreshUnconfirmedNativeTimeoutIsARecoveryCandidate() {
        assertTrue(StalledAdRestartPolicy.nativeLoadingCandidate(row,215_000L))
        listOf(row.copy(dispatchPhase="ARMED"),row.copy(adDepartureObserved=true),
            row.copy(rewardConfirmed=true),row.copy(completed=true),row.copy(finishedAt=0),
            row.copy(officialBefore=25),row.copy(failureReason="ad_timeout_95s")).forEach{
            assertFalse(StalledAdRestartPolicy.nativeLoadingCandidate(it,215_000L))
        }
        assertFalse(StalledAdRestartPolicy.nativeLoadingCandidate(row,194_999L))
        assertFalse(StalledAdRestartPolicy.nativeLoadingCandidate(row,795_000L))
    }
    @Test fun sameIncidentSharesFenceAndNeverAllowsReplacement() {
        var committed=false
        fun claim()=StalledAdRestartPolicy.reserve(committed,if(committed)1 else 0){committed=true;true}
        assertTrue(claim())
        assertFalse(claim())
        assertFalse(OfficialLoadFailurePolicy.reviewable(row))
        assertFalse(OfficialLoadFailurePolicy.canReserve(0,0,true,false,listOf(row),setOf(OfficialLoadFailurePolicy.key(row))))
        assertFalse(OfficialLoadFailurePolicy.mayReviewBlank(listOf(row),row.date,row.date,0,true,false,2_000_000L,emptySet(),true))
    }
}

