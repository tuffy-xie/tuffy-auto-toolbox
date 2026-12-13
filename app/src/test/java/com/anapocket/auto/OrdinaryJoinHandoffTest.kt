package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class OrdinaryJoinHandoffTest {
    private val day="2026-12-13"
    private val walk=SharedChallengeContinuation.ListStamp(4,day,Cat.WALK,"joinable")

    @Test fun canonicalAndAliasJoinsRequireTheSameUnjoinedMissionAtReservation() {
        val first=OfficialChallengeIdentity(101,null,null)
        assertTrue(OrdinaryCardOpen.sameJoinOffer(first.missionId,first))
        assertFalse(OrdinaryCardOpen.sameJoinOffer(null,first))
        assertFalse(OrdinaryCardOpen.sameJoinOffer(101,null))
        assertFalse(OrdinaryCardOpen.sameJoinOffer(101,first.copy(missionId=102)))
        assertFalse(OrdinaryCardOpen.sameJoinOffer(101,first.copy(participationId=1001)))
    }

    @Test fun staleOrUnclosedPanelNeverAdvancesToSecondCardOrAds()=runBlocking {
        for(second in listOf(null,walk.copy(day="2026-12-14"),walk.copy(category=Cat.CAR),
            walk.copy(window=5),walk.copy(position="changed"))){
            val inputs=TodayCardInputs()
            val calls=mutableListOf<String>()
            val outcome=RoutineSequence(object:RoutinePort {
                override fun stopped()=false
                override fun sameDate()=true
                override suspend fun progress(stage:String,result:RoutineStepResult){}
                override suspend fun startup()=RoutineStepResult("UNCONFIRMED","login")
                override suspend fun challenges():RoutineStepResult {
                    var stop:RoutineStepResult?=null
                    val r=ColumnSweepRunner<String>{it}.run(true,mutableSetOf(),
                        scan={ColumnScan(listOf("500m","1km"))},mayRetry={true},exempt={false},live={true},
                        process={card->
                            calls+=card
                            var reads=0
                            val verified=SharedChallengeContinuation.stableList(day,Cat.WALK,{true},
                                {if(reads++==0)walk else second},{})
                            OrdinaryCardOpen.afterDeferred(OrdinaryCardOpen.Result.BOUND,verified,true){stop=it}
                        },recheck={error("not a list")},todayCardInputs=inputs)
                    assertNull(r.verdict)
                    return checkNotNull(stop)
                }
                override suspend fun limited(travel:RoutineStepResult?)=error("limited")
                override suspend fun ads()=error("ads")
                override suspend fun rewards(blockedBefore:Boolean)=error("rewards")
            }).run()
            assertEquals(listOf("500m"),calls)
            assertTrue(inputs.deferred("500m"))
            assertEquals("BLOCKED",outcome.state)
            assertTrue(OrdinaryCardOpen.stoppedAtList(outcome.steps["CHALLENGES"]))
            assertFalse(NativeResumeEpisode.held(outcome))
        }
    }

    @Test fun verifiedReturnAllowsAnotherCardWithoutReopeningFirstOrInventingCompletion()=runBlocking {
        val calls=mutableListOf<String>()
        val inputs=TodayCardInputs()
        val r=ColumnSweepRunner<String>{it}.run(true,mutableSetOf(),scan={
            ColumnScan(if(calls.isEmpty())listOf("500m","1km") else listOf("500m"))
        },mayRetry={true},exempt={false},live={true},process={card->
            calls+=card
            if(card=="1km")CardStep.NEXT else {
                val verified=SharedChallengeContinuation.stableList(day,Cat.WALK,{true},{walk},{})
                OrdinaryCardOpen.afterDeferred(OrdinaryCardOpen.Result.BOUND,verified,true){error("stop")}
            }
        },recheck={},todayCardInputs=inputs)
        assertEquals(listOf("500m","1km"),calls)
        assertEquals(listOf("500m"),r.pendingReview)
        assertEquals(ColumnSweepPolicy.Verdict.PENDING_REVIEW,r.verdict)
    }

    @Test fun distinguishUnsentOpenUnknownOutcomeAndRealHandoff() {
        for(result in OrdinaryCardOpen.Result.values())for(ordinary in listOf(true,false)){
            var stopped:RoutineStepResult?=null
            val step=OrdinaryCardOpen.afterDeferred(result,false,ordinary){stopped=it}
            assertEquals(if(result.provesNoCardInput())CardStep.NO_CARD_INPUT_STOP else CardStep.CARD_INPUT_UNCERTAIN_STOP,step)
            assertEquals(!ordinary,NativeResumeEpisode.held(checkNotNull(stopped)))
            if(ordinary)assertEquals(if(result.provesNoCardInput())OrdinaryCardOpen.listStop() else OrdinaryCardOpen.detailStop(),stopped)
        }
    }
}
