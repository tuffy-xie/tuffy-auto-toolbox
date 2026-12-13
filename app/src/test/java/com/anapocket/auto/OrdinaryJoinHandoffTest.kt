package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class OrdinaryJoinHandoffTest {
    private val day="2026-12-13"
    private val walk=SharedChallengeContinuation.ListStamp(4,day,Cat.WALK,"joinable")

    @Test fun previousColumnCannotPermitDepartureWithANewerUnsettledInputOrLostOwner()=runBlocking {
        fun ad(run:String,confirmed:Boolean)=org.json.JSONObject().put("runId",run).put("confirmed",confirmed)
        val ads=org.json.JSONArray().put(ad("CH-old",false)).put(ad("CH-current",true))
        val rows=listOf(org.json.JSONObject().put("ads",ads))
        assertFalse(ChallengeStore.workerBlocked(rows,"CH-current"))
        ads.put(ad("CH-current",false))
        assertTrue(ChallengeStore.workerBlocked(rows,"CH-current"))
        assertFalse(ChallengeStore.workerBlocked(emptyList(),"CH-current"))
        val partial=OrdinaryCardOpen.isolatedMenu("WALK UNKNOWN")
        var live=true
        assertEquals(partial,OrdinaryCardOpen.validateExit(partial,{live}){true})
        assertEquals(OrdinaryCardOpen.detailStop(),OrdinaryCardOpen.validateExit(partial,{live}){live=false;true})
        assertEquals(OrdinaryCardOpen.detailStop(),OrdinaryCardOpen.validateExit(partial,{live}){error("owner lost")})
    }

    @Test fun readOnlyRecoveryNeedsALiveOwnerAndNeverAcceptsAnUnknownInput()=runBlocking {
        var reads=0
        suspend fun recover(r:OrdinaryCardOpen.Result,reason:OrdinaryCardOpen.PanelBlock?=null,
            closed:Boolean=false,stillHere:()->Boolean={true},same:Boolean=false,safe:Boolean=true)=
            OrdinaryCardOpen.recoverLocal(r,reason,closed,stillHere,{reads++;same},{reads++;safe},{})
        val bound=OrdinaryCardOpen.Result.BOUND
        val missing=OrdinaryCardOpen.PanelBlock.IDENTITY_MISSING
        val hold=OrdinaryCardOpen.Return.HOLD
        assertEquals(hold,recover(OrdinaryCardOpen.Result.DISPATCH_RESULT_UNKNOWN))
        assertEquals(hold,recover(OrdinaryCardOpen.Result.DISPATCHED_UNVERIFIED))
        assertEquals(hold,recover(bound,missing,false))
        assertEquals(hold,recover(bound,OrdinaryCardOpen.PanelBlock.JOIN_PENDING,true))
        assertEquals(hold,recover(bound,missing,true,{false}))
        assertEquals(0,reads)
        assertEquals(OrdinaryCardOpen.Return.SAME_LIST,recover(bound,missing,true,same=true))
        assertEquals(1,reads)
        assertEquals(OrdinaryCardOpen.Return.INDEPENDENT,recover(bound,missing,true))
        assertEquals(hold,recover(OrdinaryCardOpen.Result.FENCED_NO_INPUT,safe=false))
        var live=true
        assertEquals(hold,OrdinaryCardOpen.recoverLocal(bound,missing,true,{live},{false},{live=false;true},{}))
        assertEquals(hold,OrdinaryCardOpen.recoverLocal(bound,missing,true,{true},{error("reader")},{true},{}))
    }

    @Test fun localExitAllowsIndependentStagesWhileKeepingTravelUnfinishedAndRetryBounded()=runBlocking {
        val blocked=RoutineStepResult("BLOCKED","opaque",true)
        assertFalse(LimitedStepGate.mayRun(blocked,false,true,true))
        val isolated=OrdinaryCardOpen.isolatedMenu("WALK UNKNOWN")
        assertFalse(LimitedStepGate.mayRun(isolated,true,true,true))
        assertFalse(LimitedStepGate.mayRun(isolated,false,false,true))
        assertFalse(LimitedStepGate.mayRun(isolated,false,true,false))
        assertFalse(LimitedStepGate.mayRun(isolated.copy(continueRun=false),false,true,true))
        val outcome=RoutineSequence(object:RoutinePort{
            override fun stopped()=false
            override fun sameDate()=true
            override suspend fun progress(stage:String,result:RoutineStepResult){}
            override suspend fun startup()=RoutineStepResult("UNCONFIRMED","login")
            override suspend fun challenges():RoutineStepResult {
                val route=OrdinaryCardOpen.recoverLocal(OrdinaryCardOpen.Result.REFUSED_BEFORE_INPUT,null,false,
                    {true},{false},{true},{})
                check(route==OrdinaryCardOpen.Return.INDEPENDENT)
                return isolated
            }
            override suspend fun limited(travel:RoutineStepResult?):RoutineStepResult{
                check(LimitedStepGate.mayRun(travel,false,true,true))
                return RoutineStepResult("DONE","limited")
            }
            override suspend fun ads()=RoutineStepResult("LIMIT_REACHED","fixture")
            override suspend fun rewards(blockedBefore:Boolean):RoutineStepResult{
                check(blockedBefore)
                return RoutineStepResult("DISABLED","")
            }
        }).run()
        assertEquals(listOf("STARTUP","CHALLENGES","LIMITED","ADS","REWARDS"),outcome.steps.keys.toList())
        assertEquals("BLOCKED",outcome.state)
        assertEquals(isolated,outcome.steps["CHALLENGES"])
        assertFalse(RoutineRetryPolicy.dayFinished(outcome.state,false))
        assertEquals(10,RoutineRetryPolicy.nextDelay(outcome.state,outcome.detail,false,0,0,900,false,true))
        assertNull(RoutineRetryPolicy.nextDelay(outcome.state,outcome.detail,false,2,4,900,false,true))
        assertNull(RoutineRetryPolicy.nextDelay(outcome.state,outcome.detail,false,0,0,900,false,true,true))
        assertTrue(RoutineRetryPolicy.crossedMidnight(day,"2026-12-14"))
    }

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
