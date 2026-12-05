package com.anapocket.auto

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

/**
 * 12/06 02:33 user acceptance (以栏目复查为准), local synthetic lists only: no device, no join, no ad, no reward.
 * BIKE and WALK ticked at 5 km each. Each column is scanned in full, processed, then re-scanned in full; it passes only
 * when the re-scan holds no eligible card that is still actionable. Tags are neither a filter nor an authorisation.
 */
class ColumnSweepAcceptanceTest {
    private val km5=5_000

    /** One synthetic ANA: per column the 参加可能 titles; joining moves a card to 参加中 (it leaves the joinable list). */
    private class FakeAna(lists:Map<Cat,List<String>>,
        /** Joined only on the n-th processing (1 = first). Absent = joined on the first. 0 = never leaves the list. */
        val joinsOn:Map<String,Int> = emptyMap(),
        /** A failed attempt that had dispatched an ad: never retried, kept as 待核实. */
        val dispatchedOnFailure:Set<String> = emptySet(),
        /** Scan numbers (1-based, per column) whose list fails to load / never reaches the bottom. */
        val failingScans:Map<Cat,Set<Int>> = emptyMap(),
        /** Titles ANA only renders from the given scan on (a slow/lazy list): an earlier pass could not see them. */
        val visibleFromScan:Map<String,Int> = emptyMap(),
        /** Already in 参加中 before this run (joined earlier, e.g. by a run whose record was lost). */
        alreadyJoined:Map<Cat,List<String>> = emptyMap()) {
        val joinable=lists.mapValues{it.value.toMutableList()}.toMutableMap()
        val participating=alreadyJoined.mapValues{it.value.toMutableList()}.toMutableMap()
        val processed=mutableMapOf<String,Int>()
        val scans=mutableMapOf<Cat,Int>()
        /** Null = incomplete scan (load failure, bottom not reached): scanFilteredChallenges throws in production. */
        fun scan(cat:Cat):List<String>?{val n=(scans[cat]?:0)+1;scans[cat]=n
            return if(n in failingScans[cat].orEmpty())null else joinable[cat].orEmpty().filter{(visibleFromScan[it]?:1)<=n}}
        fun process(cat:Cat,title:String){
            val n=(processed[title]?:0)+1;processed[title]=n
            val on=joinsOn[title]?:1
            if(on!=0&&n>=on){joinable[cat]!!.remove(title);participating.getOrPut(cat){mutableListOf()}.add(title)}
        }
    }

    private data class ColumnResult(val verdict:ColumnSweepPolicy.Verdict?,val pendingReview:List<String>,val passes:Int)

    /** Mirrors ChallengeBoost.run's column loop: decisions come from ColumnSweepPolicy and CategoryRunSelection only. */
    private fun sweepColumn(ana:FakeAna,cat:Cat,maxMeters:Int,localRecords:MutableMap<String,String> = mutableMapOf()):ColumnResult{
        val attempted=mutableSetOf<String>();val retried=mutableSetOf<String>();var pass=0
        while(true){
            val titles=ana.scan(cat)?:return ColumnResult(null,emptyList(),pass) // never a PASS
            val plan=CategoryRunSelection.plan(titles.mapNotNull{Cards.fromTitle(it)?.copy(cat=cat)},maxMeters)
            val retryable=plan.filter{it.key in attempted&&it.key !in retried&&it.title !in ana.dispatchedOnFailure}.map{it.key}.toSet()
            val step=ColumnSweepPolicy.decide(pass,plan.map{it.key},attempted,retryable,emptySet())
            if(step.verdict!=ColumnSweepPolicy.Verdict.PROCESS)return ColumnResult(step.verdict,step.pendingReview,pass)
            for(card in plan.filter{it.key in step.process}){
                if(card.key in attempted)retried.add(card.key) else attempted.add(card.key)
                ana.process(cat,card.rawTitle)
                // Records are written for some cards only: the column result must not depend on them.
                if(attempted.size%2==0)localRecords[card.key]="JOINED"
            }
            pass++
        }
    }

