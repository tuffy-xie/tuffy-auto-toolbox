package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Codex review of B8/A8 (96622bf), local synthetic states only: the re-shown old 再開 prompt never gets a new quota,
 * every entry names one attempt, and nothing uncommitted, stopped or unread is published as finished.
 */
class StateIntegrityRound8Test {
    @get:Rule val tmp = TemporaryFolder()
    private val date="2026-12-06"
    private fun ad(i:Int,phase:String?,started:Long)=JSONObject().put("index",i).put("runId","r1").put("startedAt",started)
        .put("state","UNCONFIRMED").put("confirmed",false).put("initialJoin",false).apply{if(phase!=null)put("dispatchPhase",phase)}
    private fun row(vararg a:JSONObject)=JSONObject().put("key","CAR|a").put("date",date).put("cat","CAR")
        .put("state","AD_BUDGET_REACHED").put("boost",3).put("ads",JSONArray().apply{a.forEach{put(it)}})

    /** Codex P0: A used five taps, its result was settled read-only, B is only reserved: the old prompt gets nothing more. */
    @Test fun aSettledAttemptNeverGetsANewQuota(){
        val r=row(ad(1,"DISPATCHED",1000L))
        for(n in 0 until 5){assertEquals(n+1,ResumeQuota.consume(r,n,false));ResumeQuota.markRestarted(r,false,n+1)}
        ResumeQuota.settle(r) // the read-only panel's NO_GAIN, same transaction as the result
        r.getJSONArray("ads").getJSONObject(0).put("officialNoGain",true)
        r.getJSONArray("ads").put(ad(2,"RESERVED",2000L))
        assertEquals(5,ResumeQuota.counted(r))
        assertNull(ResumeQuota.consume(r,5,false))
        assertNull(ResumeQuota.consume(r,0,false))
    }

    /** A settled attempt with taps left keeps its count and its restart gate; a further tap reopens the same account. */
    @Test fun aSettledAccountKeepsItsCountAndGate(){
        val r=row(ad(1,"DISPATCHED",1000L))
        assertEquals(1,ResumeQuota.consume(r,0,false));ResumeQuota.settle(r)
        assertNull("no tap without the restart after tap 1",ResumeQuota.consume(r,1,false))
        ResumeQuota.markRestarted(r,false,1)
        assertEquals(2,ResumeQuota.consume(r,1,false))
        assertTrue(ResumeQuota.stored(r))
    }

    /** Codex A8 (2): the owner of the prompt is the anchored attempt, not a newer attempt only reserved. */
    @Test fun ownershipLooksAtTheAnchoredAttempt(){
        val r=row(ad(1,"DISPATCHED",1000L),ad(2,"RESERVED",2000L))
        assertTrue("A went out and is unresolved",ChallengeRecoveryPolicy.openInterruption(r,date))
        assertEquals(ResumeQuota.attemptOf(r.getJSONArray("ads").getJSONObject(0)),ResumeQuota.attempt(r))
    }

    /** Codex A8 (3): a closed account no longer hides a today 5/5 whose max was never routed. */
    @Test fun aClosedAccountDoesNotHideAnUnroutedFiveOfFive(){
        val r=row(ad(1,"DISPATCHED",1000L).put("confirmed",true)).put("joined",true).put("boost",5)
            .put("state","BOOST_MAX_CONFIRMED").put("maxFinalPending",true)
        r.put(ResumeQuota.FIELD,JSONObject().put("attempt",ResumeQuota.attempt(r)).put("gen",0).put("counted",5).put("sent",JSONArray())
            .put("restartedAfter",5).put("closeConfirmed",true))
        assertTrue(ChallengeRecoveryPolicy.openInterruption(r,date){null})
        assertFalse(ChallengeRecoveryPolicy.openInterruption(r,date){"ROUTED"})
    }

    /** Codex B8 (1): only its own run's commit makes a scan row finished. */
    @Test fun aScanRowIsFinishedOnlyWhenItsRunCommittedIt(){
        val r=JSONObject().put("runId","r2").put("state","COMPLETED").put("scanBasis","JOINABLE").put("sweep","FULL")
        assertFalse(ChallengeScanStore.committed(r));assertFalse(ChallengeScanStore.sourceComplete(r))
        r.put("committedRun","r2")
        assertTrue(ChallengeScanStore.committed(r));assertTrue(ChallengeScanStore.sourceComplete(r))
    }

