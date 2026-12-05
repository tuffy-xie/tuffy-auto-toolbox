package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/**
 * Codex review 12/06 round 3 (B3), local synthetic reads only: a card whose date is unknown, or a 待核实 card of an
 * earlier run, is never reported as finished; the opener skips tomorrow's twin; a tagged card's detail is its own.
 */
class ColumnRecheckRound3Test {
    private val km5=5_000
    private val date="2026-12-06"
    private val today="2026/12/6まで"
    private val tomorrow="2026/12/7まで"

    /** The production column loop over a fixed sequence of list reads (one per scan); a processed card joins and leaves the list. */
    private fun sweep(reads:List<List<NativeCardText>>,cat:Cat=Cat.BIKE):Pair<ColumnSweepResult,List<String>> = runBlocking {
        var n=0;val processed=mutableListOf<String>()
        val r=ColumnSweepRunner<ChallengeCard>{it.key}.run(true,mutableSetOf(),
            scan={val entries=reads[minOf(n++,reads.size-1)].filterNot{e->DailyCardDeadline.matches(e.deadline,date)&&Dist.normalize(e.title).trim() in processed}
                val read=TodayColumnFilter.read(entries,date,cat,km5)
                ColumnScan(CategoryRunSelection.plan(read.cards,km5),TodayColumnFilter.stillUnclear(read.unclear,read.fixed,read.cards.map{it.title}))},
            mayRetry={false},exempt={false},live={true},process={processed.add(it.title);CardStep.NEXT},recheck={})
        r to processed
    }

    @Test fun aDeadlineIsReadOnlyWhenItNamesADay(){
        assertTrue(DailyCardDeadline.readable("2026/12/6まで"));assertTrue(DailyCardDeadline.readable(" 2026/12/07まで "))
        for(d in listOf(null,"","  ","12/6まで","2026/12/6","2026/12/6 23:59まで","2026/13/1まで","2026/2/30まで","期限なし","2026年12月6日まで"))
            assertFalse("$d",DailyCardDeadline.readable(d))
    }

    /** B-A: non-blank deadline text that does not parse is not "another day"; its in-range card stays 待核実. */
    @Test fun anUnparsableDeadlineIsNeverAnotherDayAndNeverAPass(){
        val t="自転車で5km移動しよう！"
        val read=TodayColumnFilter.read(listOf(NativeCardText(t,"2026/12/6 23:59まで")),date,Cat.BIKE,km5)
        assertTrue(read.cards.isEmpty());assertEquals(listOf(t),read.fixed)
        val (r,processed)=sweep(listOf(listOf(NativeCardText(t,"本日まで"),NativeCardText("自転車で2km移動しよう！",today))))
        assertEquals(ColumnSweepPolicy.Verdict.PENDING_REVIEW,r.verdict)
        assertEquals(listOf(ColumnSweepPolicy.UNCLEAR_PREFIX+t),r.pendingReview)
        assertEquals(listOf("自転車で2km移動しよう！"),processed) // the independent card still runs; the unclear one is never joined
        // Over the limit stays out whatever its deadline says.
        assertTrue(TodayColumnFilter.read(listOf(NativeCardText("自転車で6km移動しよう！","本日まで")),date,Cat.BIKE,km5).let{it.fixed.isEmpty()&&it.unclear.isEmpty()})
    }

