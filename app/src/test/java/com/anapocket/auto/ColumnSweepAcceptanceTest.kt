package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

/**
 * 12/06 02:33 / 02:35 / 02:58 user acceptance (以栏目复查为准), local synthetic lists only: no device, join, ad or reward.
 * BIKE and WALK ticked at 5 km each. The column loop under test is the production [ColumnSweepRunner] and the column read
 * is the production [TodayColumnFilter] + [CategoryRunSelection] (Codex review 12/06 D); only ANA itself is simulated.
 */
class ColumnSweepAcceptanceTest {
    private val km5=5_000
    private val date="2026-12-06"
    private val today="2026/12/6まで"
    private val tomorrow="2026/12/7まで"

    /** One synthetic ANA list entry: the title and its own native deadline (null = not readable). */
    private data class Entry(val title:String,val deadline:String?)

    /** One synthetic ANA: per column the 参加可能 entries; joining moves the entry to 参加中 (it leaves the joinable list). */
    private class FakeAna(lists:Map<Cat,List<Entry>>,
        /** Joined only on the n-th processing (1 = first). Absent = joined on the first. 0 = never leaves the list. */
        val joinsOn:Map<String,Int> = emptyMap(),
        /** A failed attempt that had dispatched an ad (the ledger row then has ads). */
        val dispatchedOnFailure:Set<String> = emptySet(),
        /** Scan numbers (1-based, per column) whose list fails to load / never reaches the bottom. */
        val failingScans:Map<Cat,Set<Int>> = emptyMap(),
        /** Titles ANA only renders from the given scan on (a slow list): an earlier pass could not see them. */
        val visibleFromScan:Map<String,Int> = emptyMap(),
        /** Titles whose deadline node is unreadable until the given scan (card cut at the screen edge, etc.). */
        val deadlineReadableFromScan:Map<String,Int> = emptyMap(),
        /** Already in 参加中 before this run (joined earlier, e.g. by a run whose record was lost). */
        alreadyJoined:Map<Cat,List<String>> = emptyMap()) {
        val joinable=lists.mapValues{it.value.toMutableList()}.toMutableMap()
        val participating=alreadyJoined.mapValues{it.value.toMutableList()}.toMutableMap()
        val processed=mutableMapOf<String,Int>()
        val scans=mutableMapOf<Cat,Int>()
        /** Keys whose ledger row has an ad (joined, or dispatched and failed). */
        val ledgerWithAds=mutableSetOf<String>()
        fun scan(cat:Cat):List<NativeCardText>?{val n=(scans[cat]?:0)+1;scans[cat]=n
            if(n in failingScans[cat].orEmpty())return null
            return joinable[cat].orEmpty().filter{(visibleFromScan[it.title]?:1)<=n}
                .map{NativeCardText(it.title,if((deadlineReadableFromScan[it.title]?:1)<=n)it.deadline else null)}}
        fun process(cat:Cat,card:ChallengeCard,todayDeadline:String){
            val title=card.rawTitle;val n=(processed[title]?:0)+1;processed[title]=n
            val on=joinsOn[title]?:1
            if(on!=0&&n>=on){
                // ANA joins the card that was opened: today's entry of this exact title, never tomorrow's twin.
                val e=joinable[cat]!!.first{it.title==title&&it.deadline==todayDeadline}
                joinable[cat]!!.remove(e);participating.getOrPut(cat){mutableListOf()}.add(title);ledgerWithAds.add(card.key)
            }else if(title in dispatchedOnFailure)ledgerWithAds.add(card.key)
        }
    }

    private fun sweepColumn(ana:FakeAna,cat:Cat,maxMeters:Int,attempted:MutableSet<String> = mutableSetOf(),
        handedOver:Set<String> = emptySet(),onDate:String=date,deadlineToday:String=today):ColumnSweepResult = runBlocking {
        try{
            ColumnSweepRunner<ChallengeCard>{it.key}.run(true,attempted,
                scan={
                    val entries=ana.scan(cat)?:error("filtered_scan_budget_exhausted_$cat")
                    val read=TodayColumnFilter.read(entries,onDate,cat,maxMeters)
                    ColumnScan(CategoryRunSelection.plan(read.cards,maxMeters),TodayColumnFilter.stillUnclear(read.unclear,read.fixed,read.cards.map{it.title}))
                },
                mayRetry={it.key !in ana.ledgerWithAds},
                exempt={it.key in handedOver},
                live={true},
                process={card->ana.process(cat,card,deadlineToday);CardStep.NEXT},
                recheck={})
        }catch(e:IllegalStateException){ColumnSweepResult(null,emptyList(),-1,0)} // production: SCAN_FAILED, never a PASS
    }

