package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BoundChallengeDisplayErrorTest {
    private val date="2026-12-11"
    private val key="MOV_ANY|MOV_ANY 20 km"
    private val words="広告表示に失敗しました。アプリを再起動してください。"
    private val frame=checkNotNull(BoundChallengeDisplayError.observe(7,"RT-original",13000,listOf(words)))
    private fun fixture():Pair<JSONObject,JSONObject>{
        val ad=JSONObject().put("index",1).put("runId","CH-origin").put("startedAt",12000)
            .put("dispatchCompletedAt",12200).put("finishedAt",13001).put("dispatchPhase","DISPATCHED")
            .put("state","FAILED").put("reason","official_error_dialog").put("offeredBefore",20)
            .put("officialBinding",OfficialChallengeBinding.reserve(OfficialChallengeIdentity(128,417,0),date,key,
                "CH-origin",1,12000,"RT-original",0,20,false,11900))
        return JSONObject().put("date",date).put("key",key).put("title","MOV_ANY 20 km").put("meters",20000)
            .put("joined",true).put("ads",JSONArray().put(ad)) to ad
    }
    @Test fun keepExactPredispatchIdentityAndErrorBeforeExitWithoutRecoveryAuthority(){
        val (r,a)=fixture()
        assertTrue(BoundChallengeDisplayError.record(r,a,frame,freshOriginal=true,live=true))
        val p=a.getJSONObject(BoundChallengeDisplayError.FIELD)
        assertEquals(date,p.getString("date"))
        assertEquals("MOV_ANY 20 km",p.getString("title"))
        assertEquals(20000,p.getInt("meters"))
        assertEquals(128,p.getInt("missionId"))
        assertEquals(417,p.getInt("participationId"))
        assertEquals("CH-origin",p.getString("runId"))
        assertEquals(1,p.getInt("index"))
        assertEquals(12000,p.getInt("startedAt"))
        assertEquals("official_predispatch_binding_not_live_dialog_identity",p.getString("source"))
        assertFalse(a.optBoolean("confirmed"))
        assertFalse(a.has("recoveryTrigger"))
        assertFalse(a.has("officialNoGain"))
        assertFalse(a.has("officialReceiptIdentity"))
        assertTrue(BoundChallengeDisplayError.pending(r))
        assertFalse(BoundChallengeDisplayError.record(r,a,frame.copy(time=13001),freshOriginal=true,live=true))
    }
    @Test fun legacyAmbiguousWrongControllerAndDepartureCannotCreateWitness(){
        assertNull(BoundChallengeDisplayError.observe(7,"RT-original",13000,listOf("通信エラー")))
        assertNull(BoundChallengeDisplayError.observe(7,"RT-original",13000,listOf(words,words)))
        assertNull(BoundChallengeDisplayError.observe(-1,"RT-original",13000,listOf(words)))
        val (r,a)=fixture()
        assertFalse(BoundChallengeDisplayError.record(r,a,null,freshOriginal=true,live=true))
        assertFalse(BoundChallengeDisplayError.record(r,a,frame.copy(controller="RT-wrong"),freshOriginal=true,live=true))
        assertFalse(BoundChallengeDisplayError.record(r,a,frame.copy(time=12199),freshOriginal=true,live=true))
        assertFalse(BoundChallengeDisplayError.record(r,a,frame.copy(time=13002),freshOriginal=true,live=true))
        a.put("adDepartureObserved",true)
        assertFalse(BoundChallengeDisplayError.record(r,a,frame,freshOriginal=true,live=true))
        assertFalse(BoundChallengeDisplayError.pending(r))
    }
    @Test fun sameControllerLaterRecoveryOrExpiredLiveSceneCannotBackfillOriginal(){
        val (r,a)=fixture()
        assertFalse(BoundChallengeDisplayError.currentOrigin(false,true))
        assertFalse(BoundChallengeDisplayError.record(r,a,frame,freshOriginal=false,live=true))
        assertFalse(BoundChallengeDisplayError.record(r,a,frame,freshOriginal=true,live=false))
        assertFalse(a.has(BoundChallengeDisplayError.FIELD))
    }
    @Test fun firstRecordSurvivesStaleSaveButNeverOutranksOfficialReceipt(){
        val (r,a)=fixture()
        val stale=JSONObject(a.toString())
        assertTrue(BoundChallengeDisplayError.record(r,a,frame,freshOriginal=true,live=true))
        val first=a.getJSONObject(BoundChallengeDisplayError.FIELD).toString()
        BoundChallengeDisplayError.preserve(a,stale)
        assertEquals(first,stale.getJSONObject(BoundChallengeDisplayError.FIELD).toString())
        stale.getJSONObject(BoundChallengeDisplayError.FIELD).put("participationId",99)
        BoundChallengeDisplayError.preserve(a,stale)
        assertEquals(first,stale.getJSONObject(BoundChallengeDisplayError.FIELD).toString())
        a.put("confirmed",true)
        assertFalse(BoundChallengeDisplayError.pending(r))
    }
    @Test fun uniqueNewFaultOpensAnonymousEpisodeDespiteDormantOwnersButDoesNotAssignCredit(){
        val (current,ad)=fixture()
        val dormant=JSONObject(current.toString())
        assertTrue(BoundChallengeDisplayError.record(current,ad,frame,freshOriginal=true,live=true))
        val rows=listOf(dormant,current)
        val trigger=checkNotNull(NativeResumeEpisode.freshTrigger(rows,date,"RT-original",13_600))
        assertEquals(12_200L,trigger.second)
        assertNull(NativeResumeEpisode.freshTrigger(listOf(dormant),date,"RT-original",13_600))
        assertNull(NativeResumeEpisode.freshTrigger(rows,date,"RT-other",13_600))
        assertNull(NativeResumeEpisode.freshTrigger(rows,date,"RT-original",73_001))
        assertNull(NativeResumeEpisode.freshTrigger(rows+current,date,"RT-original",13_600))
        val prior=JSONObject().put("migrationUsed",true).put("terminalAt",12_000)
        val t=NativeResumeEpisode.Ticket("new",date,13_600,trigger.first)
        val ready=checkNotNull(NativeResumeEpisode.next(prior,t,trigger.second))
        assertFalse(ready.getJSONObject("pending").has("matchedOriginal"))
        assertFalse(ad.optBoolean("confirmed"))
        assertNull(NativeResumeEpisode.next(prior.put("terminalAt",12_200),t,trigger.second))
        assertNull(NativeResumeEpisode.next(ready,t.copy(token="other"),trigger.second))
    }

    @Test fun observerCarriesOnlyAcceptedPreDepartureNativeErrorWithoutAnyInput()=runBlocking{
        suspend fun sample(f:AdFrame,departed:Boolean):AdReceipt{
            val p=object:AdInteractionPort{
                override fun now()=500L
                override fun stopped()=false
                override suspend fun frame()=f
                override suspend fun close():Boolean=error("no close")
                override suspend fun dismissReceipt(){error("no dismiss")}
                override suspend fun state(state:AdState){error("no new state")}
            }
            return AdInteraction(p).awaitReceipt(1,previousDepartureObserved=departed)
        }
        val f=AdFrame(true,false,error=true,nativeChallengeDisplayError=frame)
        val e=sample(f,false)
        assertEquals(AdState.FAILED,e.state)
        assertEquals("official_error_dialog",e.reason)
        assertEquals(frame,e.nativeChallengeDisplayError)
        assertNull(sample(f,true).nativeChallengeDisplayError)
        assertNull(sample(f.copy(blocked=true),false).nativeChallengeDisplayError)
        assertNull(sample(f.copy(adSurface=true),false).nativeChallengeDisplayError)
    }
}
