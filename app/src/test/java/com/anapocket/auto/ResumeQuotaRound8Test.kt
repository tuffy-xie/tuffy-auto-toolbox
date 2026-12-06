package com.anapocket.auto

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Codex review of A7 (608bdee): the 再開 account stays with the interruption that may own the prompt. */
class ResumeQuotaRound8Test {
    private val date="2026-12-06"
    private fun ad(i:Int,phase:String?,started:Long)=JSONObject().put("index",i).put("runId","r1").put("startedAt",started)
        .put("state","UNCONFIRMED").put("confirmed",false).put("initialJoin",false).apply{if(phase!=null)put("dispatchPhase",phase)}
    private fun row(vararg a:JSONObject)=JSONObject().put("key","CAR|a").put("date",date).put("cat","CAR")
        .put("state","AD_BUDGET_REACHED").put("boost",3).put("ads",JSONArray().apply{a.forEach{put(it)}})

    /**
     * Codex A7 chain: the old ad was settled by a read-only panel, a new ad was only reserved (never dispatched), the run
     * stopped with the old prompt left on screen. The reserved ad never opens a fresh account: the old count keeps going.
     */
    @Test fun aReservedNewAttemptNeverOpensAFreshAccount(){
        val r=row(ad(1,"DISPATCHED",1000L))
        for(n in 0 until 5){assertEquals(n+1,ResumeQuota.consume(r,n,false));ResumeQuota.markRestarted(r,false,n+1)}
        r.getJSONArray("ads").getJSONObject(0).put("officialNoGain",true)
        r.getJSONArray("ads").put(ad(2,"RESERVED",2000L))
        assertEquals(5,ResumeQuota.counted(r))
        assertNull("never a sixth tap through a reserved attempt",ResumeQuota.consume(r,5,false))
        // Once the new attempt may have gone out (ARMED: before the gesture), it is a new interruption with its own account.
        r.getJSONArray("ads").getJSONObject(1).put("dispatchPhase","ARMED")
        assertEquals(0,ResumeQuota.counted(r))
    }

    /** Codex A7 (6): a 5/5 written before its Max journal exists still owns the prompt; ROUTED ends it; old rows unchanged. */
    @Test fun aFiveOfFiveBeforeItsJournalOwnsThePrompt(){
        val five=row(ad(1,"DISPATCHED",1000L).put("confirmed",true)).put("joined",true).put("boost",5)
            .put("state","BOOST_MAX_CONFIRMED").put("maxFinalPending",true)
        assertTrue(ChallengeRecoveryPolicy.openInterruption(five,date){null})
        assertFalse(ChallengeRecoveryPolicy.openInterruption(five,date){"ROUTED"})
        five.remove("maxFinalPending")
        assertFalse("an older build's settled 5/5 row",ChallengeRecoveryPolicy.openInterruption(five,date){null})
    }
}
