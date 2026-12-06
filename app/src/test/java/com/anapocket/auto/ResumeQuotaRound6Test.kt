package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/**
 * Codex review A5 → A6: one 「再開する」 account per interruption, shared by the official loop, the Max final dialog and the
 * joined detail; the restart between two taps is proved on that account (across entries, runs and process kills); a stop
 * is never spent, never a set-aside; the close happens once, after five sent taps, and ends the interruption's ownership.
 */
class ResumeQuotaRound6Test {
    private fun ad(index:Int=1,started:Long=1000L)=JSONObject().put("index",index).put("runId","r1").put("startedAt",started)
        .put("state","UNCONFIRMED").put("confirmed",false).put("initialJoin",false)
    private fun row(key:String="CAR|a",vararg ads:JSONObject)=JSONObject().put("key",key).put("date","2026-12-06").put("cat","CAR")
        .put("state","AD_BUDGET_REACHED").put("boost",3).put("ads",JSONArray().apply{(if(ads.isEmpty())arrayOf(ad()) else ads).forEach{put(it)}})

    /** Official, Max and joined entries all count on the same account; the sixth is refused whoever asks. */
    @Test fun everyEntryCountsOnOneAccountAndNoneGetsASixth(){
        val r=row()
        var taps=0
        // Alternate the three entries; each restarts ANA after its tap (as the 02:30 rule requires).
        repeat(12){i->
            val n=ResumeQuota.consume(r,ResumeQuota.counted(r),false)
            if(n!=null){assertEquals(n,ResumeQuota.markSent(r,n));taps++
                assertTrue("entry $i: a second tap needs a restart first",ResumeQuota.needsRestart(r))
                assertNull(ResumeQuota.consume(r,ResumeQuota.counted(r),false))
                assertTrue(ResumeQuota.markRestarted(r,false))}
        }
        assertEquals(5,taps);assertEquals(5,ResumeQuota.counted(r));assertEquals(5,ResumeQuota.sent(r))
        assertTrue(ChallengeRecoveryPolicy.atResumeLimit(r))
        assertNull(ResumeQuota.consume(r,5,false))
    }

    /** The count is a compare-and-set: an entry that read an older count is refused (another entry tapped meanwhile). */
    @Test fun aStaleCountIsRefused(){
        val r=row()
        assertEquals(1,ResumeQuota.consume(r,0,false))
        ResumeQuota.markRestarted(r,false)
        assertNull(ResumeQuota.consume(r,0,false))
        assertEquals(2,ResumeQuota.consume(r,1,false))
    }

    /** A stop is never spent: no count, no restart record, no close intent. */
    @Test fun aStopSpendsNothing(){
        val r=row()
        assertNull(ResumeQuota.consume(r,0,true));assertEquals(0,ResumeQuota.counted(r));assertFalse(ResumeQuota.stored(r))
        ResumeQuota.consume(r,0,false)
        assertFalse(ResumeQuota.markRestarted(r,true));assertTrue(ResumeQuota.needsRestart(r))
        val five=row();repeat(5){ResumeQuota.consume(five,it,false);ResumeQuota.markSent(five,it+1);ResumeQuota.markRestarted(five,false)}
        assertFalse(ResumeQuota.markCloseIntent(five,true,false));assertFalse(ResumeQuota.closeIntent(five))
    }

    /** A kill after the count and before the restart record: the next entry (any run) must restart before it may tap. */
    @Test fun theRestartBetweenTapsSurvivesAProcessKill(){
        val r=row()
        ResumeQuota.consume(r,0,false);ResumeQuota.markSent(r,1)
        val reloaded=JSONObject(r.toString()) // what a new process reads from the ledger
        assertTrue(ResumeQuota.needsRestart(reloaded))
        assertNull(ResumeQuota.consume(reloaded,1,false))
        // The production loop restarts first and only then looks for the prompt.
        val p=QuotaPort(reloaded)
        assertEquals(ResumeEnd.RESOLVED,runBlocking{ResumeTapLoop.run(p)})
        assertEquals(listOf("restart","prompt","tap"),p.log.filter{it!="note"})
        assertEquals(2,ResumeQuota.counted(reloaded))
    }

    /** Legacy rows (older builds) seed the account from the attempt's own counters and the joined count still open. */
    @Test fun legacyCountersSeedTheAccount(){
        val r=row("CAR|a",ad().put("officialPromptResumeRequests",3).put("officialPromptResumeSentOrdinals",JSONArray().put(1).put(3)))
            .put("joinedPromptResumeRequests",1)
        assertEquals(4,ResumeQuota.counted(r));assertEquals(2,ResumeQuota.sent(r));assertFalse(ResumeQuota.stored(r))
        assertTrue(ResumeQuota.needsRestart(r)) // no restart was ever recorded by the old build: restart before the next tap
        // A legacy close intent is kept: never a second close.
        assertTrue(ResumeQuota.closeIntent(row("CAR|a",ad().put("resumeCloseIntent",true))))
    }