    /** B-A: tomorrow's readable twin never cancels today's card of the same title whose date could not be read. */
    @Test fun tomorrowsTwinNeverSettlesTodaysUnclearCard(){
        val t="自転車で5km移動しよう！"
        for(todays in listOf<String?>(null,"","2026/12/6(土)まで")){
            val (r,processed)=sweep(listOf(listOf(NativeCardText(t,tomorrow),NativeCardText(t,todays))))
            assertEquals("today=$todays",ColumnSweepPolicy.Verdict.PENDING_REVIEW,r.verdict)
            assertEquals(listOf(ColumnSweepPolicy.UNCLEAR_PREFIX+t),r.pendingReview)
            assertTrue(processed.isEmpty())
        }
        // Across reads of one scan as well: tomorrow's twin read later clears nothing.
        assertEquals(listOf(t),TodayColumnFilter.stillUnclear(listOf(t),emptyList(),emptyList()))
        // Codex review B6 (2): in one read a placed node and an unclear node of one title are two instances: nothing cleared
        // (a card cut at the screen edge is cleared per instance by a later frame of the same scan, ScanInstanceTrace).
        assertEquals(listOf(t),TodayColumnFilter.stillUnclear(listOf(t),emptyList(),listOf(t)))
        // A deadline text that is not a day is never cleared, even by a placed same title.
        assertEquals(listOf(t),TodayColumnFilter.stillUnclear(emptyList(),listOf(t),listOf(t)))
        // Tomorrow's twin alone, readable: not today's card and not 待核実 (nothing to do today).
        val (alone,_)=sweep(listOf(listOf(NativeCardText(t,tomorrow))))
        assertEquals(ColumnSweepPolicy.Verdict.PASS,alone.verdict)
    }

    /** An unknown same-day-looking title whose deadline does not parse stays 待核実 (was: dropped as another day). */
    @Test fun anUnplacedTitleWithAnUnparsableDeadlineIsKept(){
        val odd="ANAで5km移動して最大200pt"
        val read=TodayColumnFilter.read(listOf(NativeCardText(odd,"12/6まで")),date,Cat.WALK,km5)
        assertEquals(listOf(odd),read.fixed)
        // Its other-day reading is still another day; weekly/compound stay out by structure.
        assertTrue(TodayColumnFilter.read(listOf(NativeCardText(odd,tomorrow)),date,Cat.WALK,km5).fixed.isEmpty())
        assertTrue(TodayColumnFilter.read(listOf(NativeCardText("徒歩や自転車で合計2kmのエコ移動をしよう！","12/6まで")),date,Cat.WALK,km5).fixed.isEmpty())
    }

    /** 1B: the opener's match on the today path includes the node's own deadline: tomorrow's twin above is passed over. */
    @Test fun theOpenerSkipsTomorrowsTwinAndOpensTodaysCard(){
        val t="自転車で5km移動しよう！"
        val list=listOf(t to tomorrow,"自転車で5km移動しよう！（別コース）" to today,t to today)
        val hit=list.indexOfFirst{(l,d)->ListCardMatch.opens(l,t,5000,Cat.BIKE,false,date){d}}
        assertEquals(2,hit)
        // Only tomorrow's twin: nothing is opened (was: the first same title, then the open gave up).
        assertEquals(-1,listOf(t to tomorrow).indexOfFirst{(l,d)->ListCardMatch.opens(l,t,5000,Cat.BIKE,false,date){d}})
        // Unreadable deadline on the node: not today's card, not opened.
        assertFalse(ListCardMatch.opens(t,t,5000,Cat.BIKE,false,date){null})
        // Tagged cards open only by their own full title.
        val c="【クーポン】自転車で3km移動しよう！"
        assertTrue(ListCardMatch.opens(c,c,3000,Cat.BIKE,false,date){today})
        assertFalse(ListCardMatch.opens("自転車で3km移動しよう！",c,3000,Cat.BIKE,false,date){today})
        assertFalse(ListCardMatch.opens(c,"自転車で3km移動しよう！",3000,Cat.BIKE,false,date){today})
        // The legacy filtered path (applyFilter, any date offset) keeps its old title/column/distance match.
        var asked=false
        assertTrue(ListCardMatch.opens(t,t,5000,Cat.BIKE,true,date){asked=true;tomorrow});assertFalse(asked)
        assertFalse(ListCardMatch.opens(t,t,5000,Cat.WALK,true,date){today})
    }

