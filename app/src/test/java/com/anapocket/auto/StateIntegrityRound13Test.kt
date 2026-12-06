package com.anapocket.auto

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Codex review B10–B14 P0 (ARMED new anchor), local synthetic states only. */
class StateIntegrityRound13Test {
    private fun ad(i:Int,phase:String,departed:Boolean,taps:Int=0)=JSONObject().put("runId","CH1").put("index",i).put("startedAt",1000L+i)
        .put("dispatchPhase",phase).put("adDepartureObserved",departed).put("officialPromptResumeRequests",taps)
    private fun row(vararg ads:JSONObject)=JSONObject().put("key","CAR|80km").put("ads",JSONArray().apply{ads.forEach{put(it)}})

    /** A used two taps; B is ARMED (gesture unknown), its ad never seen: A's prompt may still be on screen. No tap, no close. */
    @Test fun anArmedNewAttemptNeverTapsAnOlderPrompt(){
        val a=ad(1,"DISPATCHED",true);val r=row(a)
        assertEquals(1,ResumeQuota.consume(r,0,false));ResumeQuota.markSent(r,1);ResumeQuota.markRestarted(r,false)
        assertEquals(2,ResumeQuota.consume(r,1,false));ResumeQuota.markSent(r,2);ResumeQuota.markRestarted(r,false)
        r.getJSONArray("ads").put(ad(2,"ARMED",false))
        assertTrue(ResumeQuota.ownershipUnclear(r))
        assertNull(ResumeQuota.consume(r,0,false))          // B's fresh zero count is refused
        assertNull(ResumeQuota.consume(r,2,false))          // and so is A's count
        assertFalse(ResumeQuota.markCloseIntent(r,false,false))
    }

    /** Once B is dispatched or its ad was seen, B owns the prompt (a new interruption): its own account starts at zero. */
    @Test fun aDispatchedOrSeenNewAttemptOwnsThePrompt(){
        for(b in listOf(ad(2,"DISPATCHED",false),ad(2,"ARMED",true))){
            val r=row(ad(1,"DISPATCHED",true))
            ResumeQuota.consume(r,0,false);ResumeQuota.markSent(r,1);ResumeQuota.markRestarted(r,false)
            r.getJSONArray("ads").put(b)
            assertFalse(ResumeQuota.ownershipUnclear(r))
            assertEquals(1,ResumeQuota.consume(r,0,false))
        }
    }

    /** Nothing tapped before: an ARMED newest attempt is not ambiguous (any tap is the first on either account). */
    @Test fun noEarlierTapNoAmbiguity(){
        val r=row(ad(1,"DISPATCHED",true),ad(2,"ARMED",false))
        assertFalse(ResumeQuota.ownershipUnclear(r))
        assertEquals(1,ResumeQuota.consume(r,0,false))
    }

    /** Accounts from earlier builds (per-ad counts, joined taps) count as earlier taps too. */
    @Test fun legacyCountsAlsoMakeItUnclear(){
        assertTrue(ResumeQuota.ownershipUnclear(row(ad(1,"DISPATCHED",true,taps=1),ad(2,"ARMED",false))))
        val joined=row(ad(1,"DISPATCHED",true),ad(2,"ARMED",false)).put("joinedPromptResumeRequests",1)
        assertTrue(ResumeQuota.ownershipUnclear(joined))
        assertFalse(ResumeQuota.ownershipUnclear(joined.put("joinedPromptResumeSettled",1)))
    }

    /** A reserved-only newest attempt (never dispatched) is skipped as before: the old account keeps counting. */
    @Test fun aReservedOnlyAttemptKeepsTheOldAccount(){
        val r=row(ad(1,"DISPATCHED",true))
        ResumeQuota.consume(r,0,false);ResumeQuota.markSent(r,1);ResumeQuota.markRestarted(r,false)
        r.getJSONArray("ads").put(ad(2,"RESERVED",false))
        assertFalse(ResumeQuota.ownershipUnclear(r))
        assertEquals(2,ResumeQuota.consume(r,1,false))
    }
}
