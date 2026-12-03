package com.anapocket.auto
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** R4h (user 12/03): sign-in → regular travel → limited tasks → 25 daily ads → rewards. */
class R4hRoutineOrderTest {
    private class P(val travel:RoutineStepResult,val limitedResult:RoutineStepResult?) : RoutinePort {
        val calls=mutableListOf<String>();var seenTravel:RoutineStepResult?=null
        override fun stopped()=false;override fun sameDate()=true
        override suspend fun progress(stage:String,result:RoutineStepResult){}
        override suspend fun startup():RoutineStepResult{calls.add("startup");return RoutineStepResult("CLAIMED","ok")}
        override suspend fun challenges():RoutineStepResult{calls.add("challenges");return travel}
        override suspend fun limited(travel:RoutineStepResult?):RoutineStepResult?{calls.add("limited");seenTravel=travel;return limitedResult}
        override suspend fun ads():RoutineStepResult{calls.add("ads");return RoutineStepResult("LIMIT_REACHED","25")}
        override suspend fun rewards(blockedBefore:Boolean):RoutineStepResult{calls.add("rewards");return RoutineStepResult("DONE","r")}
    }
    @Test fun limitedRunsAfterTravelAndBeforeAds()=runBlocking{
        val p=P(RoutineStepResult("DONE","travel"),RoutineStepResult("DONE","限定任务 接取 2"))
        val r=RoutineSequence(p).run()
        assertEquals(listOf("startup","challenges","limited","ads","rewards"),p.calls)
        assertEquals("DONE",p.seenTravel!!.state)
        assertEquals(listOf("STARTUP","CHALLENGES","LIMITED","ADS","REWARDS"),r.steps.keys.toList())
        assertEquals("DONE",r.state)
    }
    @Test fun skippedLimitedLeavesNoStepAndAFailedOneNeverBlocksTheDay()=runBlocking{
        val skipped=RoutineSequence(P(RoutineStepResult("DONE","t"),null)).run()
        assertEquals(listOf("STARTUP","CHALLENGES","ADS","REWARDS"),skipped.steps.keys.toList())
        val failed=P(RoutineStepResult("DONE","t"),RoutineStepResult("BLOCKED","x",false))
        val r=RoutineSequence(failed).run()
        assertEquals(listOf("startup","challenges","limited","ads","rewards"),failed.calls)
        assertEquals("UNCONFIRMED",r.steps.getValue("LIMITED").state)
        assertEquals("DONE",r.state)
    }
    @Test fun haltedTravelSkipsLimitedAndAds()=runBlocking{
        val p=P(RoutineStepResult("BLOCKED","travel_stop",false),RoutineStepResult("DONE","x"))
        RoutineSequence(p).run()
        assertEquals(listOf("startup","challenges"),p.calls)
    }
    @Test fun gateNeedsSettledTravel(){
        assertTrue(LimitedStepGate.mayRun("ALREADY_DONE",false,true,true))
        assertTrue(LimitedStepGate.mayRun("PARTIALLY_COMPLETED",false,true,true))
        assertFalse(LimitedStepGate.mayRun("BLOCKED",false,true,true))
        assertFalse(LimitedStepGate.mayRun("DISABLED_BY_USER",false,true,true))
        assertFalse(LimitedStepGate.mayRun("DONE",false,true,false))
    }
}
