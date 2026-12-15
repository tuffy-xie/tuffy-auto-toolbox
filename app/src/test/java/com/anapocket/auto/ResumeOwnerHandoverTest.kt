package com.anapocket.auto

import java.time.Instant
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ResumeOwnerHandoverTest {
    private val day="2026-12-16"
    private val t=Instant.parse("2026-12-15T13:41:00Z").toEpochMilli()
    private val observed=Instant.parse("2026-12-15T15:48:17Z").toEpochMilli()
    private val key="WALK|2km"
    private fun older()=JSONObject()
        .put("key",key).put("title","2km").put("date",day).put("cat","WALK")
        .put("reserveSource",ReserveDay.SOURCE).put("reserveRunDay","2026-12-15")
        .put("joined",true).put("boost",4).put("state","JOINED")
        .put("ads",JSONArray().put(JSONObject().put("runId","CH-older").put("index",7)
            .put("startedAt",t).put("finishedAt",t+30_000).put("initialJoin",false)
            .put("offeredBefore",300).put("dispatchPhase","DISPATCHED").put("adDepartureObserved",true).put("state","UNCONFIRMED")
            .put("officialBinding",OfficialChallengeBinding.reserve(OfficialChallengeIdentity(3959,1840273380,4),
                day,key,"CH-older",7,t,"TM-older",4,300,false,t))))
    @Test fun datedMaxProofAndUnknownOldAdDoNotCastContradictoryOwnerVotes() {
        val row=older()
        val proof=requireNotNull(ReserveHandoverMax.observation(row,day,
            OfficialChallengeIdentity(3959,1840273380,5),350,observed))
        row.put(ReserveHandoverMax.FIELD,proof.put("runId","RT-main"))
        assertTrue("MAX without proved route still votes",ChallengeRecoveryPolicy.openInterruption(row,day))
        assertTrue("Bare previous journal phase is not this observation route",ChallengeRecoveryPolicy.openInterruption(row,day) { "ROUTED" })
        assertTrue("Restored old MAX row remains eligible for owner-proof review",ReserveHandoverMax.needsOwnerRoute(row,day,null))
        assertFalse(ReserveHandoverMax.recordReturned(row,day,"RT-other",observed+1000))
        assertTrue(ReserveHandoverMax.recordReturned(row,day,"RT-main",observed+1000))
        assertFalse(ReserveHandoverMax.needsOwnerRoute(row,day,null))
        assertFalse("Handover predicate no longer votes",ReserveDay.mayOwnAnonymousResume(row,day))
        assertEquals("UNCONFIRMED",row.getJSONArray("ads").getJSONObject(0).getString("state"))
        assertFalse("Generic resume owners must not re-add stale #7 after exact same-participation MAX",
            ChallengeRecoveryPolicy.openInterruption(row,day))
        assertTrue(ChallengeRecoveryPolicy.openInterruption(row,day) { "HOLD" })
        assertNull(ReserveHandoverMax.verified(row,"2026-12-17"))
        row.getJSONArray("ads").getJSONObject(0).put("nativeRecoveryStartedAt",observed+2000)
        assertTrue("Work after the proof must still count",ChallengeRecoveryPolicy.openInterruption(row,day))
    }

    @Test fun closedCurrentMaxRechecksOldOwnerAndRetainsDurableUnknownWithoutReopeningMax()=kotlinx.coroutines.runBlocking {
        val row=older().put("state","UNCONFIRMED")
        row.put(ReserveHandoverMax.FIELD,requireNotNull(ReserveHandoverMax.observation(row,day,
            OfficialChallengeIdentity(3959,1840273380,5),350,observed)).put("runId","RT-main"))
        val oldAds=row.getJSONArray("ads").toString()
        val current=JSONObject().put("key","WALK|4km").put("date",day).put("state","BOOST_MAX_CONFIRMED")
        val rows=listOf(row,current)
        val events=mutableListOf<String>()
        assertTrue(ChallengeRecoveryPolicy.otherOpen(rows,"WALK|4km",day))
        assertTrue(ChallengeRecoveryPolicy.closedListBlockedByRow(row,day,null))
        suspend fun transition(cleanAfter:Boolean)=ChallengeRecoveryPolicy.persistClosedListWithReview(
            {true},{events.add("commit");!ChallengeRecoveryPolicy.otherOpen(rows,"WALK|4km",day)&&
                !ChallengeRecoveryPolicy.closedListBlockedByRow(row,day,null)},
            {events.add("review");assertEquals(listOf(row),ChallengeRecoveryPolicy.legacyOwnerReviewAfterClosedMax(rows,"WALK|4km",day){null});
                ReserveHandoverMax.recordReturned(row,day,"RT-main",observed+1000)},
            {events.add("fresh");cleanAfter})
        assertFalse(transition(false))
        assertEquals(listOf("commit","review","fresh"),events)
        row.getJSONObject(ReserveHandoverMax.FIELD).remove("routedAt")
        events.clear()
        assertTrue(transition(true))
        assertEquals(listOf("commit","review","fresh","commit"),events)
        assertEquals(oldAds,row.getJSONArray("ads").toString())
        row.getJSONArray("ads").getJSONObject(0).put("nativeRecoveryStartedAt",observed+2000)
        assertTrue(ChallengeRecoveryPolicy.otherOpen(rows,"WALK|4km",day))
        assertTrue(ChallengeRecoveryPolicy.closedListBlockedByRow(row,day,null))
        val active=JSONObject().put("key","BIKE|1km").put("date",day).put("state","AD_OPENING")
        assertTrue(ChallengeRecoveryPolicy.legacyOwnerReviewAfterClosedMax(rows+active,"WALK|4km",day){null}.isEmpty())
    }

    @Test fun participantAuditMustExplicitlyLeaveParticipatingBeforeClosureCanBeRetried()=kotlinx.coroutines.runBlocking {
        var current=ChallengeRecoveryPolicy.PostOwnerAuditPage.READY
        var persisted=false
        val events=mutableListOf<String>()
        val passed=ChallengeRecoveryPolicy.persistClosedListWithReview(
            {current==ChallengeRecoveryPolicy.PostOwnerAuditPage.READY},
            { events.add("commit"); persisted },
            {
                current=ChallengeRecoveryPolicy.PostOwnerAuditPage.PARTICIPATING
                events.add("audit")
                ChallengeRecoveryPolicy.returnFromOwnerAudit({current},
                    {events.add("joinable");current=ChallengeRecoveryPolicy.PostOwnerAuditPage.JOINABLE_OTHER_DAY;true},
                    {events.add("today");current=ChallengeRecoveryPolicy.PostOwnerAuditPage.READY;persisted=true;true})
            },{events.add("reproved");current==ChallengeRecoveryPolicy.PostOwnerAuditPage.READY})
        assertTrue(passed)
        assertEquals(listOf("commit","audit","joinable","today","reproved","commit"),events)

        current=ChallengeRecoveryPolicy.PostOwnerAuditPage.PARTICIPATING
        assertFalse(ChallengeRecoveryPolicy.returnFromOwnerAudit({current},{true},{error("today must not be touched")}))
        current=ChallengeRecoveryPolicy.PostOwnerAuditPage.UNKNOWN
        assertFalse(ChallengeRecoveryPolicy.returnFromOwnerAudit({current},{error("no tab click")},{error("no date click")}))
    }

    @Test fun parkedZeroTapLegacyAttemptNeedsItsOwnAdvancedPanel() {
        val keyCurrent="WALK|4km"
        val current=JSONObject().put("key",keyCurrent).put("date",day).put("joined",true).put("boost",1)
            .put("state","AD_BUDGET_REACHED")
        val start=observed+120_000
        val ad=JSONObject().put("runId","CH-fresh").put("index",3).put("startedAt",start)
            .put("offeredBefore",100).put("adDepartureObserved",true).put("state","UNCONFIRMED")
            .put("dispatchPhase","DISPATCHED").put("resumeAbandoned",true)
            .put("resumeAbandonReason","prompt_may_belong_to_another_open_interruption").put("previousFailure","ad_timeout_95s")
            .put("officialBinding",OfficialChallengeBinding.reserve(OfficialChallengeIdentity(3957,1840424881,1),
                day,keyCurrent,"CH-fresh",3,start,"RT-main",1,100,false,start))
        current.put("ads",JSONArray().put(JSONObject().put("confirmed",true)).put(JSONObject().put("confirmed",true)).put(ad))
        val right=OfficialChallengeIdentity(3957,1840424881,2)
        assertEquals(current,ChallengeRecoveryPolicy.deferredAdvancedOwner(listOf(current),day,right))
        assertNull(ChallengeRecoveryPolicy.deferredAdvancedOwner(listOf(current),day,null))
        assertNull(ChallengeRecoveryPolicy.deferredAdvancedOwner(listOf(current),day,right.copy(participationId=99)))
        assertNull(ChallengeRecoveryPolicy.deferredAdvancedOwner(listOf(current),day,right.copy(boostCount=1)))
        assertNull(ChallengeRecoveryPolicy.deferredAdvancedOwner(listOf(current,current),day,right))
        ad.put("officialPromptResumeRequests",5)
        assertNull(ChallengeRecoveryPolicy.deferredAdvancedOwner(listOf(current),day,right))
        ad.remove("officialPromptResumeRequests");ad.put("resumeCloseIntent",true)
        assertNull(ChallengeRecoveryPolicy.deferredAdvancedOwner(listOf(current),day,right))
    }

    @Test fun removingOldVoteCannotAlterCurrentAttemptOrItsBudget() {
        val older=older()
        val proof=requireNotNull(ReserveHandoverMax.observation(older,day,
            OfficialChallengeIdentity(3959,1840273380,5),350,observed))
        older.put(ReserveHandoverMax.FIELD,proof.put("runId","RT-main"))
        assertTrue(ReserveHandoverMax.recordReturned(older,day,"RT-main",observed+1000))
        val current=JSONObject().put("key","WALK|4km").put("date",day).put("joined",true).put("boost",1)
            .put("ads",JSONArray().put(JSONObject().put("runId","CH-fresh").put("index",3)
                .put("startedAt",observed+120_000).put("state","UNCONFIRMED").put("dispatchPhase","DISPATCHED")))
        val before=older.getJSONArray("ads").toString()
        assertEquals("WALK|4km",ChallengeRecoveryPolicy.soleOpenOwner(listOf(older,current),day))
        assertEquals(0,ResumeQuota.counted(current))
        assertEquals(before,older.getJSONArray("ads").toString())
    }
}
