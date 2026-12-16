package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 12/03 review of the R4h limited step: page choice for a card listed on several pages, and "no page opened" reporting. */
class R4hLimitedReviewTest {
    @get:Rule val tmp = TemporaryFolder()
    private val title = "冬の大移動！期間中に合計30km移動しよう！"

    private class Port(val pages: Map<Cat, List<LimitedListCard>>, val prepareOk: Boolean = true) : LimitedPort {
        val taps = mutableListOf<Cat>(); var current: LimitedListCard? = null
        override fun stopped() = false
        override suspend fun prepare(cat: Cat) = prepareOk
        override suspend fun scan(cat: Cat) = LimitedPageScan.complete(pages[cat].orEmpty())
        override suspend fun open(card: LimitedListCard): Boolean { current = card; return true }
        override suspend fun detail() = LimitedDetail(current!!.title, current!!.deadline, false, 1, true, "参加する", true, listOf("合計30km移動すると達成"))
        override suspend fun tapPlainJoin(): Boolean { taps.add(current!!.page); return true }
        override suspend fun joinedObserved(card: LimitedListCard) = true
        override suspend fun close() { current = null }
        override fun log(line: String) {}
    }
    private fun settings(km: Map<Cat, Int>) = AppSettings(catEnabled = Cat.values().associate { it.name to (it in km) },
        catKm = Cat.values().associate { it.name to (km[it] ?: 5) }, limitedEnabled = true)
    private fun run(p: Port, s: AppSettings, name: String) =
        runBlocking { LimitedTaskRunner(p, LimitedTaskStore(FileSharedPreferences(File(tmp.root, "$name.prefs"))), s, "2026-12-04", "RT_R").run() }

    @Test fun aCardOverTheFirstPagesKmIsStillJoinedFromAPageThatAdmitsIt() {
        // WALK (5 km) is scanned before CAR (150 km); the same 30 km card on both pages is joined once, from the CAR page.
        val pages = mapOf(Cat.WALK to listOf(LimitedListCard(Cat.WALK, title, "2026/12/31まで")),
            Cat.CAR to listOf(LimitedListCard(Cat.CAR, title, "2026/12/31まで")))
        val p = Port(pages)
        val r = run(p, settings(mapOf(Cat.WALK to 5, Cat.CAR to 150)), "a")
        assertEquals(listOf(Cat.CAR), p.taps)
        assertEquals("JOINED", r.outcomes.single().result)
        // Only on the 5 km page: still skipped as over the limit.
        val only = Port(mapOf(Cat.WALK to pages.getValue(Cat.WALK)))
        assertEquals("OVER_LIMIT", run(only, settings(mapOf(Cat.WALK to 5, Cat.CAR to 150)), "b").outcomes.single().result)
        assertTrue(only.taps.isEmpty())
    }

    @Test fun aCardThatDidNotOpenStillHasItsSheetClosed() {
        var closes = 0
        val p = object : LimitedPort {
            override fun stopped() = false
            override suspend fun prepare(cat: Cat) = true
            override suspend fun scan(cat: Cat) = LimitedPageScan.complete(listOf(LimitedListCard(Cat.CAR, title, "2026/12/31まで")))
            override suspend fun open(card: LimitedListCard) = false
            override suspend fun detail(): LimitedDetail = error("not opened")
            override suspend fun tapPlainJoin(): Boolean = error("never tapped")
            override suspend fun joinedObserved(card: LimitedListCard) = false
            override suspend fun close() { closes++ }
            override fun log(line: String) {}
        }
        val r = runBlocking { LimitedTaskRunner(p, LimitedTaskStore(FileSharedPreferences(File(tmp.root, "e.prefs"))),
            settings(mapOf(Cat.CAR to 150)), "2026-12-04", "RT_R").run() }
        assertEquals("OPEN_FAILED", r.outcomes.single().result); assertEquals(1, closes)
    }