    private fun e(title:String,deadline:String?=today)=Entry(title,deadline)
    private val bike=listOf(
        e("自転車で5km移動しよう！"),                        // exactly the limit
        e("【クーポン】自転車で3km移動しよう！"),             // coupon tag in front
        e("自転車で2km移動しよう！動画を見てクーポンGET"),    // video/coupon wording after the title
        e("🎟自転車で1km移動しよう！"),                       // emoji tag
        e("自転車で5.1km移動しよう！"),                       // just over
        e("自転車で10km移動しよう！"),
        e("【毎週月曜日更新】自転車で1週間に30km移動しよう！","2026/12/7まで") // weekly
    )
    private val walk=listOf(
        e("徒歩で5km移動しよう！"),
        e("【動画を見て最大200pt】徒歩で4km移動しよう！"),
        e("【クーポン付き】徒歩で500m移動しよう！"),
        e("【12/6終了】元気にお出かけ💪1日5km歩こう🚶"),
        e("徒歩で6km移動しよう！"),
        e("徒歩や自転車で合計2kmのエコ移動をしよう！")         // compound: not a single-mode card
    )
    private fun lists()=mapOf(Cat.BIKE to bike,Cat.WALK to walk)
    private fun read(entries:List<Entry>,cat:Cat)=CategoryRunSelection.plan(TodayColumnFilter.read(entries.map{NativeCardText(it.title,it.deadline)},date,cat,km5).cards,km5)

    @Test fun eligibilityIsDistanceOnlyTagsNeitherFilterNorAuthorise(){
        assertEquals(listOf("🎟自転車で1km移動しよう！","自転車で2km移動しよう！動画を見てクーポンGET","【クーポン】自転車で3km移動しよう！","自転車で5km移動しよう！"),
            read(bike,Cat.BIKE).map{it.title})
        assertEquals(listOf(500,4000,5000,5000),read(walk,Cat.WALK).map{it.meters})
        assertEquals(5000,Cards.fromTodayTitle("自転車で5km移動しよう！")!!.meters)
        assertTrue(CategoryRunSelection.plan(listOf(Cards.fromTodayTitle("自転車で5.1km移動しよう！")!!),km5).isEmpty())
        // Weekly/monthly/compound stay out by structure, tagged or not (Codex review C).
        for(t in listOf("【毎週月曜日更新】自転車で1週間に30km移動しよう！","【毎週更新】自転車で5km移動しよう！","【毎週月曜日更新】移動手段問わず1週間で500km移動しよう！",
            "徒歩や自転車で合計2kmのエコ移動をしよう！","【毎週更新】元気にお出かけ💪1日5km歩こう🚶","【クーポン】徒歩で5km・自転車で5km移動しよう！","【1ヶ月チャレンジ】徒歩で5km移動しよう！"))
            assertNull(t,Cards.fromTodayTitle(t))
        // Same weekly markers for the empty-list proof.
        assertTrue(ChallengeScanPolicy.onlyKnownNonDaily(listOf("【週間チャレンジ】徒歩で30km移動しよう！")))
        assertFalse(ChallengeScanPolicy.onlyKnownNonDaily(listOf("【クーポン】自転車で3km移動しよう！")))
        // Tags are read only on today's travel list: tomorrow reservation and every other strict caller are unchanged.
        assertNull(Cards.fromTitle("【クーポン】自転車で3km移動しよう！"));assertNull(Cards.fromTitle("🎟自転車で1km移動しよう！"))
        assertEquals(3000,Cards.fromTitle("自転車で3km移動しよう！")!!.meters)
        // A tag's own number is not the card's distance.
        assertEquals(5000,Cards.fromTodayTitle("【1km達成で+10pt】自転車で5km移動しよう！")!!.meters)
        // The tagged card keeps its own identity.
        assertNotEquals(Cards.fromTodayTitle("【クーポン】自転車で3km移動しよう！")!!.key,Cards.fromTodayTitle("自転車で3km移動しよう！")!!.key)
    }

