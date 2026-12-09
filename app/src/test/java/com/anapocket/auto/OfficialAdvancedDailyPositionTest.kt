package com.anapocket.auto

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class OfficialAdvancedDailyPositionTest {
    private val day="2026-12-09"
    private val original=AdAttempt("AD-original",day,1,1000,AdState.UNCONFIRMED,
        finishedAt=2000,failureReason="ad_timeout_95s",officialBefore=0,dispatchPhase="DISPATCHED",
        dispatchArmedAt=1100,dispatchCompletedAt=1200,officialBinding=JSONObject()
            .put("source","ANA_native_daily_counter_v1").put("date",day).put("runId","AD-original")
            .put("index",1).put("startedAt",1000).put("officialBefore",0).toString())

    @Test fun rereadingTheOldPositionGivesNoPermissionButTheNewPositionDoes() {
        val rows=listOf(original)
        assertFalse(OfficialAdQuota.isPastUnresolvedPositions(rows,emptySet(),day,0))
        assertFalse(OfficialAdQuota.canReserve(1,0,true,false,rows))
        assertTrue(OfficialAdQuota.canReservePastUnresolvedPositions(rows,emptySet(),day,day,0,1,false))
        assertEquals(AdState.UNCONFIRMED,original.state)
        assertFalse(original.rewardConfirmed)
    }

    @Test fun oldUnknownRemainsSeparateWhileLaterOfficialPositionsProceed() {
        val later=AdAttempt("AD-next",day,2,3000,AdState.REWARD_CONFIRMED,true,true,4000,
            officialBefore=1,officialAfter=2)
        val rows=listOf(original,later)
        assertTrue(OfficialAdQuota.canReservePastUnresolvedPositions(rows,emptySet(),day,day,2,2,false))
        assertFalse(OfficialAdQuota.canReservePastUnresolvedPositions(rows,emptySet(),day,day,2,1,false))
        assertFalse(OfficialAdQuota.canReservePastUnresolvedPositions(rows,emptySet(),day,day,2,25,false))
        assertTrue(OfficialAdQuota.isComplete(25))
    }

    @Test fun anotherDevicesAdvanceIsRebasedOnlyAfterRefresh() {
        assertTrue(OfficialAdQuota.mayRebaseIdlePosition(10,11,11))
        assertTrue(OfficialAdQuota.mayRebaseIdlePosition(10,12,25))
        assertFalse(OfficialAdQuota.mayRebaseIdlePosition(10,11,10))
        assertFalse(OfficialAdQuota.mayRebaseIdlePosition(10,11,null))
        assertFalse(OfficialAdQuota.mayRebaseIdlePosition(10,10,11))
    }

    @Test fun anAmbiguousJumpAfterAViewingDoesNotBecomeAnIndividualReceipt() {
        val jump=original.copy(adDepartureObserved=true,rewardConfirmed=true,officialAfter=2,
            failureReason="counter_jump_ambiguous")
        assertFalse(OfficialAdQuota.isPastUnresolvedPositions(listOf(jump),emptySet(),day,1))
        assertTrue(OfficialAdQuota.canReservePastUnresolvedPositions(listOf(jump),emptySet(),day,day,0,2,false))
        assertEquals(AdState.UNCONFIRMED,jump.state)
        assertFalse(jump.completed)
    }

    @Test fun noDispatchForMissingBindingLiveAdOtherDayStopOrExhaustedBudget() {
        val invalid=listOf(original.copy(officialBinding=""),original.copy(adDepartureObserved=true),
            original.copy(finishedAt=0),original.copy(rewardConfirmed=true),original.copy(dispatchPhase="ARMED"),
            original.copy(officialBinding=original.officialBinding.replace("AD-original","different")))
        invalid.forEach{assertFalse(OfficialAdQuota.isPastUnresolvedPositions(listOf(it),emptySet(),day,1))}
        val rows=listOf(original)
        assertFalse(OfficialAdQuota.canReservePastUnresolvedPositions(rows,emptySet(),day,"2026-12-10",0,1,false))
        assertFalse(OfficialAdQuota.canReservePastUnresolvedPositions(rows,emptySet(),day,day,0,1,true))
        assertFalse(OfficialAdQuota.canReservePastUnresolvedPositions(rows,emptySet(),day,day,null,1,false))
        val full=rows+(2..25).map{AdAttempt("AD-later",day,it,3000,AdState.REWARD_CONFIRMED,true,true,4000)}
        assertFalse(OfficialAdQuota.canReservePastUnresolvedPositions(full,emptySet(),day,day,23,24,false))
    }
}
