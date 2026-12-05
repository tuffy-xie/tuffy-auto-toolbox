package com.anapocket.auto

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Codex review A6 → A7: ownership from the same interruption's evidence; the restart covers only the taps before it. */
class ResumeQuotaRound7Test {
    private val date="2026-12-06"
    private fun ad(phase:String?)=JSONObject().put("index",1).put("runId","r1").put("startedAt",1000L).put("state","UNCONFIRMED")
        .put("confirmed",false).put("initialJoin",false).apply{if(phase!=null)put("dispatchPhase",phase)}
    private fun row(key:String,a:JSONObject)=JSONObject().put("key",key).put("date",date).put("cat","CAR")
        .put("state","AD_BUDGET_REACHED").put("boost",3).put("ads",JSONArray().put(a))

    /** ARMED is written before the gesture: it may have gone out, so it owns the prompt; only RESERVED proves nothing went out. */
    @Test fun onlyReservedProvesNothingWasDispatched(){
        assertTrue(ChallengeRecoveryPolicy.openInterruption(row("CAR|a",ad("ARMED")),date))
        assertTrue(ChallengeRecoveryPolicy.openInterruption(row("CAR|a",ad("DISPATCHED")),date))
        assertTrue(ChallengeRecoveryPolicy.openInterruption(row("CAR|a",ad(null)),date))
        assertFalse(ChallengeRecoveryPolicy.openInterruption(row("CAR|a",ad("RESERVED")),date))
        assertTrue(ChallengeRecoveryPolicy.openInterruption(row("CAR|a",ad("RESERVED").put("adDepartureObserved",true)),date))
    }

    /** A settled or closed account of this attempt ends it; the older joined counters never reopen it. */
    @Test fun anEndedAccountIsNotReopenedByOlderFields(){
        val r=row("CAR|j",ad("DISPATCHED").put("confirmed",true)).put("state","JOINED").put("joinedPromptResumeRequests",2)
        assertTrue(ChallengeRecoveryPolicy.openInterruption(r)) // older build: open by its joined count
        ResumeQuota.consume(r,ResumeQuota.counted(r),false);ResumeQuota.settle(r)
        assertTrue(ResumeQuota.ended(r))
        assertFalse(ChallengeRecoveryPolicy.openInterruption(r))
    }

    /** A today 5/5 with no max journal yet owns the prompt until routed, unless the row records the max as settled. */
    @Test fun aFiveOfFiveWithoutJournalStillOwnsThePrompt(){
        val five=row("CAR|m",ad("DISPATCHED").put("confirmed",true)).put("joined",true).put("boost",5).put("state","JOINED")
        assertTrue(ChallengeRecoveryPolicy.openInterruption(five,date){null})
        assertFalse(ChallengeRecoveryPolicy.openInterruption(five,date){"ROUTED"})
        assertTrue(ChallengeRecoveryPolicy.openInterruption(five,date){"FAILED"})
        five.put("state","BOOST_MAX_CONFIRMED")
        assertFalse(ChallengeRecoveryPolicy.openInterruption(five,date){null})
    }

    /** The restart record covers the taps counted before the restart began, never one counted meanwhile. */
    @Test fun theRestartCoversOnlyTheTapsBeforeIt(){
        val r=row("CAR|a",ad("DISPATCHED"))
        ResumeQuota.consume(r,0,false)
        val covers=ResumeQuota.counted(r) // 1, read before the restart
        // Another entry counted tap 2 while ANA restarted (it had its own restart before it).
        ResumeQuota.markRestarted(r,false,1);ResumeQuota.consume(r,1,false)
        assertTrue(ResumeQuota.markRestarted(r,false,covers))
        assertTrue("tap 2 still needs its own restart",ResumeQuota.needsRestart(r))
        assertNull(ResumeQuota.consume(r,2,false))
    }
}
