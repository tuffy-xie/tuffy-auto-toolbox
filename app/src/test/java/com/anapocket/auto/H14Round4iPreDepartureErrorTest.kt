package com.anapocket.auto

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/**
 * 12/05 01:47 CAR 90km: the first-join tap was dispatched, ANA showed its error dialog 0.4 s later and no ad window opened.
 * The row could not be isolated (departure never observed), so every retry stopped for review and the day never finished.
 */
class H14Round4iPreDepartureErrorTest {
    private val today="2026-12-05"
    private val key="CAR|車、電車、モノレールで90km移動しよう！"
    private val run="CH1470589a-904c-4a7c-9a21-1f29542f5c79"
    private val started=1796402854994L
    private val dispatched=1796402855129L
    private val finished=1796402855524L

    /** The row as saved on the phone (fault folder CH244f5883…, 03:00:45). */
    private fun row(ad:JSONObject.()->Unit={}):JSONObject {
        val a=JSONObject().put("runId",run).put("index",1).put("initialJoin",true).put("startedAt",started).put("state","FAILED")
            .put("confirmed",false).put("dispatchPhase","DISPATCHED").put("expectedJoinReward",50)
            .put("dispatchArmedAt",1796402855048L).put("dispatchCompletedAt",dispatched).put("finishedAt",finished)
            .put("reason","official_error_dialog").put("afterSerial",-1)
        a.ad()
        return JSONObject().put("key",key).put("date",today).put("cat","CAR").put("title","車、電車、モノレールで90km移動しよう！")
            .put("meters",90000).put("runId",run).put("joined",false).put("boost",0).put("state","UNCONFIRMED")
            .put("ads",JSONArray().put(a)).put("error","official_error_dialog")
    }
    private fun pre(initial:Boolean=true,state:String="FAILED",reason:String="official_error_dialog",departed:Boolean=false,
        dispatch:Long=dispatched,end:Long=finished)=SubmittedUnknownIsolationPolicy.preDepartureError(initial,state,reason,departed,dispatch,end)
    private fun absent(r:JSONObject,clean:Boolean=true,stable:Long=15_000,daily:Boolean=false):Boolean {
        val a=SubmittedUnknownIsolation.binding(r)!!;val last=r.getJSONArray("ads").getJSONObject(0)
        return SubmittedUnknownIsolationPolicy.mayIsolateAbsent(a,today,last.optBoolean("initialJoin"),last.optString("reason")?:"",clean,stable,daily)
    }

    @Test fun theRecordedRowIsAnErrorBeforeAnyAdWindow(){
        val a=SubmittedUnknownIsolation.binding(row())!!
        assertTrue(a.preDepartureError);assertFalse(a.departed);assertEquals(1,a.pendingPerTask)
    }
    @Test fun onlyThatExactShape(){
        assertTrue(pre())
        assertFalse(pre(initial=false))
        assertFalse(pre(state="UNCONFIRMED"))
        assertFalse(pre(reason="ad_timeout_95s"))
        assertFalse(pre(departed=true))
        assertFalse(pre(dispatch=0L))
        assertFalse(pre(end=dispatched-1))
        assertTrue(pre(end=dispatched+5_000))
        assertFalse(pre(end=dispatched+5_001))
    }
    @Test fun absentFromParticipatingIsSetAside(){
        assertTrue(absent(row()))
        assertFalse(absent(row(),clean=false));assertFalse(absent(row(),stable=14_999));assertFalse(absent(row(),daily=true))
    }
    @Test fun anErrorAfterTheAdOpenedOrTooLateStaysForReview(){
        assertFalse(absent(row{put("finishedAt",dispatched+6_000)}))
        assertFalse(absent(row{put("state","UNCONFIRMED")}))
        assertFalse(absent(row{put("initialJoin",false)}))
        assertFalse(absent(row{put("dispatchPhase","ARMED")}))
        assertFalse(absent(row{put("confirmed",true)}))
    }
    @Test fun earlierRulesAreUnchanged(){
        val a=SubmittedUnknown(today,key,run,started,1,1,false,false,"DISPATCHED",1)
        assertFalse(SubmittedUnknownIsolationPolicy.mayIsolateAbsent(a,today,true,"official_error_dialog",true,15_000,false))
        assertFalse(SubmittedUnknownIsolationPolicy.mayIsolateAbsent(a,today,true,"ad_timeout_95s",true,15_000,false))
        assertTrue(SubmittedUnknownIsolationPolicy.mayIsolateAbsent(a.copy(departed=true),today,true,"ad_timeout_95s",true,15_000,false))
    }
    /** After the absent proof the existing single re-join applies, and only once. */
    @Test fun theIsolatedRowGetsTheOneApprovedRejoin(){
        val r=row();val a=SubmittedUnknownIsolation.binding(r)!!
        r.put("submittedUnknownIsolation",JSONObject().put("date",today).put("key",key).put("runId",run).put("startedAt",started)
            .put("index",1).put("count",1).put("observedAt",started+1).put("officialKey",key)
            .put("kind",SubmittedUnknownIsolationPolicy.KIND_ABSENT).put("receiptState","UNKNOWN"))
        assertTrue(SubmittedUnknownIsolation.isolated(r,today))
        assertTrue(PendingInitialJoinStore.isolated(r,today))
        assertFalse(InitialRejoinPolicy.mayRejoin(r,today,false))
        assertTrue(InitialRejoinPolicy.mayRejoin(r,today,true))
        val again=InitialRejoinPolicy.prepare(r,"CHnext",started+2)
        assertFalse(InitialRejoinPolicy.mayRejoin(again,today,true))
        assertFalse(ChallengeStore.unconfirmedAd(again))
        assertEquals(a.key,again.optString("key"))
    }
}
