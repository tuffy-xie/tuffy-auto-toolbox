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

    @Test fun actualConfiguredAndAdmittedCapNoWideningDuringWork() {
        assertTrue(TodayMenuProof.inEffectiveRange(5000,10000,5000))
        assertFalse(TodayMenuProof.inEffectiveRange(5000,10000,5001))
        assertFalse(TodayMenuProof.inEffectiveRange(5000,10000,7000))
        assertFalse(TodayMenuProof.inEffectiveRange(5000,3000,5000))
        assertFalse(TodayMenuProof.inEffectiveRange(null,10000,5000))
    }

    @Test fun orderAndVerifiedDisappearanceNotCountChangeControlRetryStreak() {
        assertFalse(TodayMenuProof.overlaps(listOf("a","b","c"),listOf("a","d")))
        assertTrue(TodayMenuProof.overlaps(listOf("a","b","c"),listOf("b","c","d")))
        val a="a".repeat(64)
        val b="b".repeat(64)
        fun snap(dist:Int=5000,ids:String)= "menu-v1|WALK:"+dist+":"+ids+"|12|?"
        assertFalse(RoutineRetry.nativeProgress(snap(ids=a),snap(ids=a+"+"+b)))
        assertFalse(RoutineRetry.nativeProgress(snap(ids=a),snap(ids="?")))
        assertFalse(RoutineRetry.nativeProgress(snap(ids=a),snap(10000,ids="empty")))
        assertFalse(RoutineRetry.nativeProgress(snap(ids=a),snap(ids=b)))
        assertTrue(RoutineRetry.nativeProgress(snap(ids=a+"+"+b),snap(ids=b)))
        assertTrue(RoutineRetry.nativeProgress(snap(ids=a),snap(ids="empty")))
        assertNull(RoutineRetryPolicy.nextDelay("BLOCKED","Today menu unverified",false,3,2,90,false,true))
    }

    @Test fun actualNativeOrdinalCoverageRejectsSkippedRowAndAllowsCompact(){
        val compact=TodayMenuProof.NativeCoverage()
        compact.page(1,listOf("0|only 7km|2026/12/11"))
        assertTrue(compact.whole())
        val good=TodayMenuProof.NativeCoverage()
        good.page(4,listOf("0|one","1|two"))
        good.page(4,listOf("1|two","2|three","3|four"))
        assertTrue(good.whole())
        val gap=TodayMenuProof.NativeCoverage()
        gap.page(4,listOf("0|one","1|two"))
        gap.page(4,listOf("1|two","3|four"))
        assertFalse(gap.whole())
        val replace=TodayMenuProof.NativeCoverage()
        replace.page(3,listOf("0|one","1|old"))
        replace.page(3,listOf("1|new","2|three"))
        assertFalse(replace.whole())
    }

    @Test fun nativeVerifiedTodayRouteDoesNotDependOnGlobalOldMaxOrUnknownLogs(){
        val root=listOf(java.io.File("src/main/java/com/anapocket/auto"),java.io.File("app/src/main/java/com/anapocket/auto")).first{it.isDirectory}
        val max=java.io.File(root,"MaxBoostCoordinator.kt").readText()
        val begin=max.substringAfter("internal fun beginVerifiedToday").substringBefore("@Synchronized fun begin(")
        assertTrue(begin.contains("existingDayReviewRow"))
        assertTrue(begin.contains("exact()"))
        assertFalse(begin.contains("pending("))
        val live=max.substringAfter("internal data class CurrentTravelQueueProof").substringBefore("object MaxBoostCompletionStore")
        assertTrue(live.contains("verifiedToday||NativeResumeEpisode.pendingEdgeFingerprint"))
        val ch=java.io.File(root,"ChallengeBoost.kt").readText()
        assertTrue(ch.contains("NativeResumeEpisode.mayStillOwnVisiblePrompt(svc,date)"))
        assertTrue(ch.contains("CurrentOfficialResume.legacyRenewed"))
        assertTrue(ch.contains("if(menuMode)null else MaxBoostCompletionStore.pending"))
        val freshness=java.io.File(root,"ChallengeScanStore.kt").readText()
        assertTrue(freshness.contains("resumeObservationSession==it.observationSession"))
    }
    @Test fun genuineMixedTodayNativeCardsAreNotRelabelledToTheSelectedColumn(){
        val date="2026-12-11"
        val period="2026/12/11まで"
        val walk=NativeCardText("徒歩で5kmチャレンジしよう！",period)
        val car=NativeCardText("車で3kmチャレンジしよう！",period)
        val notReadable=NativeCardText("認証不明のカード",null)
        val mixed=TodayColumnFilter.read(listOf(walk,car),date,Cat.WALK,5000,verifiedCategory=true)
        assertEquals(listOf(Cat.WALK),mixed.cards.map{it.cat})
        assertTrue(mixed.unclear.isEmpty()&&mixed.fixed.isEmpty())
        assertTrue(TodayColumnFilter.knownOutsideCategory(car.title,Cat.WALK))
        assertFalse(TodayColumnFilter.knownOutsideCategory(notReadable.title,Cat.WALK))
        assertTrue(TodayColumnFilter.read(listOf(car),date,Cat.WALK,5000,verifiedCategory=true).cards.isEmpty())
        assertTrue(TodayColumnFilter.read(listOf(notReadable),date,Cat.WALK,5000,verifiedCategory=true).fixed.isNotEmpty())
    }
    @Test fun mergedRetryCombinesNativeAdsWithSameScopeMenuWithoutGuessingProgress(){
        val a="a".repeat(64);val b="b".repeat(64)
        fun stamp(cards:String,count:Int,cap:Int=5000)="menu-v1|WALK:$cap:$cards|$count|?"
        assertTrue(RoutineRetry.nativeProgress(stamp("?",5),stamp("?",9)))
        assertTrue(RoutineRetry.nativeProgress(stamp("?",9),stamp("?",13)))
        assertFalse(RoutineRetry.nativeProgress(stamp("?",13),stamp("?",-1)))
        assertFalse(RoutineRetry.nativeProgress(stamp(a,13),stamp(b,13)))
        assertFalse(RoutineRetry.nativeProgress(stamp(a,13),stamp("empty",13,7000)))
        assertTrue(RoutineRetry.nativeProgress(stamp(a+"+"+b,13),stamp(b,13)))
        assertEquals(0,RoutineRetry.noProgressStalls(1,"old|seven|fields|not|a|menu|baseline",stamp("?",13),false,false))
        assertEquals(0,RoutineRetry.noProgressStalls(1,stamp("?",-1),stamp("?",13),false,true))
        assertEquals(2,RoutineRetry.noProgressStalls(1,stamp("?",13),stamp("?",13),false,false))
        val corrupt=DayReceiptFacts.readableCounter("2026-12-12"){org.json.JSONObject("{")}
        assertNull(corrupt.official);assertFalse(corrupt.complete)
        assertEquals(DayReceiptFacts.CountSource.UNPROVEN,corrupt.source)
    }
}