    @Test fun bothColumnsPassOnlyAfterACompleteReScanFindsNothingLeft(){
        val ana=FakeAna(lists())
        val b=sweepColumn(ana,Cat.BIKE,km5);val w=sweepColumn(ana,Cat.WALK,km5)
        assertEquals(ColumnSweepPolicy.Verdict.PASS,b.verdict);assertEquals(ColumnSweepPolicy.Verdict.PASS,w.verdict)
        assertEquals(1,b.passes);assertEquals(1,w.passes);assertEquals(2,ana.scans[Cat.BIKE]);assertEquals(2,ana.scans[Cat.WALK])
        assertEquals(4,b.firstAttempts);assertEquals(4,w.firstAttempts)
        assertEquals(4,ana.participating[Cat.BIKE]!!.size);assertEquals(4,ana.participating[Cat.WALK]!!.size)
        assertTrue(ana.processed.keys.none{it.contains("5.1km")||it.contains("10km")||it.contains("6km")||it.contains("1週間")||it.contains("合計")})
        assertTrue(ana.processed.values.all{it==1}) // joined cards are never processed twice
    }

    /** ① Record missing but already joined: ANA's 参加中 owns it, it is not in 参加可能, so it is never processed again. */
    @Test fun alreadyJoinedWithoutAnyLocalRecordIsNeverJoinedAgain(){
        val joinedEarlier=listOf("自転車で5km移動しよう！","【クーポン】自転車で3km移動しよう！")
        val ana=FakeAna(mapOf(Cat.BIKE to bike.filter{it.title !in joinedEarlier}),alreadyJoined=mapOf(Cat.BIKE to joinedEarlier))
        assertTrue(ana.ledgerWithAds.isEmpty()) // no local record of the earlier joins at all
        val r=sweepColumn(ana,Cat.BIKE,km5)
        assertEquals(ColumnSweepPolicy.Verdict.PASS,r.verdict)
        joinedEarlier.forEach{assertNull("re-joined: $it",ana.processed[it])}
        assertEquals(setOf("🎟自転車で1km移動しよう！","自転車で2km移動しよう！動画を見てクーポンGET"),ana.processed.keys)
    }

    /** ② A boundary or tagged card the first pass could not see keeps the column open until a re-scan has handled it. */
    @Test fun cardsMissedByTheFirstPassAreFoundByTheReScanBeforeAnyPass(){
        val late=mapOf("自転車で5km移動しよう！" to 2,"【クーポン】自転車で3km移動しよう！" to 2,"【動画を見て最大200pt】徒歩で4km移動しよう！" to 2)
        val ana=FakeAna(lists(),visibleFromScan=late)
        val b=sweepColumn(ana,Cat.BIKE,km5);val w=sweepColumn(ana,Cat.WALK,km5)
        assertEquals(ColumnSweepPolicy.Verdict.PASS,b.verdict);assertEquals(2,b.passes);assertEquals(3,ana.scans[Cat.BIKE])
        assertEquals(ColumnSweepPolicy.Verdict.PASS,w.verdict);assertEquals(4,ana.participating[Cat.WALK]!!.size)
        late.keys.forEach{assertEquals("handled once: $it",1,ana.processed[it])}
    }

    /** ② Codex review A: a readable 6 km card next to a 5 km coupon card whose deadline never reads is not a PASS. */
    @Test fun anUnplacedSameDayCandidateNeverLetsTheColumnPass(){
        val hidden="【クーポン】自転車で5km移動しよう！"
        val ana=FakeAna(mapOf(Cat.BIKE to listOf(e("自転車で6km移動しよう！"),e(hidden),e("自転車で2km移動しよう！"))),deadlineReadableFromScan=mapOf(hidden to 99))
        val r=sweepColumn(ana,Cat.BIKE,km5)
        assertEquals(ColumnSweepPolicy.Verdict.PENDING_REVIEW,r.verdict)
        assertEquals(listOf(ColumnSweepPolicy.UNCLEAR_PREFIX+hidden),r.pendingReview)
        assertEquals(1,ana.processed["自転車で2km移動しよう！"]) // the independent card was still joined
        assertNull(ana.processed[hidden])                     // never joined while its date is unknown
        // A card whose deadline reads only on a later scan is placed and processed then; but (Codex review B6 (2)) that
        // later scan's card may be another instance of the title, so the first scan's unclear one stays 待核実 (never a PASS).
        val ana2=FakeAna(mapOf(Cat.BIKE to listOf(e(hidden),e("自転車で2km移動しよう！"))),deadlineReadableFromScan=mapOf(hidden to 2))
        val r2=sweepColumn(ana2,Cat.BIKE,km5)
        assertEquals(ColumnSweepPolicy.Verdict.PENDING_REVIEW,r2.verdict);assertEquals(1,ana2.processed[hidden])
        assertEquals(listOf(ColumnSweepPolicy.UNCLEAR_PREFIX+hidden),r2.pendingReview)
        // A same-day card whose title cannot be placed is 待核实, not dropped (old behaviour: warning only).
        val odd="ANAで5km移動して最大200pt"
        val ana3=FakeAna(mapOf(Cat.WALK to listOf(e(odd),e("徒歩で1km移動しよう！"))))
        val r3=sweepColumn(ana3,Cat.WALK,km5)
        assertEquals(ColumnSweepPolicy.Verdict.PENDING_REVIEW,r3.verdict);assertEquals(listOf(ColumnSweepPolicy.UNCLEAR_PREFIX+odd),r3.pendingReview)
        assertEquals(1,ana3.processed["徒歩で1km移動しよう！"])
    }

