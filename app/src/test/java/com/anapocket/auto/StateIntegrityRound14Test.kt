package com.anapocket.auto

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Codex B16 install gate (1)–(3), local synthetic states only. */
class StateIntegrityRound14Test {
    private val today="2026-12-06"
    private val key="CAR|車、電車、モノレールで80km移動しよう！"
    private fun j(vararg rows:JSONObject)=JSONArray().apply{rows.forEach{put(it)}}
    private fun out(o:String,reason:String="")=JSONObject().put("key","CAR|x").put("cat","CAR").put("meters",80000).put("outcome",o).put("reason",reason)

    /** (1) The final recheck's still_joinable re-record keeps the unbound mark: a JOINED after it still cannot close it. */
    @Test fun anOpenReRecordKeepsTheUnboundMark(){
        val fail=out("LOCAL_FAILURE","open_failed").put(PreviousPendingPolicy.INSTANCE_UNBOUND,true)
        val again=out("UNCERTAIN","column_recheck_still_joinable_PENDING")
        val open=PreviousPendingPolicy.open(j(fail,again,out("JOINED")))
        assertEquals(listOf("UNCERTAIN"),open.map{it.optString("outcome")})
        assertTrue(open.single().optBoolean(PreviousPendingPolicy.INSTANCE_UNBOUND))
        assertFalse(again.has(PreviousPendingPolicy.INSTANCE_UNBOUND))   // the journal itself is never mutated
    }

    /** (1) Carried into the next run's journal and re-recorded there as absent_unverified: the mark survives both steps. */
    @Test fun theMarkSurvivesTheCrossRunCarry(){
        val fail=out("LOCAL_FAILURE","open_failed").put(PreviousPendingPolicy.INSTANCE_UNBOUND,true)
        val carried=PreviousPendingPolicy.open(j(fail)).map{JSONObject(it.toString()).put("carriedFromRun","CH1")}
        val next=j(*carried.toTypedArray(),out("UNCERTAIN","absent_from_fresh_joinable_list_state_unverified"),out("JOINED","ledger_joined_or_max_observed"))
        assertEquals(1,PreviousPendingPolicy.open(next).size)
        assertTrue(PreviousPendingPolicy.open(next).single().optBoolean(PreviousPendingPolicy.INSTANCE_UNBOUND))
    }

    /** (1) Without the mark the existing rule is unchanged: a JOINED closes the open row. */
    @Test fun aBoundOpenRowIsStillClosedByJoined(){
        assertTrue(PreviousPendingPolicy.open(j(out("UNCERTAIN","submitted"),out("UNCERTAIN","column_recheck_still_joinable_PENDING"),out("JOINED"))).isEmpty())
    }

    /** (3) A Boost isolated read-only with an UNKNOWN receipt stays a possible owner of ANA's anonymous prompt. */
    @Test fun anIsolatedUnknownBoostStillMayOwnThePrompt(){
        val ad=JSONObject().put("runId","CH1").put("index",2).put("initialJoin",false).put("startedAt",2000L).put("state","UNCONFIRMED")
            .put("confirmed",false).put("dispatchPhase","DISPATCHED").put("adDepartureObserved",true)
        val first=JSONObject().put("runId","CH1").put("index",1).put("initialJoin",true).put("startedAt",1000L).put("state","REWARD_CONFIRMED").put("confirmed",true)
        val a=JSONObject().put("key",key).put("date",today).put("cat","CAR").put("joined",true).put("boost",1).put("state","UNCONFIRMED")
            .put("ads",JSONArray().put(first).put(ad))
        val b=SubmittedUnknownIsolation.binding(a)!!
        a.put("submittedUnknownIsolation",JSONObject().put("date",today).put("key",key).put("runId",b.run).put("startedAt",b.startedAt)
            .put("index",b.index).put("count",b.count).put("observedAt",b.startedAt+1).put("officialKey",key)
            .put("kind",SubmittedUnknownIsolationPolicy.KIND).put("receiptState","UNKNOWN"))
        assertTrue(SubmittedUnknownIsolation.isolated(a,today))
        assertFalse(PendingInitialJoinStore.isolated(a,today))
        assertTrue(ChallengeRecoveryPolicy.openInterruption(a,today))
        val other=JSONObject().put("key","CAR|other").put("date",today).put("state","JOINED").put("ads",JSONArray())
        // Card B never takes the anonymous prompt while A is unresolved: the prompt has no sole owner other than A.
        assertTrue(ChallengeRecoveryPolicy.otherOpen(listOf(a,other),"CAR|other",today))
        assertEquals(key,ChallengeRecoveryPolicy.soleOpenOwner(listOf(a,other),today))
        // Once A's receipt is known, it owns nothing any more.
        ad.put("confirmed",true)
        assertFalse(ChallengeRecoveryPolicy.openInterruption(a,today))
    }

    /** (2) A missing dispatch phase (older rows) is not proof that nothing went out: still unclear. */
    @Test fun aMissingPhaseIsNotProofOfNoDispatch(){
        val older=JSONObject().put("runId","CH1").put("index",1).put("startedAt",1000L).put("dispatchPhase","DISPATCHED").put("adDepartureObserved",true).put("officialPromptResumeRequests",1)
        val newer=JSONObject().put("runId","CH1").put("index",2).put("startedAt",2000L)
        val r=JSONObject().put("key",key).put("ads",JSONArray().put(older).put(newer))
        assertTrue(ResumeQuota.ownershipUnclear(r))
        assertNull(ResumeQuota.consume(r,0,false))
    }
}
