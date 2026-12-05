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

    private fun ad(index:Int=1,runId:String=run,start:Long=started,dispatch:Long=dispatched,end:Long=finished)=
        JSONObject().put("runId",runId).put("index",index).put("initialJoin",true).put("startedAt",start).put("state","FAILED")
            .put("confirmed",false).put("dispatchPhase","DISPATCHED").put("expectedJoinReward",50)
            .put("dispatchArmedAt",dispatch-81).put("dispatchCompletedAt",dispatch).put("finishedAt",end)
            .put("reason","official_error_dialog").put("afterSerial",-1)
    /** The row as saved on the phone (fault folder CH244f5883…, 03:00:45). */
    private fun row(change:JSONObject.()->Unit={}):JSONObject {
        val a=ad();a.change()
        return JSONObject().put("key",key).put("date",today).put("cat","CAR").put("title","車、電車、モノレールで90km移動しよう！")
            .put("meters",90000).put("runId",run).put("joined",false).put("boost",0).put("state","UNCONFIRMED")
            .put("ads",JSONArray().put(a)).put("error","official_error_dialog")
    }
    private fun pre(initial:Boolean=true,state:String="FAILED",reason:String="official_error_dialog",departed:Boolean=false,
        dispatch:Long=dispatched,end:Long=finished)=SubmittedUnknownIsolationPolicy.preDepartureError(initial,state,reason,departed,dispatch,end)
    private fun absent(r:JSONObject,clean:Boolean=true,stable:Long=15_000,daily:Boolean=false,auditEnd:Boolean=true):Boolean {
        val a=SubmittedUnknownIsolation.binding(r)!!;val ads=r.getJSONArray("ads");val last=ads.getJSONObject(ads.length()-1)
        return SubmittedUnknownIsolationPolicy.mayIsolateAbsent(a,today,last.optBoolean("initialJoin"),last.optString("reason")?:"",clean,stable,daily,auditEnd)
    }
    private fun proof(r:JSONObject,kind:String=SubmittedUnknownIsolationPolicy.KIND_ABSENT):JSONObject {
        val a=SubmittedUnknownIsolation.binding(r)!!
        return r.put("submittedUnknownIsolation",JSONObject().put("date",today).put("key",key).put("runId",a.run).put("startedAt",a.startedAt)
            .put("index",a.index).put("count",a.count).put("observedAt",a.startedAt+1).put("officialKey",key)
            .put("kind",kind).put("receiptState","UNKNOWN"))
    }

    @Test fun theRecordedRowIsAnErrorBeforeAnyAdWindow(){
        val a=SubmittedUnknownIsolation.binding(row())!!
        assertTrue(a.preDepartureError);assertFalse(a.departed);assertEquals(1,a.pendingPerTask)
        assertEquals(395L,finished-dispatched)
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
    @Test fun absentFromAVerifiedCompleteAuditIsSetAside(){
        assertTrue(absent(row()))
        assertFalse(absent(row(),clean=false));assertFalse(absent(row(),stable=14_999));assertFalse(absent(row(),daily=true))
    }
    /** Review 12/05: a stuck or unverified 参加中 audit is not proof of absence for this shape. */
    @Test fun anUnverifiedAuditEndKeepsItForReview(){
        assertFalse(absent(row(),auditEnd=false))
    }
    @Test fun anErrorAfterTheAdOpenedOrTooLateStaysForReview(){
        assertFalse(absent(row{put("finishedAt",dispatched+6_000)}))
        assertFalse(absent(row{put("state","UNCONFIRMED")}))
        assertFalse(absent(row{put("initialJoin",false)}))
        assertFalse(absent(row{put("dispatchPhase","ARMED")}))
        assertFalse(absent(row{put("confirmed",true)}))
    }
    /** Review 12/05: the new shape never counts as "present in 参加中" (KIND), only as the ABSENT proof. */
    @Test fun neverThePresentKind(){
        val a=SubmittedUnknownIsolation.binding(row())!!
        assertFalse(SubmittedUnknownIsolationPolicy.mayIsolate(a,today,true,true,15_000,false))
        assertFalse(SubmittedUnknownIsolationPolicy.bound(a,today,key,run,started,1,1,SubmittedUnknownIsolationPolicy.KIND))
        assertTrue(SubmittedUnknownIsolationPolicy.bound(a,today,key,run,started,1,1,SubmittedUnknownIsolationPolicy.KIND_ABSENT))
        var wrote=0
        assertFalse(SubmittedUnknownIsolationPolicy.commitOnce(a,a,today,false){wrote++})
        assertTrue(SubmittedUnknownIsolationPolicy.commitOnce(a,a,today,false,SubmittedUnknownIsolationPolicy.KIND_ABSENT){wrote++})
        assertEquals(1,wrote)
        assertFalse(SubmittedUnknownIsolation.isolated(proof(row(),SubmittedUnknownIsolationPolicy.KIND),today))
        assertTrue(SubmittedUnknownIsolation.isolated(proof(row()),today))
    }
    @Test fun earlierRulesAreUnchanged(){
        val a=SubmittedUnknown(today,key,run,started,1,1,false,false,"DISPATCHED",1)
        assertFalse(SubmittedUnknownIsolationPolicy.mayIsolateAbsent(a,today,true,"official_error_dialog",true,15_000,false,true))
        assertFalse(SubmittedUnknownIsolationPolicy.mayIsolateAbsent(a,today,true,"ad_timeout_95s",true,15_000,false))
        assertTrue(SubmittedUnknownIsolationPolicy.mayIsolateAbsent(a.copy(departed=true),today,true,"ad_timeout_95s",true,15_000,false))
        assertTrue(SubmittedUnknownIsolationPolicy.mayIsolate(a.copy(departed=true),today,true,true,15_000,false))
    }
    /** After the absent proof the existing single re-join applies, and only once. */
    @Test fun theIsolatedRowGetsTheOneApprovedRejoin(){
        val r=proof(row())
        assertTrue(SubmittedUnknownIsolation.isolated(r,today))
        assertTrue(PendingInitialJoinStore.isolated(r,today))
        assertFalse(InitialRejoinPolicy.mayRejoin(r,today,false))
        assertTrue(InitialRejoinPolicy.mayRejoin(r,today,true))
        val again=InitialRejoinPolicy.prepare(r,"CHnext",started+2)
        assertFalse(InitialRejoinPolicy.mayRejoin(again,today,true))
        assertFalse(ChallengeStore.unconfirmedAd(again))
    }
    /** Review 12/05: the re-join hits the same error → set aside again, never a third attempt, the day continues. */
    @Test fun aSecondErrorAfterTheRejoinIsSetAsideWithoutAThirdAttempt(){
        val again=InitialRejoinPolicy.prepare(proof(row()),"CHnext",started+2)
        again.remove("submittedUnknownIsolation")
        again.getJSONArray("ads").put(ad(index=2,runId="CHnext",start=started+10_000,dispatch=started+10_200,end=started+10_600))
        again.put("state","UNCONFIRMED")
        val a=SubmittedUnknownIsolation.binding(again)!!
        assertEquals(2,a.index);assertEquals(2,a.count);assertEquals(1,a.pendingPerTask);assertTrue(a.preDepartureError)
        assertTrue(absent(again))
        proof(again)
        assertTrue(SubmittedUnknownIsolation.isolated(again,today))
        assertFalse(InitialRejoinPolicy.mayRejoin(again,today,true))
        assertTrue(ChallengeStore.unconfirmedAd(again))
    }
    /** Review 12/05: after a successful re-join and five Boosts the resolved first attempt does not break scan reuse. */
    @Test fun aResolvedFirstAttemptDoesNotBreakConfirmedRows(){
        val done=InitialRejoinPolicy.prepare(proof(row()),"CHnext",started+2)
        val ads=done.getJSONArray("ads")
        for(i in 0..5)ads.put(JSONObject().put("runId","CHnext").put("index",i+2).put("initialJoin",i==0).put("confirmed",true).put("state","REWARD_CONFIRMED"))
        done.put("joined",true).put("boost",5).put("state","BOOST_MAX_CONFIRMED")
        assertTrue(ChallengeScanStore.confirmedRows(JSONArray().put(done),today,Cat.CAR,150_000))
        done.getJSONArray("ads").getJSONObject(0).remove("officialNotJoined")
        assertFalse(ChallengeScanStore.confirmedRows(JSONArray().put(done),today,Cat.CAR,150_000))
    }
}