    /** Runner → step → persisted day row (same merge as RoutineStore.update) → daily report line, for one synthetic pass. */
    private fun throughReport(s: LimitedSummary, runId: String = "RT_R"): Triple<RoutineStepResult, String?, Pair<LimitedStepReport.Bucket, String>?> {
        val step = LimitedStepReport.step(s)
        var row = RoutineStore.merged(null, "2026-12-04", runId, "STARTUP", "CLAIMED", "ok", 1)
        row = RoutineStore.merged(row, "2026-12-04", runId, "LIMITED", "RUNNING", "接限定任务", 2)
        row = RoutineStore.merged(row, "2026-12-04", runId, "LIMITED", step.state, step.detail, 3)
        row = RoutineStore.merged(row, "2026-12-04", runId, "ADS", "LIMIT_REACHED", "25", 4)
        val reread = org.json.JSONObject(row.toString())   // what the next read of the stored string sees
        val state = LimitedStepReport.persistedState(reread, runId)
        return Triple(step, state, LimitedStepReport.line(true, state))
    }

    @Test fun theFourCoverageCasesStayDistinctThroughStepPersistenceAndReport() {
        val two = settings(mapOf(Cat.WALK to 5, Cat.CAR to 150))
        // (a) due but not started: stopped before the first page.
        val stoppedPort = object : LimitedPort by Port(emptyMap()) { override fun stopped() = true }
        val a = runBlocking { LimitedTaskRunner(stoppedPort, LimitedTaskStore(FileSharedPreferences(File(tmp.root, "f.prefs"))), two, "2026-12-04", "RT_R").run() }
        // (b) every page failed to open. (c) only one of two pages opened. (d) both pages checked, really nothing there.
        val b = run(Port(emptyMap(), prepareOk = false), two, "g")
        val cPort = object : LimitedPort by Port(emptyMap()) { override suspend fun prepare(cat: Cat) = cat == Cat.WALK }
        val c = runBlocking { LimitedTaskRunner(cPort, LimitedTaskStore(FileSharedPreferences(File(tmp.root, "h.prefs"))), two, "2026-12-04", "RT_R").run() }
        val d = run(Port(emptyMap()), two, "i")
        assertEquals(listOf(LimitedCoverage.NOT_STARTED, LimitedCoverage.NONE_OPENED, LimitedCoverage.PARTIAL, LimitedCoverage.COMPLETE),
            listOf(a, b, c, d).map { it.coverage })
        val reports = listOf(a, b, c, d).map { throughReport(it) }
        assertEquals(listOf("NOT_STARTED", "UNCONFIRMED", "PARTIAL", "DONE"), reports.map { it.first.state })
        assertEquals(reports.map { it.first.state }, reports.map { it.second })           // persisted and re-read unchanged
        assertEquals(listOf(LimitedStepReport.Bucket.PENDING, LimitedStepReport.Bucket.UNKNOWN, LimitedStepReport.Bucket.PENDING, LimitedStepReport.Bucket.DONE),
            reports.map { it.third!!.first })
        assertEquals(4, reports.map { it.third!! }.toSet().size)                          // four different report lines (section + text)
        assertTrue(reports[2].first.detail.contains("1/2")); assertTrue(reports[3].first.detail.contains("没有限定卡"))
        // None of them changes the day's own state.
        reports.forEach { (step, _, _) ->
            val p = object : RoutinePort {
                override fun stopped() = false; override fun sameDate() = true
                override suspend fun progress(stage: String, result: RoutineStepResult) {}
                override suspend fun startup() = RoutineStepResult("CLAIMED", "ok")
                override suspend fun challenges() = RoutineStepResult("DONE", "t")
                override suspend fun limited(travel: RoutineStepResult?) = step
                override suspend fun ads() = RoutineStepResult("LIMIT_REACHED", "25")
            }
            val r = runBlocking { RoutineSequence(p).run() }
            assertEquals("DONE", r.state); assertEquals(step.state, r.steps.getValue("LIMITED").state)
        }
    }