    private val bike=listOf(
        "自転車で5km移動しよう！",                       // exactly the limit
        "【クーポン】自転車で3km移動しよう！",            // coupon tag in front
        "自転車で2km移動しよう！動画を見てクーポンGET",   // video/coupon wording after the title
        "🎟自転車で1km移動しよう！",                      // emoji tag
        "自転車で5.1km移動しよう！",                      // just over
        "自転車で10km移動しよう！",
        "【毎週月曜日更新】自転車で1週間に30km移動しよう！" // weekly: not a same-day card
    )
    private val walk=listOf(
        "徒歩で5km移動しよう！",
        "【動画を見て最大200pt】徒歩で4km移動しよう！",
        "【クーポン付き】徒歩で500m移動しよう！",
        "【12/6終了】元気にお出かけ💪1日5km歩こう🚶",
        "徒歩で6km移動しよう！",
        "徒歩や自転車で合計2kmのエコ移動をしよう！"         // compound: not a single-mode card
    )

    @Test fun eligibilityIsDistanceOnlyTagsNeitherFilterNorAuthorise(){
        val b=CategoryRunSelection.plan(bike.mapNotNull{Cards.fromTitle(it)?.copy(cat=Cat.BIKE)},km5).map{it.title}
        assertEquals(listOf("🎟自転車で1km移動しよう！","自転車で2km移動しよう！動画を見てクーポンGET","【クーポン】自転車で3km移動しよう！","自転車で5km移動しよう！").map{Dist.normalize(it)},b)
        val w=CategoryRunSelection.plan(walk.mapNotNull{Cards.fromTitle(it)?.copy(cat=Cat.WALK)},km5).map{it.meters}
        assertEquals(listOf(500,4000,5000,5000),w)
        // 5 km itself is in; 5.1 km is out.
        assertEquals(5000,Cards.fromTitle("自転車で5km移動しよう！")!!.meters)
        assertTrue(CategoryRunSelection.plan(listOf(Cards.fromTitle("自転車で5.1km移動しよう！")!!),km5).isEmpty())
        // Weekly/compound stay out by structure, with or without a tag.
        assertNull(Cards.fromTitle("【毎週月曜日更新】自転車で1週間に30km移動しよう！"))
        assertNull(Cards.fromTitle("【毎週更新】自転車で5km移動しよう！"))
        assertNull(Cards.fromTitle("【毎週月曜日更新】移動手段問わず1週間で500km移動しよう！"))
        assertNull(Cards.fromTitle("徒歩や自転車で合計2kmのエコ移動をしよう！"))
        // The tagged card's identity keeps its tag, so two tagged variants never merge.
        assertNotEquals(Cards.fromTitle("【クーポン】自転車で3km移動しよう！")!!.key,Cards.fromTitle("自転車で3km移動しよう！")!!.key)
    }

    @Test fun bothColumnsPassOnlyAfterACompleteReScanFindsNothingLeft(){
        val records=mutableMapOf<String,String>()
        val ana=FakeAna(mapOf(Cat.BIKE to bike,Cat.WALK to walk))
        val b=sweepColumn(ana,Cat.BIKE,km5,records);val w=sweepColumn(ana,Cat.WALK,km5,records)
        assertEquals(ColumnSweepPolicy.Verdict.PASS,b.verdict);assertEquals(ColumnSweepPolicy.Verdict.PASS,w.verdict)
        assertEquals(1,b.passes);assertEquals(1,w.passes) // processed once, then a full re-scan confirmed it
        assertEquals(2,ana.scans[Cat.BIKE]);assertEquals(2,ana.scans[Cat.WALK])
        // Every eligible card, tagged ones and the 5 km card included, moved to 参加中; nothing ineligible was touched.
        assertEquals(4,ana.participating[Cat.BIKE]!!.size);assertEquals(4,ana.participating[Cat.WALK]!!.size)
        assertTrue(ana.joinable[Cat.BIKE]!!.containsAll(listOf("自転車で5.1km移動しよう！","自転車で10km移動しよう！")))
        assertTrue(ana.processed.keys.none{it.contains("5.1km")||it.contains("10km")||it.contains("6km")||it.contains("1週間")||it.contains("合計")})
        // Joined cards are never processed twice.
        assertTrue(ana.processed.values.all{it==1})
        // Local records exist for some cards only; the verdict did not need them.
        assertEquals(4,records.size)
    }