    /** Codex B8 (2): a step's DONE stays in its step; the day's state is RUNNING until the final, re-checked save. */
    @Test fun aStepDoneNeverReadsAsAFinishedDay(){
        var day=RoutineStore.merged(null,date,"RT_1","REWARDS","DONE","ok",1)
        assertEquals("RUNNING",day.getString("state"))
        assertEquals("DONE",day.getJSONObject("steps").getJSONObject("REWARDS").getString("state"))
        assertFalse(RoutineRetryPolicy.dayFinished(day.optString("state"),false))
        day=RoutineStore.merged(day,date,"RT_1","STOPPED","STOPPED","stop",2,final=true)
        assertEquals("STOPPED",day.getString("state"))
    }

    /** Codex B8 (4): an impossible date is an unread period, never another day. */
    @Test fun anImpossibleDateIsUnread(){
        assertNull(TomorrowReservePolicy.day("2026/2/30まで"))
        val s=AppSettings(anaMode="BOTH",catEnabled=Cat.values().associate{it.name to true},catKm=Cat.values().associate{it.name to 5})
        assertEquals(TomorrowKind.PERIOD_UNREAD,TomorrowReservePolicy.list(TomorrowCard(Cat.WALK,"徒歩で2km移動しよう！","2026/2/30まで"),"2026-12-07",s).kind)
    }

    /** Codex B8 (4): a mixed locked page; the scan after the unlock no longer shows the unread card, or is empty. */
    private class Port(val before:List<TomorrowCard>,val after:List<TomorrowCard>):TomorrowPort {
        var unlocked=false
        override fun stopped()=false
        override suspend fun prepare(cat:Cat)=true
        override suspend fun locked()=!unlocked
        override suspend fun unlock(beforeTap:()->Boolean):UnlockTap{if(!beforeTap())return UnlockTap.REFUSED_BEFORE_TAP;unlocked=true;return UnlockTap.RETURNED}
        override suspend fun scan(cat:Cat):List<TomorrowCard>? = if(cat!=Cat.WALK)emptyList() else if(unlocked)after else before
        override suspend fun open(card:TomorrowCard)=true
        override suspend fun detail()=TomorrowDetail("徒歩で2km移動しよう！","2026/12/7まで",true,"2026-12-07",1,true,"5ptに参加予約",true)
        override suspend fun reserveAndBoost(card:TomorrowCard,regular:ChallengeCard)=ReserveOutcome("RESERVED","x",5,true)
        override suspend fun close(){}
        override fun log(line:String){}
    }
    @Test fun anUnreadCardOfALockedPageIsNeverLostAfterTheUnlock(){
        val s=AppSettings(anaMode="BOTH",catEnabled=Cat.values().associate{it.name to (it==Cat.WALK)},catKm=Cat.values().associate{it.name to 5})
        val ok=TomorrowCard(Cat.WALK,"徒歩で2km移動しよう！","2026/12/7まで");val unread=TomorrowCard(Cat.WALK,"徒歩で3km移動しよう！",null)
        val st=TomorrowReserveStore(FileSharedPreferences(File(tmp.root,"a.prefs")))
        val sum=runBlocking{TomorrowReserveRunner(Port(listOf(ok,unread),listOf(ok)),st,s,date,"TM_1").run()}
        assertTrue(sum.outcomes.any{it.result=="PERIOD_UNREAD"&&it.card.title==unread.title})
        assertFalse(sum.complete)
        val st2=TomorrowReserveStore(FileSharedPreferences(File(tmp.root,"b.prefs")))
        val empty=runBlocking{TomorrowReserveRunner(Port(listOf(ok),emptyList()),st2,s,date,"TM_2").run()}
        assertTrue(empty.pages.any{it.result=="EMPTY_UNCONFIRMED"})
        assertFalse(empty.complete)
    }
}