    @Test fun absentOrForeignStepsAndOtherPassesReadBackAsNotChecked() {
        val row = RoutineStore.merged(null, "2026-12-04", "RT_old", "LIMITED", "DONE", "限定任务已查完", 1)
        assertNull(LimitedStepReport.persistedState(row, "RT_new"))                      // another run's DONE is not this run's
        assertEquals(LimitedStepReport.Bucket.PENDING, LimitedStepReport.line(true, null)!!.first)
        val fresh = RoutineStore.merged(row, "2026-12-04", "RT_new", "STARTUP", "BLOCKED", "x", 2)
        assertFalse(fresh.getJSONObject("steps").has("LIMITED"))                          // a new run starts its own row
        // A later pass of the same run keeps the step written by the first pass.
        val again = RoutineStore.merged(row, "2026-12-04", "RT_old", "ADS", "LIMIT_REACHED", "25", 3)
        assertEquals("DONE", LimitedStepReport.persistedState(again, "RT_old"))
        assertNull(LimitedStepReport.line(false, "DONE"))                                // switch off: no line
        assertEquals(LimitedStepReport.Bucket.UNKNOWN, LimitedStepReport.line(true, "RUNNING")!!.first)
        assertEquals(LimitedStepReport.Bucket.PENDING, LimitedStepReport.line(true, LimitedStepReport.deferredRescan().state)!!.first)
        assertEquals(LimitedStepReport.Bucket.PENDING, LimitedStepReport.line(true, LimitedStepReport.notStarted("BLOCKED").state)!!.first)
        assertEquals(LimitedCoverage.NOTHING_TO_CHECK, run(Port(emptyMap()), settings(emptyMap()), "j").coverage)
        assertEquals(LimitedStepReport.Bucket.DISABLED, LimitedStepReport.line(true, LimitedStepReport.step(run(Port(emptyMap()), settings(emptyMap()), "k")).state)!!.first)
    }

    @Test fun cardsLeftByAStopMakeThePassPartial() {
        var n = 0
        val base = Port(mapOf(Cat.CAR to listOf(LimitedListCard(Cat.CAR, title, "2026/12/31まで"), LimitedListCard(Cat.CAR, "冬の移動2", "2026/12/31まで"))))
        val p = object : LimitedPort by base { override fun stopped() = n++ >= 2 }   // pages fine, stops before the second card
        val s = runBlocking { LimitedTaskRunner(p, LimitedTaskStore(FileSharedPreferences(File(tmp.root, "l.prefs"))), settings(mapOf(Cat.CAR to 150)), "2026-12-04", "RT_R").run() }
        assertEquals(1, s.cardsUnvisited); assertEquals(LimitedCoverage.PARTIAL, s.coverage)
    }

    @Test fun aStableEndNeedsLiveScopeAndAnOfficialEmptyMarkerOrCurrentNativeLastRow() {
        assertNull(LimitedPageScan.stableEnd(emptyList(),true,true,true,false))
        assertFalse(LimitedPageScan.stableEnd(emptyList(),false,false,true,false)!!.verifiedEnd)
        assertTrue(LimitedPageScan.stableEnd(emptyList(),false,true,true,false)!!.verifiedEnd)
        assertFalse(LimitedPageScan.stableEnd(emptyList(),false,true,false,false)!!.verifiedEnd)
        val known=listOf(LimitedListCard(Cat.CAR,title,"2026/12/31\u307e\u3067"))
        assertEquals(LimitedPageScan.complete(known),LimitedPageScan.stableEnd(known,false,false,true,true))
        val stale=LimitedPageScan.stableEnd(known,false,false,false,true)!!
        assertFalse(stale.verifiedEnd);assertEquals(known,stale.cards);assertTrue(stale.cardsForReopen.isEmpty())
        val historyWithoutEdge=LimitedPageScan.stableEnd(known,false,false,true,false)!!
        assertFalse(historyWithoutEdge.verifiedEnd);assertEquals(known,historyWithoutEdge.cardsForReopen)
        val contradictory=LimitedPageScan.stableEnd(known,false,true,true,true)!!
        assertFalse(contradictory.verifiedEnd);assertTrue(contradictory.cardsForReopen.isEmpty())
    }

