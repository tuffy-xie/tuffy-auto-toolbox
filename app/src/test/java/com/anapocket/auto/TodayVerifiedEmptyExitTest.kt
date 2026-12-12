package com.anapocket.auto

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class TodayVerifiedEmptyExitTest {
    private val day="2026-12-12"
    private val caps=mapOf(Cat.WALK to 5000,Cat.CAR to 2000)
    private fun nativeEmpty()=caps.mapValues{(cat,cap)->
        TodayMenuProof.decide(TodayMenuProof.Scope(day,cat,cap),ColumnScan<ChallengeCard>(emptyList()),
            full=true,freshDay=true,live=true,emptyTail=true)
    }
    private suspend fun stages(challenges:suspend()->RoutineStepResult):Pair<RoutineOutcome,List<String>>{
        val reached=mutableListOf<String>()
        val result=RoutineSequence(object:RoutinePort{
            override fun stopped()=false
            override fun sameDate()=true
            override suspend fun progress(stage:String,result:RoutineStepResult){}
            override suspend fun startup()=RoutineStepResult("DONE","startup")
            override suspend fun challenges()=challenges.invoke()
            override suspend fun limited(travel:RoutineStepResult?)=
                RoutineStepResult("DONE","limited").also{reached.add("LIMITED")}
            override suspend fun ads()=RoutineStepResult("DONE","ads").also{reached.add("ADS")}
            override suspend fun rewards(blockedBefore:Boolean)=RoutineStepResult("DONE","rewards").also{reached.add("REWARDS")}
        }).run()
        return result to reached
    }

    @Test fun completeExactMenusDoNotReadLegacyTailAndCanContinueWhenCurrentSafe()=runBlocking {
        val witness=nativeEmpty()
        val (result,reached)=stages{
            TodayMenuProof.finishVerifiedEmpty(day,caps,witness::get){true}
                ?:error("old terminal ledger is not available")
        }
        assertEquals("DONE",result.state)
        assertEquals(listOf("LIMITED","ADS","REWARDS"),reached)
        assertTrue(result.steps.getValue("CHALLENGES").detail.contains("WALK 5000m EMPTY"))
    }

    @Test fun currentUnsafeOrRecheckFailureKeepsTheMenuFactAndCannotRunAnotherStage()=runBlocking {
        val witness=nativeEmpty()
        val (result,reached)=stages{
            TodayMenuProof.finishVerifiedEmpty(day,caps,witness::get){false}
                ?:error("old terminal ledger is not available")
        }
        assertTrue(reached.isEmpty())
        assertTrue(NativeResumeEpisode.held(result))
        assertTrue(result.steps.getValue("CHALLENGES").detail.contains("WALK 5000m EMPTY"))
        assertTrue(witness.values.all{it.proven&&it.state==TodayMenuProof.State.EMPTY})
        val original=TodayMenuProof.finishVerifiedEmpty(day,caps,witness::get){true}!!
        assertTrue(NativeResumeEpisode.held(TodayMenuProof.guardVerifiedEmptyExit(original){error("live proof lost")}))
        try{
            TodayMenuProof.guardVerifiedEmptyExit(original){throw CancellationException("stop")}
            fail("cancellation must propagate")
        }catch(e:CancellationException){assertEquals("stop",e.message)}
    }

    @Test fun partialWrongScopeAndUnprovenEmptyNeverInvokeExitGate()=runBlocking {
        val witness=nativeEmpty()
        val scoped=witness.getValue(Cat.WALK)
        val wrong=scoped.copy(scope=scoped.scope.copy(cap=6000))
        val noEvidence=scoped.copy(fingerprint=null)
        for(input in listOf(witness-Cat.CAR,witness+(Cat.WALK to wrong),witness+(Cat.WALK to noEvidence))){
            assertNull(TodayMenuProof.finishVerifiedEmpty(day,caps,input::get){error("must not reach exit check")})
        }
    }
}