    @Test fun aCardStillJoinableAfterProcessingIsRetriedAndOnlyThenPasses(){
        val ana=FakeAna(mapOf(Cat.BIKE to bike),joinsOn=mapOf("【クーポン】自転車で3km移動しよう！" to 2))
        val r=sweepColumn(ana,Cat.BIKE,km5)
        assertEquals(ColumnSweepPolicy.Verdict.PASS,r.verdict);assertEquals(2,r.passes)
        assertEquals(2,ana.processed["【クーポン】自転車で3km移動しよう！"])
    }

    @Test fun anUnclearCardStaysPendingReviewWithoutBlockingIndependentCards(){
        val stuck="自転車で2km移動しよう！動画を見てクーポンGET"
        val ana=FakeAna(mapOf(Cat.BIKE to bike,Cat.WALK to walk),joinsOn=mapOf(stuck to 0),dispatchedOnFailure=setOf(stuck))
        val b=sweepColumn(ana,Cat.BIKE,km5);val w=sweepColumn(ana,Cat.WALK,km5)
        assertEquals(ColumnSweepPolicy.Verdict.PENDING_REVIEW,b.verdict)
        assertEquals(listOf("BIKE|"+stuck),b.pendingReview)
        assertEquals(1,ana.processed[stuck]) // a dispatched attempt is never replayed
        assertEquals(3,ana.participating[Cat.BIKE]!!.size) // the other BIKE cards still joined
        assertEquals(ColumnSweepPolicy.Verdict.PASS,w.verdict) // and the other column is unaffected
        assertTrue(ColumnSweepPolicy.pending(b.verdict));assertFalse(ColumnSweepPolicy.pending(w.verdict))
    }

    @Test fun aCardThatNeverLeavesWithoutDispatchIsRetriedOnceThenPendingReview(){
        val never="自転車で5km移動しよう！"
        val ana=FakeAna(mapOf(Cat.BIKE to bike),joinsOn=mapOf(never to 0))
        val r=sweepColumn(ana,Cat.BIKE,km5)
        assertEquals(ColumnSweepPolicy.Verdict.PENDING_REVIEW,r.verdict);assertEquals(2,ana.processed[never])
        assertEquals(3,ana.participating[Cat.BIKE]!!.size)
    }

    @Test fun loadFailureOrAnUnfinishedScanIsNeverASuccess(){
        // First scan fails: nothing claimed.
        assertNull(sweepColumn(FakeAna(mapOf(Cat.BIKE to bike),failingScans=mapOf(Cat.BIKE to setOf(1))),Cat.BIKE,km5).verdict)
        // Processing done but the re-scan fails: still no PASS.
        val ana=FakeAna(mapOf(Cat.WALK to walk),failingScans=mapOf(Cat.WALK to setOf(2)))
        assertNull(sweepColumn(ana,Cat.WALK,km5).verdict);assertTrue(ColumnSweepPolicy.pending(null))
        // Production scan end: a list that still scrolls, still loads or showed nothing is not finished.
        assertFalse(ChallengeScanPolicy.verifiedJoinableEnd(3,true,false,4,false))
        assertFalse(ChallengeScanPolicy.verifiedJoinableEnd(3,false,true,4,false))
        assertFalse(ChallengeScanPolicy.verifiedJoinableEnd(2,false,false,4,false))
        assertFalse(ChallengeScanPolicy.verifiedJoinableEnd(3,false,false,0,false))
        assertTrue(ChallengeScanPolicy.verifiedJoinableEnd(3,false,false,4,false))
        assertEquals(ChallengeScanStatus.SCAN_FAILED,ChallengeScanPolicy.finish(false,true,false,true,4,false))
        assertEquals(ChallengeScanStatus.PARTIALLY_COMPLETED,ChallengeScanPolicy.finish(true,true,false,true,4,ColumnSweepPolicy.pending(ColumnSweepPolicy.Verdict.PENDING_REVIEW)))
        assertEquals(ChallengeScanStatus.COMPLETED,ChallengeScanPolicy.finish(true,true,false,true,4,ColumnSweepPolicy.pending(ColumnSweepPolicy.Verdict.PASS)))
    }