    @Test fun sameWindowAndListCannotBlendAThenBThenAOrAMissingTodayMarker() {
        for(hiddenToday in listOf(false,true)) {
            val cards=LimitedFrameCards()
            val a=LimitedListCard(Cat.CAR,"A-first","2026/12/31")
            val unproved=LimitedListCard(Cat.CAR,if(hiddenToday) "A-unproved-date" else "B-foreign","2026/12/31")
            val returned=LimitedListCard(Cat.CAR,"A-final","2026/12/31")
            assertTrue(cards.readFrame(true,listOf(a)){it})
            assertFalse(cards.readFrame(false,listOf(unproved)){error("unverified frame decoded")})
            assertFalse(cards.readFrame(true,listOf(returned)){error("after scope gap this scan cannot resume")})
            assertEquals(listOf(a),cards.snapshot())
        }
    }

    @Test fun secondNodeFaultOnFirstConfirmedFramePreservesFirstCandidate() = runBlocking {
        val found=LimitedFrameCards()
        val first=LimitedListCard(Cat.CAR,"A-first","2026/12/31")
        val fault=IllegalStateException("injected cardPeriod fault")
        try {
            found.readFrame(true,listOf(1,2)){if(it==1) first else throw fault}
            fail("fault not injected")
        } catch(e:IllegalStateException){assertSame(fault,e)}
        assertEquals(listOf(first),found.snapshot())
        val live=LimitedPageScan.recover("scan_exception",found.snapshot()){true}
        assertEquals(listOf(first),live.cardsForReopen)
        assertFalse(live.verifiedEnd)
        val lost=LimitedPageScan.recover("scan_exception",found.snapshot()){false}
        assertEquals(listOf(first),lost.cards)
        assertTrue(lost.cardsForReopen.isEmpty())
    }

    @Test fun exceptionalRecoveryKeepsCardEvidenceButReopensOnlyFromAnIndependentlyVerifiedScope() = runBlocking {
        val known=listOf(LimitedListCard(Cat.CAR,title,"2026/12/31\u307e\u3067"))
        val live=LimitedPageScan.recover("refresh_failed",known){true}
        assertEquals(known,live.cardsForReopen);assertFalse(live.verifiedEnd)
        val departed=LimitedPageScan.recover("list_departed",known){false}
        assertEquals(known,departed.cards);assertTrue(departed.cardsForReopen.isEmpty());assertFalse(departed.verifiedEnd)
        val unreadable=LimitedPageScan.recover("check_failed",known){error("recheck throws")}
        assertEquals(known,unreadable.cards);assertTrue(unreadable.cardsForReopen.isEmpty())
        val cancellation=kotlinx.coroutines.CancellationException("test-cancel")
        try { LimitedPageScan.recover("unreadable",known){throw cancellation}; fail("cancellation swallowed") }
        catch(e:kotlinx.coroutines.CancellationException) { assertSame(cancellation,e) }
    }

    @Test fun lostScopeObservationsCannotMakeTheRunnerReopenCards() {
        val card=LimitedListCard(Cat.CAR,title,"2026/12/31\u307e\u3067")
        val base=Port(mapOf(Cat.CAR to listOf(card)))
        val p=object : LimitedPort by base {
            override suspend fun scan(cat:Cat) = LimitedPageScan.incomplete("lost_scope",listOf(card))
            override suspend fun open(card:LimitedListCard):Boolean = error("stale card opened")
        }
        val result=runBlocking { LimitedTaskRunner(p,LimitedTaskStore(FileSharedPreferences(File(tmp.root,"stale.prefs"))),
            settings(mapOf(Cat.CAR to 150)),"2026-12-04","RT_R").run() }
        assertEquals(0,result.joined);assertTrue(result.outcomes.isEmpty())
        assertEquals("lost_scope",result.pageHolds[Cat.CAR]);assertFalse(result.coverage==LimitedCoverage.COMPLETE)
    }

