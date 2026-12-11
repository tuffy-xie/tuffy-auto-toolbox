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