    @Test fun loadFailureOrAnUnfinishedScanIsNeverASuccess(){
        assertNull(sweepColumn(FakeAna(lists(),failingScans=mapOf(Cat.BIKE to setOf(1))),Cat.BIKE,km5).verdict)
        val ana=FakeAna(lists(),failingScans=mapOf(Cat.WALK to setOf(2)))
        assertNull(sweepColumn(ana,Cat.WALK,km5).verdict);assertTrue(ColumnSweepPolicy.pending(null))
        // A stopped run (no final re-scan) is never a PASS either.
        val stopped=runBlocking{var n=0
            ColumnSweepRunner<String>{it}.run(true,mutableSetOf(),scan={ColumnScan(listOf("BIKE|a","BIKE|b"))},mayRetry={true},exempt={false},
                live={n<1},process={n++;CardStep.NEXT},recheck={})}
        assertNull(stopped.verdict)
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

    @Test fun aCardStillJoinableAfterProcessingIsRetriedAndOnlyThenPasses(){
        val ana=FakeAna(lists(),joinsOn=mapOf("【クーポン】自転車で3km移動しよう！" to 2))
        val r=sweepColumn(ana,Cat.BIKE,km5)
        assertEquals(ColumnSweepPolicy.Verdict.PASS,r.verdict);assertEquals(2,r.passes)
        assertEquals(2,ana.processed["【クーポン】自転車で3km移動しよう！"])
        assertEquals(4,r.firstAttempts) // a retry is not a second card
    }

    /** ③ One card that never progresses: the rest of its column and other columns finish; it is listed unfinished; bounded. */
    @Test fun oneStuckCardIsListedUnfinishedWhileEverythingElseCompletesWithoutLooping(){
        val stuckBike="自転車で5km移動しよう！";val stuckWalk="【クーポン付き】徒歩で500m移動しよう！"
        val ana=FakeAna(lists(),joinsOn=mapOf(stuckBike to 0,stuckWalk to 0),dispatchedOnFailure=setOf(stuckWalk))
        val b=sweepColumn(ana,Cat.BIKE,km5);val w=sweepColumn(ana,Cat.WALK,km5)
        assertEquals(ColumnSweepPolicy.Verdict.PENDING_REVIEW,b.verdict);assertEquals(listOf("BIKE|$stuckBike"),b.pendingReview)
        assertEquals(ColumnSweepPolicy.Verdict.PENDING_REVIEW,w.verdict);assertEquals(listOf("WALK|$stuckWalk"),w.pendingReview)
        assertEquals(2,ana.processed[stuckBike]) // nothing dispatched: one retry, then listed
        assertEquals(1,ana.processed[stuckWalk]) // dispatched: never replayed
        assertEquals(3,ana.participating[Cat.BIKE]!!.size);assertEquals(3,ana.participating[Cat.WALK]!!.size)
        assertTrue(ana.scans.values.all{it<=ColumnSweepPolicy.MAX_PASSES+1})
        assertEquals(ChallengeScanStatus.PARTIALLY_COMPLETED,ChallengeScanPolicy.finish(true,true,false,true,4,ColumnSweepPolicy.pending(b.verdict)))
    }

    @Test fun repeatedPassesWithoutProgressStopListTheRestAndNeverPass(){
        // A list that keeps offering a new eligible card on every re-scan.
        var n=0
        val r=runBlocking{ColumnSweepRunner<String>{it}.run(true,mutableSetOf(),scan={ColumnScan(listOf("BIKE|new$n"))},mayRetry={false},exempt={false},
            live={true},process={n++;CardStep.NEXT},recheck={})}
        assertEquals(ColumnSweepPolicy.Verdict.NO_PROGRESS,r.verdict);assertEquals(ColumnSweepPolicy.MAX_PASSES,n)
        assertEquals(listOf("BIKE|new${ColumnSweepPolicy.MAX_PASSES}"),r.pendingReview)
        assertTrue(ColumnSweepPolicy.pending(r.verdict))
    }

    @Test fun reconciliationUsesOfficialStateNotLocalRecords(){
        assertEquals(ColumnSweepPolicy.Verdict.PASS,ColumnSweepPolicy.decide(1,emptyList(),setOf("BIKE|a"),emptySet(),emptySet()).verdict)
        assertEquals(listOf("BIKE|b"),ColumnSweepPolicy.decide(0,listOf("BIKE|b"),emptySet(),emptySet(),emptySet()).process)
        // Last evening's hand-over is never joined again. H14 cross-day (user 12/06 「待核实的不能隐去」): still joinable today
        // it is 待核実 by name (was PASS); the independent 2 km card is still joined in the same sweep.
        val ana=FakeAna(mapOf(Cat.BIKE to listOf(e("自転車で5km移動しよう！"),e("自転車で2km移動しよう！"))))
        val r=sweepColumn(ana,Cat.BIKE,km5,handedOver=setOf("BIKE|自転車で5km移動しよう！"))
        assertEquals(ColumnSweepPolicy.Verdict.PENDING_REVIEW,r.verdict);assertEquals(listOf("BIKE|自転車で5km移動しよう！"),r.pendingReview)
        assertNull(ana.processed["自転車で5km移動しよう！"]);assertEquals(1,ana.processed["自転車で2km移動しよう！"])
        // A pending-review card is reported while independent cards are still processed in the same pass.
        val s=ColumnSweepPolicy.decide(1,listOf("BIKE|u","BIKE|v"),setOf("BIKE|u"),emptySet(),emptySet())
        assertEquals(ColumnSweepPolicy.Verdict.PROCESS,s.verdict);assertEquals(listOf("BIKE|v"),s.process);assertEquals(listOf("BIKE|u"),s.pendingReview)
        // Pilot (!allCards): one card of one snapshot, no verdict, untouched by the sweep.
        val pilot=runBlocking{val seen=mutableListOf<String>()
            ColumnSweepRunner<String>{it}.run(false,mutableSetOf(),scan={ColumnScan(listOf("BIKE|a","BIKE|b"))},mayRetry={error("no ledger lookup on the pilot path")},
                exempt={error("no ledger lookup on the pilot path")},live={true},process={seen.add(it);CardStep.NEXT},recheck={error("no re-check on the pilot path")}).also{assertEquals(listOf("BIKE|a"),seen)}}
        assertNull(pilot.verdict)
    }

    /** Acceptance 1 (02:58): two different 5 km cards of one column are two cards; each is opened by its own full title. */
    @Test fun twoFiveKmCardsOfOneColumnAreNeverMergedOrMistaken(){
        val a="自転車で5km移動しよう！";val b="自転車で5km移動しよう！（別コース）";val c="【クーポン】自転車で5km移動しよう！"
        val ana=FakeAna(mapOf(Cat.BIKE to listOf(e(a),e(b),e(c))))
        val r=sweepColumn(ana,Cat.BIKE,km5)
        assertEquals(ColumnSweepPolicy.Verdict.PASS,r.verdict);assertEquals(3,r.firstAttempts)
        assertEquals(mapOf(a to 1,b to 1,c to 1),ana.processed.toMap())
        // The opener matches the full title only: none of the three opens another.
        for(x in listOf(a,b,c))for(y in listOf(a,b,c))assertEquals("$x vs $y",x==y,Cards.sameListTitle(x,y))
        assertTrue(Cards.sameListTitle("自転車で５ｋｍ移動しよう！",a)) // full-width digits are the same title
        // Two identical titles on the same day share one identity: the second is never silently skipped, it is 待核实.
        val twin=FakeAna(mapOf(Cat.BIKE to listOf(e(a),e(a),e("自転車で2km移動しよう！"))))
        val t=sweepColumn(twin,Cat.BIKE,km5)
        assertEquals(ColumnSweepPolicy.Verdict.PENDING_REVIEW,t.verdict);assertEquals(listOf("BIKE|$a"),t.pendingReview)
        assertEquals(1,twin.processed[a]);assertEquals(1,twin.processed["自転車で2km移動しよう！"])
    }

    /** Acceptance 1 (02:58): today's and tomorrow's card with the same title and distance are different; only the selected date counts. */
    @Test fun todayAndTomorrowTwinsAreNeverMergedOrMistaken(){
        val t="自転車で5km移動しよう！"
        // Both in the list: only today's is a card of today's column; tomorrow's is settled as another day, never unclear.
        val readBoth=TodayColumnFilter.read(listOf(NativeCardText(t,today),NativeCardText(t,tomorrow)),date,Cat.BIKE,km5)
        assertEquals(1,readBoth.cards.size);assertTrue(readBoth.unclear.isEmpty())
        val ana=FakeAna(mapOf(Cat.BIKE to listOf(e(t,tomorrow),e(t,today))))
        val r=sweepColumn(ana,Cat.BIKE,km5)
        assertEquals(ColumnSweepPolicy.Verdict.PASS,r.verdict);assertEquals(1,ana.processed[t])
        assertEquals(listOf(Entry(t,tomorrow)),ana.joinable[Cat.BIKE]) // tomorrow's twin untouched
        // Today's was joined earlier with no record: tomorrow's twin alone is not today's card, nothing is joined.
        val ana2=FakeAna(mapOf(Cat.BIKE to listOf(e(t,tomorrow))),alreadyJoined=mapOf(Cat.BIKE to listOf(t)))
        assertEquals(ColumnSweepPolicy.Verdict.PASS,sweepColumn(ana2,Cat.BIKE,km5).verdict);assertTrue(ana2.processed.isEmpty())
        // Tomorrow's twin under tomorrow's date is tomorrow's card; it is not today's.
        assertEquals(1,TodayColumnFilter.read(listOf(NativeCardText(t,tomorrow)),"2026-12-07",Cat.BIKE,km5).cards.size)
        assertTrue(TodayColumnFilter.read(listOf(NativeCardText(t,tomorrow)),date,Cat.BIKE,km5).cards.isEmpty())
        // Only the selected column: the filter gives every card the selected column, other columns are separate sweeps.
        assertEquals(setOf(Cat.WALK),TodayColumnFilter.read(listOf(NativeCardText("徒歩で5km移動しよう！",today)),date,Cat.WALK,km5).cards.map{it.cat}.toSet())
        // Last evening's reservation record for today's card is exempt (never joined here); a record under another date is not
        // this card. H14 cross-day (user 12/06 「待核实的不能隐去」): but ANA still listing that key as joinable today means the
        // reservation is not today's confirmed card: 待核実 by name, never a PASS (was PASS before).
        val ana3=FakeAna(mapOf(Cat.BIKE to listOf(e(t,today))))
        val held=sweepColumn(ana3,Cat.BIKE,km5,handedOver=setOf("BIKE|$t"))
        assertEquals(ColumnSweepPolicy.Verdict.PENDING_REVIEW,held.verdict);assertEquals(listOf("BIKE|$t"),held.pendingReview);assertTrue(ana3.processed.isEmpty())
        // Not in today's joinable list (ANA's 参加中 holds the reserved card): nothing held, the column passes.
        val ana4=FakeAna(mapOf(Cat.BIKE to listOf(e("自転車で2km移動しよう！"))),alreadyJoined=mapOf(Cat.BIKE to listOf(t)))
        assertEquals(ColumnSweepPolicy.Verdict.PASS,sweepColumn(ana4,Cat.BIKE,km5,handedOver=setOf("BIKE|$t")).verdict);assertNull(ana4.processed[t])
    }

    @Test fun joinStateAndRewardStateAreDistinct(){
        val d=LocalDate.of(2026,12,6)
        assertTrue(DailyCardDeadline.matches("2026/12/6まで",date))
        assertNull(RewardClaimPolicy.cardDeadline("2026/12/6まで",d))
        assertFalse(DailyCardDeadline.matches("12/6まで報酬を受け取りましょう！",date))
        assertEquals(d,RewardClaimPolicy.cardDeadline("12/6まで報酬を受け取りましょう！",d))
        assertTrue(RewardClaimPolicy.claimed("報酬受け取り済み"));assertFalse(RewardClaimPolicy.claimed("12/6まで報酬を受け取りましょう！"))
        // A reward-ready card lives in 参加中, never in 参加可能: it cannot reopen a passed column.
        val ana=FakeAna(lists());sweepColumn(ana,Cat.WALK,km5)
        assertEquals(ColumnSweepPolicy.Verdict.PASS,sweepColumn(ana,Cat.WALK,km5).verdict)
    }
}