    @Test fun repeatedPassesWithoutProgressStopAndNeverPass(){
        // A list that keeps offering new eligible cards on every re-scan.
        var n=0
        val step=generateSequence{ColumnSweepPolicy.decide(n,listOf("BIKE|new$n"),(0 until n).map{"BIKE|new$it"}.toSet(),emptySet(),emptySet()).also{n++}}
            .first{it.verdict!=ColumnSweepPolicy.Verdict.PROCESS}
        assertEquals(ColumnSweepPolicy.Verdict.NO_PROGRESS,step.verdict);assertEquals(ColumnSweepPolicy.MAX_PASSES+1,n)
        // What is still open is listed as unfinished, not dropped.
        assertEquals(listOf("BIKE|new${ColumnSweepPolicy.MAX_PASSES}"),step.pendingReview)
        assertTrue(ColumnSweepPolicy.pending(step.verdict))
    }

    @Test fun reconciliationUsesOfficialStateNotLocalRecords(){
        // Joined (absent from 参加可能) → PASS even with zero local records; present without a record → processed.
        assertEquals(ColumnSweepPolicy.Verdict.PASS,ColumnSweepPolicy.decide(1,emptyList(),setOf("BIKE|a"),emptySet(),emptySet()).verdict)
        assertEquals(listOf("BIKE|b"),ColumnSweepPolicy.decide(0,listOf("BIKE|b"),emptySet(),emptySet(),emptySet()).process)
        // Last evening's hand-over is neither joined again nor a column issue.
        assertEquals(ColumnSweepPolicy.Verdict.PASS,ColumnSweepPolicy.decide(0,listOf("BIKE|r"),emptySet(),emptySet(),setOf("BIKE|r")).verdict)
        // A pending-review card is reported while independent cards are still processed in the same pass.
        val s=ColumnSweepPolicy.decide(1,listOf("BIKE|u","BIKE|v"),setOf("BIKE|u"),emptySet(),emptySet())
        assertEquals(ColumnSweepPolicy.Verdict.PROCESS,s.verdict);assertEquals(listOf("BIKE|v"),s.process);assertEquals(listOf("BIKE|u"),s.pendingReview)
    }

    /** ① Record missing but already joined: ANA's 参加中 owns it, it is not in 参加可能, so it is never processed again. */
    @Test fun alreadyJoinedWithoutAnyLocalRecordIsNeverJoinedAgain(){
        val joinedEarlier=listOf("自転車で5km移動しよう！","【クーポン】自転車で3km移動しよう！")
        val ana=FakeAna(mapOf(Cat.BIKE to bike-joinedEarlier),alreadyJoined=mapOf(Cat.BIKE to joinedEarlier))
        val records=mutableMapOf<String,String>() // no record of the earlier joins at all
        val r=sweepColumn(ana,Cat.BIKE,km5,records)
        assertEquals(ColumnSweepPolicy.Verdict.PASS,r.verdict)
        joinedEarlier.forEach{assertNull("re-joined: $it",ana.processed[it])}
        assertEquals(setOf("🎟自転車で1km移動しよう！","自転車で2km移動しよう！動画を見てクーポンGET"),ana.processed.keys)
        assertEquals(4,ana.participating[Cat.BIKE]!!.size)
    }