    /** A new attempt (another ad) is a new interruption; a settled one starts again from zero (unseeded). */
    @Test fun aNewAttemptOrASettleStartsANewAccount(){
        val r=row()
        repeat(2){ResumeQuota.consume(r,it,false);ResumeQuota.markRestarted(r,false)}
        assertEquals(2,ResumeQuota.counted(r))
        // Codex B15 install gate: the new attempt owns the prompt only once its ad was seen (otherwise ownership is unclear).
        r.getJSONArray("ads").put(ad(2,2000L).put("adDepartureObserved",true))
        assertEquals(0,ResumeQuota.counted(r));assertFalse(ResumeQuota.stored(r))
        assertEquals(1,ResumeQuota.consume(r,0,false))
        ResumeQuota.settle(r)
        // Codex review B8/A8 (P0): settling the attempt's result never reopens its quota (the same old prompt may be shown
        // again): the count and the restart gate stay on the same attempt.
        assertEquals(1,ResumeQuota.counted(r));assertTrue(ResumeQuota.needsRestart(r))
        // A settled account no longer makes this (confirmed) attempt an open interruption.
        r.getJSONArray("ads").getJSONObject(1).put("confirmed",true)
        assertFalse(ChallengeRecoveryPolicy.openInterruption(r))
    }

    /** A counted account is open even over a confirmed attempt (the Max final dialog) until it is settled or closed. */
    @Test fun aCountedAccountOwnsThePromptUntilSettledOrClosed(){
        val r=row("CAR|m",ad().put("confirmed",true)).put("state","BOOST_MAX_CONFIRMED")
        assertFalse(ChallengeRecoveryPolicy.openInterruption(r))
        ResumeQuota.consume(r,0,false)
        assertTrue(ChallengeRecoveryPolicy.openInterruption(r))
        assertTrue(ChallengeRecoveryPolicy.otherOpen(listOf(r,row("CAR|b",ad().put("confirmed",true))),"CAR|b"))
        ResumeQuota.settle(r);assertFalse(ChallengeRecoveryPolicy.openInterruption(r))
    }

    /** The close: five sent taps, no other owner, once; after its verified close the card owns nothing. */
    @Test fun theCloseIsOnceAndEndsOwnership(){
        val r=row()
        repeat(5){ResumeQuota.consume(r,it,false);ResumeQuota.markRestarted(r,false)}
        repeat(4){ResumeQuota.markSent(r,it+1)}
        assertFalse(ResumeQuota.markCloseIntent(r,false,false)) // counted five, sent four
        ResumeQuota.markSent(r,5)
        assertFalse(ResumeQuota.markCloseIntent(r,false,true))  // another card may own the prompt
        assertTrue(ResumeQuota.markCloseIntent(r,false,false))
        assertFalse(ResumeQuota.markCloseIntent(r,false,false)) // never twice
        assertTrue(ChallengeRecoveryPolicy.openInterruption(r))
        ResumeQuota.markClosed(r)
        assertTrue(ResumeQuota.closedAtLimit(r));assertFalse(ChallengeRecoveryPolicy.openInterruption(r))
        assertNull(ResumeQuota.consume(r,5,false))
    }

    /** Max held by quota hands ANA's prompt to the official recovery only for one sole open owner. */
    @Test fun theSoleOpenOwnerIsUniqueOrNone(){
        val a=row("CAR|a");val b=row("CAR|b")
        val done=row("CAR|c",ad().put("confirmed",true))
        assertEquals("CAR|a",ChallengeRecoveryPolicy.soleOpenOwner(listOf(a,done),"2026-12-06"))
        assertNull(ChallengeRecoveryPolicy.soleOpenOwner(listOf(a,b),"2026-12-06"))
        assertNull(ChallengeRecoveryPolicy.soleOpenOwner(listOf(done),"2026-12-06"))
    }

    /** Sent ordinals outside the counted range, or repeated, add nothing. */
    @Test fun sentOrdinalsAreDistinctAndCounted(){
        val r=row()
        ResumeQuota.consume(r,0,false)
        assertEquals(0,ResumeQuota.markSent(r,2));assertEquals(1,ResumeQuota.markSent(r,1));assertEquals(1,ResumeQuota.markSent(r,1))
    }

    private class QuotaPort(val r:JSONObject):ResumeTapPort {
        val log=mutableListOf<String>()
        override fun used()=ResumeQuota.counted(r)
        override fun otherOpen()=false
        override fun stopped()=false
        override fun needsRestart()=ResumeQuota.needsRestart(r)
        override suspend fun promptShown():Boolean{log+="prompt";return true}
        override fun consume(used:Int)=ResumeQuota.consume(r,used,false)!=null
        override suspend fun tapResume():ResumeTapResult{log+="tap";ResumeQuota.markSent(r,ResumeQuota.counted(r));return ResumeTapResult.SENT}
        override suspend fun resolved()=true
        override suspend fun restart():Boolean{log+="restart";return ResumeQuota.markRestarted(r,false)}
        override suspend fun setAside(restart:Boolean,why:String)=true
        override fun note(tag:String,detail:String){log+="note"}
    }
}