    /** B-C: a tagged list card's own detail sheet is DETAIL_READY for that card, and only for it. */
    @Test fun aTaggedCardsDetailIsReadAsThatCard(){
        val evaluator=DetailStateEvaluator("us.ana_pocket.ANAPocket")
        val c="【クーポン】自転車で3km移動しよう！"
        val target=ChallengeCard(Cat.BIKE,Dist.normalize(c).trim(),3000,c)
        fun detail(title:String)=listOf(DetailWindowData(packageName="us.ana_pocket.ANAPocket",active=true,focused=true,layer=2,type=1,
            nodeCount=8,labels=listOf("🚩短距離移動チャレンジ","自転車","3","km",title,"期限","2026/12/6","報酬","5","pt","動画を見て","〜に参加")))
        val ok=evaluator.evaluate(detail(c),target)
        assertEquals(DetailState.DETAIL_READY,ok.state);assertEquals(true,ok.targetMatched);assertEquals(target.key,ok.actualCard?.key)
        // The untagged neighbour's sheet is not the tagged card.
        assertNotEquals(DetailState.DETAIL_READY,evaluator.evaluate(detail("自転車で3km移動しよう！"),target).state)
        // A different tagged sheet is not it either.
        assertNotEquals(DetailState.DETAIL_READY,evaluator.evaluate(detail("【動画を見て】自転車で3km移動しよう！"),target).state)
        // Untagged targets keep the strict reading: a tagged sheet never stands in for them.
        val plain=Cards.fromTitle("自転車で3km移動しよう！")!!
        assertEquals(DetailState.DETAIL_READY,evaluator.evaluate(detail("自転車で3km移動しよう！"),plain).state)
        assertNotEquals(DetailState.DETAIL_READY,evaluator.evaluate(detail(c),plain).state)
    }

    private fun row(key:String,outcome:String,cat:String=key.substringBefore('|'))=JSONObject().put("key",key).put("cat",cat).put("outcome",outcome)

    /**
     * B-B (rounds 3–4): an open card (earlier run or this one) that the final re-scan no longer shows and the ledger does not
     * prove joined is carried as 未完成/待核実 for its own column, never inferred as done.
     */
    @Test fun anOpenCardAbsentFromTheFinalReScanIsCarriedAsPending(){
        val a="BIKE|自転車で5km移動しよう！";val b="BIKE|自転車で2km移動しよう！";val odd="WALK|ANAで5km移動して最大200pt"
        val joinedOnRetry="BIKE|自転車で1km移動しよう！";val stillListed="BIKE|自転車で3km移動しよう！";val listed="BIKE|自転車で4km移動しよう！"
        val journal=JSONArray().put(row(a,"INSPECTING")).put(row(a,"UNCERTAIN")).put(row(b,"LOCAL_FAILURE")).put(row(odd,"UNCERTAIN"))
            .put(row(joinedOnRetry,"LOCAL_FAILURE")).put(row(joinedOnRetry,"INSPECTING")).put(row(joinedOnRetry,"JOINED"))
            .put(row(stillListed,"UNCERTAIN")).put(row(listed,"UNCERTAIN")).put(row("BIKE|自転車で500m移動しよう！","SKIPPED"))
        val all=PreviousPendingPolicy.carried(journal,setOf(stillListed,listed)){true}
        assertEquals(listOf(a,b,odd),all.map{it.key})
        assertEquals(Cat.WALK,all.last().cat) // a 未能识别 title keeps its recorded column, never dropped
        // Per column, and never when the ledger proves the join.
        assertEquals(listOf(b),PreviousPendingPolicy.carried(journal,setOf(stillListed,listed)){it.cat==Cat.BIKE&&it.key!=a}.map{it.key})
        assertEquals(listOf(odd),PreviousPendingPolicy.carried(journal,emptySet()){it.cat==Cat.WALK}.map{it.key})
        // The last outcome decides: a later JOINED closes it, a later 待核実 reopens it.
        assertTrue(PreviousPendingPolicy.carried(JSONArray().put(row(a,"UNCERTAIN")).put(row(a,"JOINED")),emptySet()){true}.isEmpty())
        assertEquals(1,PreviousPendingPolicy.carried(JSONArray().put(row(a,"JOINED")).put(row(a,"UNCERTAIN")),emptySet()){true}.size)
        // A run that stops or reaches only another column starts its journal with these open rows: nothing is overwritten.
        assertEquals(listOf(a,b,odd,stillListed,listed),PreviousPendingPolicy.open(journal).map{it.optString("key")})
        assertTrue(PreviousPendingPolicy.open(null).isEmpty())
    }

