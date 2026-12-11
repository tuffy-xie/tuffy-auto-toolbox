package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NativeResumeEpisodeTest {
    private val first=NativeResumeEpisode.Ticket("first","2026-12-11",1000,null)
    @Test fun migrationIsOneAcrossOwnersRestartAndDayAndDoesNotReadOldCounts(){
        val historical=JSONObject().put("historical_possible_count",5)
        val claimed=checkNotNull(NativeResumeEpisode.next(historical,first,null))
        assertEquals(5,claimed.getInt("historical_possible_count"))
        assertFalse(historical.has("pending"))
        assertNull(NativeResumeEpisode.next(JSONObject(claimed.toString()),first.copy(token="another",day="2026-12-12"),null))
        assertNull(NativeResumeEpisode.finishState(claimed,first,NativeResumeEpisode.Terminal.NO_CREDIT,1005,true))
        val noInput=checkNotNull(NativeResumeEpisode.releasePrepared(claimed,first))
        assertFalse(noInput.has("pending"))
        assertEquals(first.token,noInput.getString("lastNotSent"))
        val entered=checkNotNull(NativeResumeEpisode.edgeState(claimed,first))
        assertNull(NativeResumeEpisode.releasePrepared(entered,first))
        assertNotNull(NativeResumeEpisode.releasePrepared(entered,first,localCallbackRefused=true))
        entered.getJSONObject("pending").put("sent",true)
        assertNull(NativeResumeEpisode.releasePrepared(entered,first,localCallbackRefused=true))
        assertNull(NativeResumeEpisode.finishState(entered,first,NativeResumeEpisode.Terminal.NO_CREDIT,1005,false))
        assertNull(NativeResumeEpisode.finishState(entered,first,NativeResumeEpisode.Terminal.NO_CREDIT,1005,true))
        val frame=NativeResumeEpisode.TerminalFrame(8,21,"NATIVE_DISPLAY_ERROR","observed")
        assertNull(NativeResumeEpisode.confirmedTerminal(7,20,frame,frame.copy(window=9),1005,first))
        assertNull(NativeResumeEpisode.confirmedTerminal(8,20,frame,frame,1005,first))
        assertNull(NativeResumeEpisode.confirmedTerminal(7,21,frame,frame,1005,first))
        val proof=checkNotNull(NativeResumeEpisode.confirmedTerminal(7,20,frame,frame,1005,first))
        entered.getJSONObject("pending").put("terminalWitness",proof.json())
        val ended=checkNotNull(NativeResumeEpisode.finishState(entered,first,NativeResumeEpisode.Terminal.NO_CREDIT,1005,true))
        assertEquals("NO_CREDIT",ended.getString("terminal"))
        assertFalse(ended.has("receipt"))
        assertNull(NativeResumeEpisode.next(ended,first.copy(token="another",started=1100),null))
        assertNull(NativeResumeEpisode.next(ended,first.copy(token="fresh",started=1100,origin="same-old"),1004))
        assertNotNull(NativeResumeEpisode.next(ended,first.copy(token="fresh",started=1100,origin="new-original"),1006))
    }
    @Test fun adapterEdgeSurvivesWindowAndOtherEntryWithoutMintingNextSession(){
        val old=JSONObject().put("migrationUsed",true)
        val a=NativeResumeEpisode.Ticket("adapter",first.day,1500,"verified_caller:TOMORROW")
        val b=a.copy(token="other-entry",origin="verified_caller:MAX_FINAL")
        val pointer=MaxBoostBinding(first.day,"CAR|original","CAR","original",10000,"CH-max",7,1200L,300,"exact")
        assertNull(NativeResumeEpisode.adapterState(old,b))
        assertNull(NativeResumeEpisode.adapterState(old,b,pointer.copy(date="2026-12-12")))
        val max=checkNotNull(NativeResumeEpisode.adapterState(old,b,pointer))
        val durable=JSONObject(checkNotNull(NativeResumeEpisode.edgeState(max,b)).toString())
        assertEquals(pointer,MaxBoostCompletionStore.decode(durable.getJSONObject("pending").getJSONObject("adapterMax")))
        assertNull(NativeResumeEpisode.adapterState(durable,a))
        val armed=checkNotNull(NativeResumeEpisode.adapterState(old,a))
        val edge=checkNotNull(NativeResumeEpisode.edgeState(armed,a))
        val reopened=JSONObject(edge.toString())
        assertNull(NativeResumeEpisode.adapterState(reopened,b))
        assertNull(NativeResumeEpisode.next(reopened,first,null))
        assertNull(NativeResumeEpisode.releasePrepared(reopened,a))
        assertNull(NativeResumeEpisode.finishState(reopened,a,NativeResumeEpisode.Terminal.EXACT_ROUTED,1600,true))
        reopened.getJSONObject("pending").put("sent",true)
        assertNull(NativeResumeEpisode.finishState(reopened,a,NativeResumeEpisode.Terminal.EXACT_ROUTED,1600,false))
        val completed=checkNotNull(NativeResumeEpisode.finishState(reopened,a,NativeResumeEpisode.Terminal.EXACT_ROUTED,1600,true))
        assertTrue(completed.optBoolean("migrationUsed"))
        assertFalse(completed.has("pending"))
    }

    @Test fun legacyExplicitHandoffPreservesOldRawAndDistinguishesFailedActionFromNoInput(){
        val payload=JSONObject().put("token","legacy").put("day",first.day).put("started",1000L)
            .put("origin",JSONObject.NULL).put("edge",true).put("sent",true)
        val root=JSONObject().put("migrationUsed",true).put("pending",payload)
        val prior=NativeResumeEpisode.Ticket("legacy",first.day,1000L,null)
        val approved=NativeResumeEpisode.legacyHandoffTicket(prior,2000L)
        assertNull(NativeResumeEpisode.legacyHandoffState(root,prior.copy(token="other"),approved))
        val current=checkNotNull(NativeResumeEpisode.legacyHandoffState(root,prior,approved))
        assertEquals(payload.toString(),current.getJSONObject("historicalUnlinked").toString())
        assertEquals(payload.toString(),root.getJSONObject("pending").toString())
        assertNull(NativeResumeEpisode.legacyHandoffState(current,prior,approved))
        val ready=checkNotNull(NativeResumeEpisode.edgeState(current,approved))
        assertNull(NativeResumeEpisode.releasePrepared(ready,approved))
        val honestNoInput=checkNotNull(NativeResumeEpisode.releasePrepared(ready,approved,localCallbackRefused=true))
        assertEquals(payload.toString(),honestNoInput.getJSONObject("pending").toString())
        ready.getJSONObject("pending").put("sent",true)
        assertNull(NativeResumeEpisode.releasePrepared(ready,approved,localCallbackRefused=true))
        val finished=checkNotNull(NativeResumeEpisode.finishState(ready,approved,NativeResumeEpisode.Terminal.EXACT_ROUTED,3000L,true))
        assertEquals(payload.toString(),finished.getJSONObject("historicalUnlinked").toString())
        assertFalse(finished.has("pending"))
        assertNull(NativeResumeEpisode.legacyHandoffState(finished,prior,approved))
    }

    @Test fun onlyRealFinishedLegacyControllerEvidenceCanCorroborateCurrentUserDecision(){
        val historical=JSONObject().put("runId","RT11111111-1111-1111-1111-111111111111").put("date",first.day)
            .put("state","BLOCKED").put("detail",NativeResumeEpisode.HOLD).put("startedAt",100L)
        assertFalse(NativeResumeEpisode.priorRunReallyFinished(JSONArray().put(historical),first))
        historical.put("finishedAt",1200L)
        assertTrue(NativeResumeEpisode.priorRunReallyFinished(JSONArray().put(historical),first))
        assertFalse(NativeResumeEpisode.priorRunReallyFinished(JSONArray().put(historical).put(historical),first))
        assertFalse(NativeResumeEpisode.priorRunReallyFinished(JSONArray().put(historical),first.copy(day="2026-12-12")))
        assertFalse(NativeResumeEpisode.priorRunReallyFinished(JSONArray().put(historical.put("detail","reconciled unknown")),first))
    }

    @Test fun commonActionBoundaryDoesNotRetryUncertainNativeDelivery() {
        var calls=0
        fun perform(accepted:Boolean):(()->Boolean)->Boolean={allow->
            if(allow()){calls++;accepted}else false
        }
        assertEquals(NativeResumeHandler.Dispatch.NOT_SENT,NativeResumeHandler.dispatchEdge({false},perform(true)))
        assertEquals(0,calls)
        assertEquals(NativeResumeHandler.Dispatch.INPUT_UNCERTAIN,NativeResumeHandler.dispatchEdge({true},perform(false)))
        assertEquals(1,calls)
        assertEquals(NativeResumeHandler.Dispatch.SENT,NativeResumeHandler.dispatchEdge({true},perform(true)))
        assertEquals(2,calls)
    }

    @Test fun nativeBoostOfferChoosesBlankClickableParentNotItsExactJapaneseTextChild(){
        val prefix=StartupPolicy.ANA+":id/"
        data class Node(val id:String,val label:String,val clickable:Boolean,val parentId:String="")
        val parent=Node(prefix+"button_see_ad","",true)
        val label=Node(prefix+"button_see_ad_text","動画を見て報酬をブースト",false,parent.id)
        fun read(vararg visible:Node)=NativeResumeEpisode.selectNativeBoostControl(visible.toList(),
            {it.id},{it.label},{it.clickable},{p,c->c.parentId==p.id})
        assertEquals(parent,read(parent,label))
        assertNull(read(label))
        assertNull(read(parent,label.copy(parentId="other")))
        assertNull(read(parent.copy(clickable=false),label))
        assertNull(read(parent,label,label))
        assertNull(read(parent,label.copy(label="再開する")))
    }

    @Test fun exactMatchedOfferObservationIsNotAReceiptAndCannotBeReplayed(){
        val claim=checkNotNull(NativeResumeEpisode.next(null,first,null))
        val edge=checkNotNull(NativeResumeEpisode.edgeState(claim,first))
        val m=NativeResumeEpisode.Match("CAR|test","CH1",4,500,42,43,2,150,200,List(5){50})
        assertNull(NativeResumeEpisode.matchState(edge,first,m))
        edge.getJSONObject("pending").put("sent",true)
        assertNull(NativeResumeEpisode.matchState(edge,first.copy(token="other"),m))
        assertNull(NativeResumeEpisode.matchState(edge,first.copy(day="2026-12-12"),m))
        val pinned=checkNotNull(NativeResumeEpisode.matchState(edge,first,m))
        assertNull(NativeResumeEpisode.matchState(pinned,first,m.copy(participant=101)))
        val offer=listOf("3回目のブーストをしますか？","現在のチャレンジ達成後の報酬：","150pt")+List(5){"+50"}
        val noGain=NativeResumeEpisode.MatchedOutcome.STABLE_OFFER_NO_GAIN
        val advanced=NativeResumeEpisode.MatchedOutcome.OFFICIAL_ADVANCED
        assertEquals(noGain,m.classify(m.identity,offer))
        assertNull(m.classify(m.identity.copy(participationId=44),offer))
        assertNull(m.classify(m.identity.copy(boostCount=3),offer))
        assertEquals(advanced,m.classify(m.identity.copy(boostCount=3),
            listOf("4回目のブーストをしますか？","現在のチャレンジ達成後の報酬：","200pt")+List(5){"+50"}))
        assertNull(NativeResumeEpisode.observationState(pinned,first.copy(token="other"),m,noGain))
        assertNull(NativeResumeEpisode.observationState(pinned,first,m.copy(started=501),noGain))
        val sawNoGain=checkNotNull(NativeResumeEpisode.observationState(pinned,first,m,noGain))
        assertTrue(sawNoGain.has("pending"))
        assertFalse(sawNoGain.has("receipt"))
        assertNull(NativeResumeEpisode.observationState(sawNoGain,first,m,noGain))
        assertNull(NativeResumeEpisode.finishState(sawNoGain,first,NativeResumeEpisode.Terminal.NO_CREDIT,17000,true))
        assertNull(NativeResumeEpisode.next(sawNoGain,first.copy(token="other"),null))
        val sawAdvance=checkNotNull(NativeResumeEpisode.observationState(sawNoGain,first,m,advanced))
        assertNull(NativeResumeEpisode.observationState(sawAdvance,first,m,noGain))
        assertNull(NativeResumeEpisode.observationState(sawAdvance,first,m,advanced))
    }

    @Test fun armedAndActuallySentUnsettledOriginalAreNotAnAuditCount(){
        val tail=JSONObject().put("startedAt",5).put("runId","old").put("index",1)
            .put("dispatchPhase","DISPATCHED").put("finishedAt",8).put("state","FAILED")
        val row=JSONObject().put("ads",JSONArray().put(tail))
        assertTrue(NativeResumeEpisode.noInputInFlight(row))
        tail.put("nativeRecoveryStage","REMOVE_ONLY_OBSERVED_ANA_TASK")
            .put("officialBinding",JSONObject().put("controllerRun","RT-old"))
        assertTrue(NativeResumeEpisode.noInputInFlight(row,"RT-new"))
        assertFalse(NativeResumeEpisode.noInputInFlight(row,"RT-old"))
        tail.remove("nativeRecoveryStage")
        tail.put("officialPromptResumeRequests",1)
        assertFalse(NativeResumeEpisode.noInputInFlight(row))
        tail.put("officialPromptResumeRequests",0).put("dispatchPhase","ARMED")
        assertFalse(NativeResumeEpisode.noInputInFlight(row))
        tail.put("dispatchPhase","DISPATCHED").put("state","AD_PLAYING")
        assertFalse(NativeResumeEpisode.noInputInFlight(row))
    }
    @Test fun nativeUnknownHoldAtEachOrdinaryEntryNeverRunsLaterStages()=runBlocking{
        for(blocked in listOf("STARTUP","CHALLENGES","ADS")){
            val calls=mutableListOf<String>()
            val p=object:RoutinePort{
                override fun stopped()=false
                override fun sameDate()=true
                override suspend fun progress(stage:String,r:RoutineStepResult){}
                private fun step(n:String):RoutineStepResult{
                    calls+=n
                    return if(n==blocked)NativeResumeEpisode.hold() else RoutineStepResult("DONE",n)
                }
                override suspend fun startup()=step("STARTUP")
                override suspend fun challenges()=step("CHALLENGES")
                override suspend fun ads()=step("ADS")
                override suspend fun afterAds(travel:RoutineStepResult?):Map<String,RoutineStepResult>{error("no after ADS")}
                override suspend fun rewards(blockedBefore:Boolean):RoutineStepResult{error("no reward")}
            }
            val result=RoutineSequence(p).run()
            assertTrue(NativeResumeEpisode.held(result))
            assertEquals(blocked,calls.last())
        }
    }
}
