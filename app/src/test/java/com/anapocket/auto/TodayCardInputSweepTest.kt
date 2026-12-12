package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class TodayCardInputSweepTest {
    private suspend fun observe(enter:Boolean,outcome:Int):OrdinaryCardOpen.Outcome<String> =
        OrdinaryCardOpen.observe(
            owner={"scope"},ownsExactUi={enter},beforeEmit={Unit},
            send={_,atEdge->atEdge({true}){
                if(outcome==2)error("Android result unknown")
                outcome!=1
            }},
            observeAndBind={_,_->if(outcome==3)null else "bound"},audit={}
        )

    @Test fun moreThanTwoProvedRefusalsLeaveTheSameCardItsFirstPhysicalAttempt()=runBlocking {
        var checks=0
        var physical=0
        var rechecks=0
        var joined=false
        val actual=mutableSetOf<String>()
        val result=ColumnSweepRunner<String>{it}.run(true,actual,
            scan={ColumnScan(if(joined)emptyList()else listOf("A","A"))},
            mayRetry={false},exempt={false},live={true},process={
                ++checks
                val issued=checks==4
                if(issued)physical++
                val open=observe(issued,0)
                if(open.binding!=null){joined=true;CardStep.NEXT}else todayCardOpenStep(open.result,true)
            },recheck={rechecks++},todayCardInputs=TodayCardInputs())
        assertEquals(4,checks)
        assertEquals(1,physical)
        assertEquals(4,rechecks)
        assertEquals(setOf("A"),actual)
        assertEquals(1,result.firstAttempts)
        assertEquals(ColumnSweepPolicy.Verdict.PASS,result.verdict)
    }

    @Test fun repeatedZeroNeverMakesAStillVisibleCardEmptyAndOtherCardCanProceed()=runBlocking {
        val actual=mutableSetOf<String>()
        val inspections=mutableListOf<String>()
        var otherJoined=false
        val r=ColumnSweepRunner<String>{it}.run(true,actual,
            scan={ColumnScan(if(otherJoined)listOf("A")else listOf("A","B"))},
            mayRetry={true},exempt={false},live={true},process={
                inspections+=it
                val result=observe(it=="B",0)
                if(result.binding!=null){otherJoined=true;CardStep.NEXT}else todayCardOpenStep(result.result,true)
            },recheck={},todayCardInputs=TodayCardInputs())
        assertEquals(ColumnSweepPolicy.MAX_PASSES,inspections.count{it=="A"})
        assertEquals(1,inspections.count{it=="B"})
        assertEquals(setOf("B"),actual)
        assertEquals(1,r.firstAttempts)
        assertEquals(ColumnSweepPolicy.Verdict.NO_PROGRESS,r.verdict)
        assertEquals(listOf("A"),r.pendingReview)
    }

    @Test fun androidFalseThrowOrAcceptedWithoutBindingCannotReplayEvenWhenNormallyRetryable()=runBlocking {
        for(status in 1..3){
            val actual=mutableSetOf<String>()
            val inspected=mutableListOf<String>()
            var bGone=false
            val r=ColumnSweepRunner<String>{it}.run(true,actual,
                scan={ColumnScan(if(bGone)listOf("A")else listOf("A","A","B"))},
                mayRetry={true},exempt={false},live={true},process={
                    inspected+=it
                    val open=observe(true,if(it=="A")status else 0)
                    if(open.binding!=null){bGone=true;CardStep.NEXT}else todayCardOpenStep(open.result,true)
                },recheck={},todayCardInputs=TodayCardInputs())
            assertEquals(listOf("A","B"),inspected)
            assertEquals(setOf("A","B"),actual)
            assertEquals(2,r.firstAttempts)
            assertEquals(ColumnSweepPolicy.Verdict.PENDING_REVIEW,r.verdict)
            assertEquals(listOf("A"),r.pendingReview)
        }
    }

    @Test fun issuedUncertaintyRemainsHeldInARebasedRunnerWithTheSameLiveInputs()=runBlocking {
        val actual=mutableSetOf<String>()
        val liveInputs=TodayCardInputs()
        var emission=0
        suspend fun runPlan()=ColumnSweepRunner<String>{it}.run(true,actual,
            scan={ColumnScan(listOf("A"))},mayRetry={true},exempt={false},live={true},process={
                emission++
                todayCardOpenStep(observe(true,1).result,true)
            },recheck={},todayCardInputs=liveInputs)
        val first=runPlan()
        val second=runPlan()
        assertEquals(1,emission)
        assertEquals(setOf("A"),actual)
        assertEquals(1,first.firstAttempts)
        assertEquals(0,second.firstAttempts)
        assertEquals(ColumnSweepPolicy.Verdict.PENDING_REVIEW,second.verdict)
        assertEquals(listOf("A"),second.pendingReview)
    }

    @Test fun authoritativeScopeNarrowingBeforeOpenDoesNotDebitOrEvaluateAnotherCard()=runBlocking {
        val actual=mutableSetOf<String>()
        var rechecked=false
        val candidates=mutableListOf<String>()
        val result=ColumnSweepRunner<String>{it}.run(true,actual,scan={ColumnScan(listOf("A","B"))},
            mayRetry={true},exempt={false},live={true},process={
                candidates+=it
                cardScopeStopped(proofDriven=true)
            },recheck={rechecked=true},todayCardInputs=TodayCardInputs())
        assertEquals(listOf("A"),candidates)
        assertFalse(rechecked)
        assertTrue(actual.isEmpty())
        assertEquals(0,result.firstAttempts)
        assertNull(result.verdict)
        assertEquals(CardStep.STOP_COLUMN,cardScopeStopped(proofDriven=false))
    }

    @Test fun categoryFailureBeforeOpeningDoesNotConsumeARetryAndRechecksOnlyAProvenList()=runBlocking {
        val actual=mutableSetOf<String>()
        val visits=mutableListOf<String>()
        var navChecks=0
        var aGone=false
        val r=ColumnSweepRunner<String>{it}.run(true,actual,
            scan={ColumnScan(if(aGone)emptyList()else listOf("A"))},
            mayRetry={false},exempt={false},live={true},process={
                visits+=it
                if(visits.size==1)todayPreCardFailure(enteredCardPath=false,hardHold=false){navChecks++;true}!!
                else {aGone=observe(true,0).binding!=null;CardStep.NEXT}
            },recheck={},todayCardInputs=TodayCardInputs())
        assertEquals(listOf("A","A"),visits)
        assertEquals(1,navChecks)
        assertEquals(1,r.firstAttempts)
        assertEquals(setOf("A"),actual)
        assertEquals(ColumnSweepPolicy.Verdict.PASS,r.verdict)
        assertNull(todayPreCardFailure(enteredCardPath=true,hardHold=false){error("after-card may not use the preflight exit")})
        assertEquals(CardStep.NO_CARD_INPUT_STOP,todayPreCardFailure(enteredCardPath=false,hardHold=true){error("hard hold may not probe")})
    }

    @Test fun unverifiedListStopsWithoutItsNextCardAndOnlyActualUnknownDebits()=runBlocking {
        for(issued in listOf(false,true)){
            val actual=mutableSetOf<String>()
            val visited=mutableListOf<String>()
            val r=ColumnSweepRunner<String>{it}.run(true,actual,scan={ColumnScan(listOf("A","B"))},
                mayRetry={true},exempt={false},live={true},process={
                    visited+=it
                    todayCardOpenStep(observe(issued,1).result,false)
                },recheck={error("must not navigate from unverified list")},todayCardInputs=TodayCardInputs())
            assertEquals(listOf("A"),visited)
            assertEquals(if(issued)setOf("A") else emptySet<String>(),actual)
            assertEquals(if(issued)1 else 0,r.firstAttempts)
            assertNull(r.verdict)
        }
    }
}