    @Test fun fullyScannedPageDoesNotSettleAnUnverifiedOldCard() {
        val card=LimitedListCard(Cat.CAR,title,"2026/12/31\u307e\u3067")
        for(outcome in listOf("UNCONFIRMED" to "join_not_observed",
            "ALREADY_HANDLED" to "state=UNCONFIRMED","ALREADY_HANDLED" to "state=RESERVED")) {
            val s=LimitedSummary(true,listOf(LimitedOutcome(card,"key",outcome.first,outcome.second,setOf(Cat.CAR))),1,1,1)
            assertEquals(LimitedCoverage.COMPLETE,s.coverage)
            assertEquals("PARTIAL",LimitedStepReport.step(s).state)
            assertTrue(LimitedStepReport.step(s).continueRun)
        }
    }

    @Test fun preparedPagesDoNotTurnLostListsOrBudgetExhaustionIntoNoCards() {
        val settings = settings(mapOf(Cat.WALK to 5, Cat.CAR to 150))
        val none = object : LimitedPort by Port(emptyMap()) {
            override suspend fun scan(cat: Cat) = LimitedPageScan.incomplete(if(cat==Cat.WALK) "list_lost" else "screen_budget")
        }
        fun forPort(p:LimitedPort, name:String) =
            runBlocking { LimitedTaskRunner(p, LimitedTaskStore(FileSharedPreferences(File(tmp.root,"$name.prefs"))), settings, "2026-12-04", "RT_R").run() }
        val failed=forPort(none,"failed")
        assertEquals(2,failed.pagesPrepared);assertEquals(0,failed.pagesScanned)
        assertEquals(LimitedCoverage.NONE_SCANNED,failed.coverage)
        assertEquals(mapOf(Cat.WALK to "list_lost",Cat.CAR to "screen_budget"),failed.pageHolds)
        assertEquals("UNCONFIRMED",LimitedStepReport.step(failed).state)
        assertTrue(LimitedStepReport.step(failed).continueRun)
        val one = object : LimitedPort by Port(emptyMap()) {
            override suspend fun scan(cat: Cat) = if(cat==Cat.WALK) LimitedPageScan.incomplete("list_lost")
                else LimitedPageScan.complete(emptyList())
        }
        val partial=forPort(one,"partial")
        assertEquals(1,partial.pagesScanned);assertEquals(0,partial.joined)
        assertEquals(LimitedCoverage.PARTIAL,partial.coverage)
        assertTrue(LimitedStepReport.step(partial).detail.contains("1/2"))
        val done=forPort(Port(emptyMap()),"empty")
        assertEquals(2,done.pagesScanned);assertEquals(0,done.joined)
        assertEquals("DONE",LimitedStepReport.step(done).state)
    }

    @Test fun incompletePageKeepsIdentifiedCandidateWithoutClaimingCoverage() {
        val card=LimitedListCard(Cat.CAR,title,"2026/12/31\u307e\u3067")
        val base=Port(mapOf(Cat.CAR to listOf(card)))
        val p=object : LimitedPort by base {
            override suspend fun scan(cat:Cat) = LimitedPageScan.incomplete("screen_budget",listOf(card),sameScope=true)
        }
        val partial=runBlocking { LimitedTaskRunner(p,LimitedTaskStore(FileSharedPreferences(File(tmp.root,"kept.prefs"))),
            settings(mapOf(Cat.CAR to 150)),"2026-12-04","RT_R").run() }
        assertEquals(listOf(Cat.CAR),base.taps);assertEquals(1,partial.joined)
        assertEquals(LimitedCoverage.NONE_SCANNED,partial.coverage)
        assertEquals("UNCONFIRMED",LimitedStepReport.step(partial).state)
    }