    /** B3 review: a title found unclear by one scan of a sweep stays 待核実 when a later re-scan no longer shows it. */
    @Test fun anUnclearTitleDoesNotVanishOnALaterReScan(){
        var n=0
        val r=runBlocking{ColumnSweepRunner<String>{it}.run(true,mutableSetOf(),
            scan={n++;if(n==1)ColumnScan(listOf("BIKE|自転車で2km移動しよう！"),listOf("自転車で5km移動しよう！")) else ColumnScan(emptyList())},
            mayRetry={false},exempt={false},live={true},process={CardStep.NEXT},recheck={})}
        assertEquals(ColumnSweepPolicy.Verdict.PENDING_REVIEW,r.verdict)
        assertEquals(listOf(ColumnSweepPolicy.UNCLEAR_PREFIX+"自転車で5km移動しよう！"),r.pendingReview)
        // Placed as today's card by a later scan: processed as a card, but (Codex review B6 (2)) that later scan's same title
        // may be another instance, so the earlier unclear one stays 待核実: never a PASS.
        var m=0;val seen=mutableListOf<String>()
        val r2=runBlocking{ColumnSweepRunner<String>{it}.run(true,mutableSetOf(),
            scan={m++;when(m){1->ColumnScan(listOf("BIKE|自転車で2km移動しよう！"),listOf("自転車で5km移動しよう！"));2->ColumnScan(listOf("BIKE|自転車で5km移動しよう！"));else->ColumnScan(emptyList())}},
            mayRetry={false},exempt={false},live={true},process={seen.add(it);CardStep.NEXT},recheck={})}
        assertEquals(ColumnSweepPolicy.Verdict.PENDING_REVIEW,r2.verdict);assertEquals(listOf("BIKE|自転車で2km移動しよう！","BIKE|自転車で5km移動しよう！"),seen)
        assertEquals(listOf(ColumnSweepPolicy.UNCLEAR_PREFIX+"自転車で5km移動しよう！"),r2.pendingReview)
    }

    /** B3 review (B-C): the stored normalized title matches ANA's own text, tagged or full-width; nothing else does. */
    @Test fun identityComparesTheFullNormalizedTitle(){
        val stored=Dist.normalize("【クーポン】自転車で３km移動しよう！").trim()
        assertTrue(ChallengeDetailReceipt.identityMatches(stored,date,"【クーポン】自転車で３km移動しよう！","2026/12/6","参加日：2026/12/6"))
        assertFalse(ChallengeDetailReceipt.identityMatches(stored,date,"自転車で3km移動しよう！","2026/12/6","参加日：2026/12/6"))
        assertFalse(ChallengeDetailReceipt.identityMatches(stored,date,null,"2026/12/6","参加日：2026/12/6"))
        assertFalse(ChallengeDetailReceipt.identityMatches(stored,date,"【クーポン】自転車で３km移動しよう！","2026/12/7","参加日：2026/12/6"))
    }

    /** B3 review (B-C): 参加中 is keyed like the record; zero matches prove absence only for a placeable title. */
    @Test fun participatingCardsAreKeyedLikeTheirRecord(){
        val walkTitled=Cards.fromTodayTitle("【12/6終了】元気にお出かけ💪1日5km歩こう🚶")!!
        assertEquals(Cat.WALK,walkTitled.cat)
        val req=setOf("MOV_ANY|"+walkTitled.title)
        assertEquals("MOV_ANY|"+walkTitled.title,ParticipatingKeyPolicy.recorded(walkTitled,req).key)
        assertEquals(walkTitled.key,ParticipatingKeyPolicy.recorded(walkTitled,emptySet()).key)
        // Ambiguous (two columns hold the same title): its own column, no guess.
        assertEquals(walkTitled.key,ParticipatingKeyPolicy.recorded(walkTitled,setOf("MOV_ANY|"+walkTitled.title,"CAR|"+walkTitled.title)).key)
        assertTrue(ParticipatingKeyPolicy.mayProveAbsent("【クーポン】自転車で3km移動しよう！"))
        assertFalse(ParticipatingKeyPolicy.mayProveAbsent("ANAで5km移動して最大200pt"))
    }
}