    /** ② A boundary or tagged card the first pass could not see keeps the column open until a re-scan has handled it. */
    @Test fun cardsMissedByTheFirstPassAreFoundByTheReScanBeforeAnyPass(){
        val late=mapOf("自転車で5km移動しよう！" to 2,"【クーポン】自転車で3km移動しよう！" to 2,"【動画を見て最大200pt】徒歩で4km移動しよう！" to 2)
        val ana=FakeAna(mapOf(Cat.BIKE to bike,Cat.WALK to walk),visibleFromScan=late)
        val b=sweepColumn(ana,Cat.BIKE,km5);val w=sweepColumn(ana,Cat.WALK,km5)
        assertEquals(ColumnSweepPolicy.Verdict.PASS,b.verdict);assertEquals(2,b.passes);assertEquals(3,ana.scans[Cat.BIKE])
        assertEquals(ColumnSweepPolicy.Verdict.PASS,w.verdict);assertEquals(4,ana.participating[Cat.WALK]!!.size)
        late.keys.forEach{assertEquals("handled once: $it",1,ana.processed[it])}
        // A list whose only titles are tagged dailies is read as cards, never as "only non-daily" (empty end refused).
        assertFalse(ChallengeScanPolicy.onlyKnownNonDaily(listOf("【クーポン】自転車で3km移動しよう！")))
        assertNotNull(Cards.fromTitle("【クーポン】自転車で3km移動しよう！"))
        // The first pass alone is not a pass: it still had work, and only a complete re-scan can decide.
        assertEquals(ColumnSweepPolicy.Verdict.PROCESS,ColumnSweepPolicy.decide(0,listOf("BIKE|a"),emptySet(),emptySet(),emptySet()).verdict)
    }

    /** ③ One card that never progresses: the rest of its column and other columns finish; it is listed unfinished; bounded. */
    @Test fun oneStuckCardIsListedUnfinishedWhileEverythingElseCompletesWithoutLooping(){
        val stuckBike="自転車で5km移動しよう！";val stuckWalk="【クーポン付き】徒歩で500m移動しよう！"
        val ana=FakeAna(mapOf(Cat.BIKE to bike,Cat.WALK to walk),joinsOn=mapOf(stuckBike to 0,stuckWalk to 0),dispatchedOnFailure=setOf(stuckWalk))
        val b=sweepColumn(ana,Cat.BIKE,km5);val w=sweepColumn(ana,Cat.WALK,km5)
        assertEquals(ColumnSweepPolicy.Verdict.PENDING_REVIEW,b.verdict);assertEquals(listOf("BIKE|$stuckBike"),b.pendingReview)
        assertEquals(ColumnSweepPolicy.Verdict.PENDING_REVIEW,w.verdict);assertEquals(listOf("WALK|$stuckWalk"),w.pendingReview)
        assertEquals(2,ana.processed[stuckBike]) // nothing dispatched: one retry, then listed
        assertEquals(1,ana.processed[stuckWalk]) // dispatched: never replayed
        assertEquals(3,ana.participating[Cat.BIKE]!!.size);assertEquals(3,ana.participating[Cat.WALK]!!.size)
        assertTrue(ana.scans.values.all{it<=ColumnSweepPolicy.MAX_PASSES+1})
        assertEquals(ChallengeScanStatus.PARTIALLY_COMPLETED,ChallengeScanPolicy.finish(true,true,false,true,4,ColumnSweepPolicy.pending(b.verdict)))
    }

    @Test fun joinStateAndRewardStateAreDistinct(){
        val today=LocalDate.of(2026,12,6)
        // The join list's same-day deadline is not a reward status, and a reward status is not a join deadline.
        assertTrue(DailyCardDeadline.matches("2026/12/6まで","2026-12-06"))
        assertNull(RewardClaimPolicy.cardDeadline("2026/12/6まで",today))
        assertFalse(DailyCardDeadline.matches("12/6まで報酬を受け取りましょう！","2026-12-06"))
        assertEquals(today,RewardClaimPolicy.cardDeadline("12/6まで報酬を受け取りましょう！",today))
        assertTrue(RewardClaimPolicy.claimed("報酬受け取り済み"));assertFalse(RewardClaimPolicy.claimed("12/6まで報酬を受け取りましょう！"))
        // A reward-ready card lives in 参加中, never in 参加可能: it cannot reopen a passed column.
        val ana=FakeAna(mapOf(Cat.WALK to walk));sweepColumn(ana,Cat.WALK,km5)
        assertEquals(ColumnSweepPolicy.Verdict.PASS,sweepColumn(ana,Cat.WALK,km5).verdict)
    }
}