    @Test fun noPageOpenedIsNotReportedAsZeroJoined() {
        val r = run(Port(emptyMap(), prepareOk = false), settings(mapOf(Cat.WALK to 5, Cat.CAR to 150)), "c")
        assertTrue(r.ran); assertTrue(r.noPageOpened); assertEquals(2, r.pagesTried); assertEquals(0, r.pagesPrepared)
        val ok = run(Port(emptyMap()), settings(mapOf(Cat.WALK to 5)), "d")
        assertFalse(ok.noPageOpened); assertEquals(1, ok.pagesPrepared)
        assertFalse(LimitedSummary(false, emptyList()).noPageOpened)
    }
    @Test fun nativeRowProofRequiresTheWholePrefixNotJustBottomAndRetainsSafeSeenCards(){
        fun range(first:Int,last:Int,total:Int=9)=LimitedNativeCoverage.fromVisibleRows(total,(first..last).toList())
        val continuous=LimitedNativeCoverage()
        continuous.observe(range(0,3))
        continuous.observe(range(3,5))
        continuous.observe(range(6,8))
        assertTrue(continuous.reachesEnd(range(6,8)))
        assertFalse(continuous.reachesEnd(range(4,7)))
        val gap=LimitedNativeCoverage()
        gap.observe(range(0,2))
        gap.observe(range(5,8))
        gap.observe(range(2,6))
        gap.observe(range(5,8))
        assertFalse(gap.reachesEnd(range(5,8)))
        val missing=LimitedNativeCoverage()
        missing.observe(range(0,3))
        missing.observe(null)
        missing.observe(range(3,8))
        assertFalse(missing.reachesEnd(range(3,8)))
        val changed=LimitedNativeCoverage()
        changed.observe(range(0,3))
        changed.observe(range(4,9,10))
        assertFalse(changed.reachesEnd(range(4,9,10)))
        assertNull(LimitedNativeCoverage.fromVisibleRows(9,listOf(0,2)))
        assertNull(LimitedNativeCoverage.fromVisibleRows(9,listOf(0,0,1)))
        val known=LimitedListCard(Cat.CAR,title,"2026/12/31")
        val result=LimitedPageScan.incomplete("limited_continuous_native_coverage_unverified",listOf(known),sameScope=true)
        assertFalse(result.verifiedEnd)
        assertEquals(listOf(known),result.cardsForReopen)
    }

    @Test fun persistedJoinedOrCurrentScopeOrPeriodChangeNeverSendsJoin()=runBlocking{
        val card=LimitedListCard(Cat.CAR,title,"2026/12/31")
        for(mode in 0..3){
            val store=LimitedTaskStore(FileSharedPreferences(File(tmp.root,"fresh$mode.prefs")))
            if(mode==0)store.finish(LimitedTaskPolicy.identity(card),"earlier","JOINED","official")
            var opens=0;var taps=0
            val p=object:LimitedPort{
                override fun stopped()=false
                override suspend fun prepare(cat:Cat)=true
                override suspend fun scan(cat:Cat)=LimitedPageScan.complete(listOf(card))
                override suspend fun open(card:LimitedListCard):Boolean{opens++;return true}
                override fun canStillJoin(card:LimitedListCard,today:String)=mode!=1||opens==0
                override fun liveLimitKm(cat:Cat):Int?=if(mode==3)5 else null
                override suspend fun detail()=LimitedDetail(card.title,if(mode==2)"2026/12/30" else card.deadline,
                    false,1,true,"join",false,emptyList())
                override suspend fun tapPlainJoin():Boolean{taps++;return true}
                override suspend fun joinedObserved(card:LimitedListCard)=true
                override suspend fun close(){}
                override fun log(line:String){}
            }
            val result=LimitedTaskRunner(p,store,settings(mapOf(Cat.CAR to 150)),"2026-12-04","RT").run()
            assertEquals(0,taps)
            assertEquals(if(mode==0)0 else 1,opens)
            if(mode==0)assertEquals("ALREADY_HANDLED",result.outcomes.single().result)
            if(mode==1)assertEquals("DEFERRED",result.outcomes.single().result)
            if(mode==2)assertEquals("MANUAL",result.outcomes.single().result)
            if(mode==3)assertEquals("OVER_LIMIT",result.outcomes.single().result)
        }
    }
}
