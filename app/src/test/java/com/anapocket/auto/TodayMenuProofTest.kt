package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class TodayMenuProofTest {
    private val day="2026-12-11"
    private val scope=TodayMenuProof.Scope(day,Cat.WALK,5000)
    private fun item(meters:Int,title:String="walking "+meters)=ChallengeCard(Cat.WALK,title,meters,title)

    @Test fun boundedSweepFollowsHiddenEligibleCardIncludingFiveKmBeforeAnEmptyVerdict()=runBlocking {
        val visited=mutableListOf<Int>()
        val eligible=CategoryRunSelection.plan(listOf(item(7000),item(5000)),scope.cap)
        val verdicts=mutableListOf<TodayMenuProof.State>()
        var scan=0
        val result=ColumnSweepRunner<ChallengeCard>{it.key}.run(true,mutableSetOf(),scan={
            val cards=when(scan++){
                0->eligible
                else->emptyList()
            }
            val snap=ColumnScan(cards)
            verdicts+=TodayMenuProof.decide(scope,snap,true,true,true,cards.isEmpty()).state
            snap
        },mayRetry={true},exempt={false},live={true},process={visited+=it.meters!!;CardStep.NEXT},recheck={})
        assertEquals(listOf(5000),visited)
        assertEquals(listOf(TodayMenuProof.State.REMAINING,TodayMenuProof.State.EMPTY),verdicts)
        assertEquals(ColumnSweepPolicy.Verdict.PASS,result.verdict)
    }

    @Test fun onlyCompleteFreshOwnedEmptyMenuCounts(){
        val noRows=ColumnScan<ChallengeCard>(emptyList())
        val official=TodayMenuProof.decide(scope,noRows,full=true,freshDay=true,live=true,emptyTail=true)
        assertEquals(TodayMenuProof.State.EMPTY,official.state)
        assertEquals(TodayMenuProof.State.UNKNOWN,TodayMenuProof.decide(scope,noRows,false,true,true,true).state)
        assertEquals(TodayMenuProof.State.UNKNOWN,TodayMenuProof.decide(scope,noRows,true,false,true,true).state)
        assertEquals(TodayMenuProof.State.UNKNOWN,TodayMenuProof.decide(scope,noRows,true,true,false,true).state)
        assertEquals(TodayMenuProof.State.UNKNOWN,TodayMenuProof.decide(scope,noRows,true,true,true,false).state)
        assertEquals(TodayMenuProof.State.UNKNOWN,
            TodayMenuProof.decide(scope,ColumnScan(emptyList(),listOf("unknown distance")),true,true,true,true).state)
        assertFalse(TodayMenuProof.overlaps(listOf("same","same"),listOf("same","new")))
        assertFalse(TodayMenuProof.overlaps(listOf("p1"),listOf("p2")))
        assertTrue(TodayMenuProof.overlaps(listOf("p1","edge"),listOf("edge","p2")))
    }

    @Test fun sameAmountDifferentVerifiedTasksChangesMeaningfulProgressFingerprint(){
        fun fingerprint(c:ChallengeCard)=TodayMenuProof.decide(scope,ColumnScan(listOf(c)),true,true,true,false).fingerprint
        assertNotEquals(fingerprint(item(5000,"first")),fingerprint(item(5000,"second")))
        assertNotNull(fingerprint(item(5000)))
    }
}
