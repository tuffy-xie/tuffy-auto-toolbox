package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

/**
 * H14 cross-day acceptance (user 12/06 「暂停接管，先验跨日状态」 and 「今日与明日状态不冲突」).
 *
 * Local synthetic inputs and a simulated JST clock only: no device, no real alarm, no real ledger, no third-party action.
 * The production pieces are used as they are (TomorrowReserveRunner, TomorrowReserveStore, ReserveDay, TomorrowGate,
 * TomorrowAlarm, DailySchedulePolicy, ColumnSweepRunner, RoutineStore.merged, LimitedVideoHold, HomeStatusPolicy); the phone
 * UI is scripted and the target day's ledger rows are written with the fields ChallengeTaskController.reserveCard writes.
 * A simulation is not a device run.
 */
class CrossDayIsolationTest {
    @get:Rule val tmp = TemporaryFolder()
    private val zone = ZoneId.of("Asia/Tokyo")
    private val d = "2026-12-06"; private val d1 = "2026-12-07"; private val d2 = "2026-12-08"
    private val walk1 = "徒歩で1km移動しよう！"; private val walk2 = "徒歩で2km移動しよう！"; private val walk5 = "徒歩で5km移動しよう！"
    private val any5 = "移動手段問わず5km移動しよう！"
    /** Synthetic non-travel inputs offered to the reservation pass: a check-in, the 25-view counter, a limited campaign. */
    private val checkin = "ログインボーナスを受け取ろう！"; private val counter = "動画広告を25回見よう！"
    private val limited = "ONEコラボ記念！1週間で徒歩7km移動しよう！"

    private fun jst(day: Int, h: Int, m: Int) = ZonedDateTime.of(2026, 12, day, h, m, 0, 0, zone).toInstant().toEpochMilli()
    private fun dayOf(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate().toString()
    private fun minute(ms: Long) = TomorrowClock.nowMinute(ms)
    private fun settings() = AppSettings(anaMode = AnaMode.BOTH.name,
        catEnabled = Cat.values().associate { it.name to (it == Cat.WALK || it == Cat.MOV_ANY) }, catKm = Cat.values().associate { it.name to 5 })
    private fun prefs(name: String) = FileSharedPreferences(File(tmp.root, "$name.prefs"))
    private fun card(cat: Cat, title: String, day: Int = 7) = TomorrowCard(cat, title, "2026/12/${day}まで")
    private fun id(cat: Cat, title: String, day: Int = 7) = TomorrowReservePolicy.identity(card(cat, title, day))
    private fun key(title: String) = Cards.fromTitle(title)!!.key
    /** A target-day ledger row as ChallengeTaskController.reserveCard writes it (key/date/cat/title/meters/reserve fields). */
    private fun reserveRow(cat: Cat, title: String, state: String, joined: Boolean, boost: Int, runDay: String = d) =
        JSONObject().put("key", key(title)).put("date", TomorrowReservePolicy.target(runDay)).put("cat", cat.name).put("title", title)
            .put("meters", Cards.fromTitle(title)!!.meters).put("runId", "CH_r").put("joined", joined).put("boost", boost).put("state", state)
            .put("ads", JSONArray()).put("reserveSource", ReserveDay.SOURCE).put("reserveRunDay", runDay).put("reserveRun", "TM_2230")
            .apply { if (boost == 5) withConfirmedFinalBoost() }
    private fun todayRow(cat: Cat, title: String, date: String, state: String, boost: Int) =
        JSONObject().put("key", key(title)).put("date", date).put("cat", cat.name).put("title", title).put("meters", Cards.fromTitle(title)!!.meters)
            .put("joined", true).put("boost", boost).put("state", state).put("ads", JSONArray())

    /** The phone UI of the evening pass, scripted: every card opened and every reservation dispatched is recorded. */
    private class Ana(val pages: Map<Cat, List<TomorrowCard>>, val outcomes: Map<String, ReserveOutcome>) : TomorrowPort {
        val opened = mutableListOf<String>(); val dispatched = mutableListOf<String>(); var current: TomorrowCard? = null
        override fun stopped() = false
        override suspend fun prepare(cat: Cat) = true
        override suspend fun locked() = false
        override suspend fun unlock(beforeTap: () -> Boolean) = UnlockTap.NOT_OFFERED
        override suspend fun scan(cat: Cat): List<TomorrowCard>? = pages[cat].orEmpty()
        override suspend fun open(card: TomorrowCard): Boolean { current = card; opened.add(card.title); return true }
        override suspend fun detail() = current!!.let { TomorrowDetail(it.title, it.period, false, null, 0, false, "", true) }
        override suspend fun reserveAndBoost(card: TomorrowCard, regular: ChallengeCard): ReserveOutcome {
            val id = TomorrowReservePolicy.identity(card); dispatched.add(id); return outcomes.getValue(id)
        }
        override suspend fun close() { current = null }
        override fun log(line: String) {}
    }
    private fun runner(ana: Ana, store: String, run: String) =
        runBlocking { TomorrowReserveRunner(ana, TomorrowReserveStore(prefs(store)), settings(), d, run).run() }

    /**
     * Acceptance 1–3 on one simulated timeline: 22:20 a synthetic evening task is scheduled ten minutes later → the 22:30
     * reservation pass (only travel inputs) → the 23:23 / 23:30 stops → the next 00:03 main run of the target day.
     */
    @Test fun syntheticReservePassTenMinutesLaterThenTheNext0003MainRun() {
        val now0 = jst(6, 21, 50); val start = TomorrowWindowPolicy.start(12, 0)
        val t1 = jst(6, 22, 0)
        assertEquals(t1, DayFirstGrid.next(now0, start)); assertEquals(d, dayOf(t1))
        // Today's work wins: the pass starts only after today's run settled and nothing of today is queued or running.
        fun gate(state: String?, retry: Boolean = false, checkinBusy: Boolean = false, running: Boolean = false) =
            TomorrowGate.decide(AnaMode.BOTH, true, minute(t1), start, true, running, checkinBusy, retry, TomorrowGate.todaySettled(true, state), false)
        assertEquals(TomorrowGateResult.Start, gate("DONE"))
        assertEquals(TomorrowGateResult.Defer("today_run_not_settled"), gate("RUNNING"))
        assertEquals(TomorrowGateResult.Defer("today_retry_pending"), gate("BLOCKED", retry = true))
        assertEquals(TomorrowGateResult.Defer("checkin_pending"), gate("DONE", checkinBusy = true))
        assertEquals(TomorrowGateResult.Defer("another_run_active"), gate("DONE", running = true))

        // Earlier slot (19:00): the any-mode 5 km reservation receipt was never seen (UNCONFIRMED; the pass stopped there).
        val first = Ana(mapOf(Cat.MOV_ANY to listOf(card(Cat.MOV_ANY, any5))), mapOf(id(Cat.MOV_ANY, any5) to ReserveOutcome("UNCONFIRMED", "no_receipt")))
        assertFalse(runner(first, "tomorrow", "TM_1900").complete)
        assertEquals(listOf(id(Cat.MOV_ANY, any5)), first.dispatched)

        // 22:30, the synthetic task: travel cards AND non-travel inputs (check-in, 25 counter, limited) on the 明日 pages.
        val pages = mapOf(Cat.MOV_ANY to listOf(card(Cat.MOV_ANY, any5), card(Cat.MOV_ANY, counter)),
            Cat.WALK to listOf(card(Cat.WALK, checkin), card(Cat.WALK, limited), card(Cat.WALK, walk2), card(Cat.WALK, walk5)))
        val second = Ana(pages, mapOf(id(Cat.WALK, walk2) to ReserveOutcome("RESERVED", "done", 5, true),
            id(Cat.WALK, walk5) to ReserveOutcome("PARTIAL", "reserve_boost_window_closed", 3)))
        val pass = ReserveDay.begin(dayOf(t1), "TM_2230")
        val s = try {
            assertEquals(d1, pass.target)
            // The target day's ledger is live only on the run day, before 23:30, for this pass's own run.
            assertTrue(ReserveDay.live(pass, d1, d, minute(t1), "TM_2230"))
            assertFalse(ReserveDay.live(pass, d1, d, minute(t1), "RT_today"))
            assertFalse(ReserveDay.live(pass, d1, d, minute(jst(6, 23, 30)), "TM_2230"))
            assertFalse(ReserveDay.live(pass, d1, d1, minute(jst(7, 0, 3)), "TM_2230"))
            assertTrue(ReserveDay.live(pass, d, d, minute(t1), "TM_2230"))           // today's own ledger keeps the old rule
            assertTrue(ReserveDay.mayDispatch(minute(t1))); assertFalse(ReserveDay.mayDispatch(minute(jst(6, 22, 23))))
            assertFalse(ReserveDay.mayDispatch(minute(jst(6, 22, 30))));assertFalse(ReserveDay.mayDispatch(minute(jst(6, 23, 23))))
            runner(second, "tomorrow", "TM_2230")
        } finally { ReserveDay.end(pass) }
        assertNull(ReserveDay.active)
        // Only travel inputs: the check-in, the counter and the limited card are never opened nor dispatched.
        for (t in listOf(checkin, counter, limited)) {
            assertFalse(t, t in second.opened)
            assertEquals(t, TomorrowKind.NOT_REGULAR, TomorrowReservePolicy.list(card(Cat.WALK, t), d1, settings()).kind)
        }
        // The 19:00 unconfirmed card is read again and never dispatched twice; walk2 settled; walk5 stopped at 3/5.
        assertEquals(listOf(id(Cat.WALK, walk2), id(Cat.WALK, walk5)), second.dispatched)
        val store = TomorrowReserveStore(prefs("tomorrow"))   // a new instance = a restarted process
        assertEquals("UNCONFIRMED", store.cardState(d1, id(Cat.MOV_ANY, any5)))
        assertEquals("RESERVED", store.cardState(d1, id(Cat.WALK, walk2))); assertEquals("PARTIAL", store.cardState(d1, id(Cat.WALK, walk5)))
        assertFalse(s.complete); assertEquals(1, s.reserved); assertEquals(1, s.partial); assertEquals(1, s.unconfirmed); assertEquals(2, s.held)
        assertTrue(s.line(), s.line().contains("明日($d1)") && s.line().contains("未全部完成"))
        assertTrue(prefs("tomorrow").all.keys.none { it.contains("|$d|") })   // nothing recorded under the run day itself

        // The next main run: its own 00:03 alarm, on the target day.
        val main = jst(7, 0, 3)
        assertEquals(main, DailySchedulePolicy.next(0, 3, t1)); assertTrue(DailySchedulePolicy.due(0, 3, main))
        assertFalse(DailySchedulePolicy.due(0, 3, jst(7, 0, 2))); assertEquals(d1, dayOf(main))
        val rows = listOf(reserveRow(Cat.WALK, walk2, "BOOST_MAX_CONFIRMED", true, 5), reserveRow(Cat.WALK, walk5, "JOINED", true, 3),
            reserveRow(Cat.MOV_ANY, any5, "UNCONFIRMED", false, 0))
        rows.forEach { assertFalse(ReserveDay.handedOver(it, d)); assertTrue(ReserveDay.handedOver(it, d1)) }
        // Only a confirmed attribution + identity counts as done: walk2. walk5 (3/5) and any5 (no receipt) stay 待核実, by name.
        assertEquals(listOf(true, false, false), rows.map { HomeStatusPolicy.rowDone(it, d1) })
        val open = HomeStatusPolicy.handoverOpen(rows, d1)
        assertEquals(listOf(walk5, any5), open.map { it.optString("title") })
        assertTrue(HomeStatusPolicy.handoverLine(open[0]).let { it.contains(walk5) && it.contains("Boost 3/5") && it.contains("待核实") })
        assertTrue(HomeStatusPolicy.handoverLine(open[1]).let { it.contains(any5) && it.contains("预约未确认") })

        // The main run's column sweeps: walk2 / walk5 are in ANA's 参加中 (not joinable); any5's reservation never took, so ANA
        // still lists it as joinable today: never joined here (no replay of that reservation), but 待核実, never a PASS.
        val handed = rows.map { it.optString("key") }.toSet(); val joined = mutableListOf<String>()
        fun sweep(list: MutableList<String>) = runBlocking { ColumnSweepRunner<String> { it }.run(true, mutableSetOf(), scan = { ColumnScan(list.toList()) },
            mayRetry = { false }, exempt = { it in handed }, live = { true }, process = { joined.add(it); list.remove(it); CardStep.NEXT }, recheck = {}) }
        val w = sweep(mutableListOf(key(walk1))); val m = sweep(mutableListOf(key(any5)))
        assertEquals(ColumnSweepPolicy.Verdict.PASS, w.verdict); assertEquals(listOf(key(walk1)), joined)
        assertEquals(ColumnSweepPolicy.Verdict.PENDING_REVIEW, m.verdict); assertEquals(listOf(key(any5)), m.pendingReview)

        // The main run keeps its own required items; each needs its own evidence before 「全部完成」.
        fun incomplete(handover: Int = 0, travel: Boolean = false, official: Int? = 25, login: String = "REWARD_CONFIRMED",
                       reward: Boolean = false, lim: Boolean = false, adsOn: Boolean = true) =
            HomeStatusPolicy.incomplete(true, travel, handover, adsOn, official, login, reward, lim)
        assertTrue(incomplete(handover = open.size))      // everything else done: last evening's open reservations keep it open
        assertFalse(incomplete())
        assertTrue(incomplete(official = 24)); assertTrue(incomplete(official = null)); assertFalse(incomplete(official = null, adsOn = false))
        for (l in listOf("", "UNCONFIRMED", "FAILED", "AD_OPENING", "AD_PLAYING")) assertTrue("login=$l", incomplete(login = l))
        assertFalse(incomplete(login = "NOT_PRESENT"))
        assertTrue(incomplete(travel = true)); assertTrue(incomplete(reward = true)); assertTrue(incomplete(lim = true))
        assertFalse(HomeStatusPolicy.incomplete(false, true, 2, true, null, "", true, true))   // no work of the day at all
        // Before the 00:03 run finishes, the pass's rows alone never make today complete (no finished routine row).
        assertFalse(HomeStatusPolicy.resultsOnly(finished = false, failed = false, incomplete = false, running = false, safetyPending = false))
        assertFalse(HomeStatusPolicy.resultsOnly(true, false, incomplete(handover = open.size), false, false))
        assertTrue(HomeStatusPolicy.resultsOnly(true, false, incomplete(), false, false))
    }

    /** Acceptance 2: today's done / fail / cancel / retry never overwrite tomorrow's state (keys: target day + mode + run). */
    @Test fun todaysDoneFailCancelRetryNeverTouchTomorrowsState() {
        val tp = prefs("tomorrow"); val st = TomorrowReserveStore(tp)
        assertTrue(st.submit(d1, id(Cat.WALK, walk5), "TM_2230")); st.card(d1, id(Cat.WALK, walk5), "TM_2230", "RESERVED", "done:boost=5")
        st.tab(d1, Cat.WALK, "TM_2230", "UNLOCKED_BY_AD")
        val before = tp.all.toMap()
        // Today's routine row of d: done → blocked → stopped → a retry run; keyed by d, a new run starts a fresh row.
        var row: JSONObject? = null
        for ((run, stage, state) in listOf(Triple("RT_1", "CHALLENGES", "DONE"), Triple("RT_1", "ADS", "BLOCKED"),
                Triple("RT_1", "STOPPED", "STOPPED"), Triple("RT_2", "STARTUP", "DONE"))) {
            row = RoutineStore.merged(row, d, run, stage, state, "x", 1L, final = state == "STOPPED")
            assertEquals(d, row.optString("date"))
        }
        assertEquals("RT_2", row!!.optString("runId")); assertFalse(row.getJSONObject("steps").has("ADS"))
        // A today run never writes the pass log; an older pass never writes over the newer pass of the same day.
        assertFalse(TomorrowLogPolicy.mayWrite("TM_2230", "RT_1")); assertFalse(TomorrowLogPolicy.mayWrite("TM_2230", "TM_1900"))
        assertTrue(TomorrowLogPolicy.mayWrite("TM_2230", "TM_2230"))
        // A pass marked incomplete (stop, date change, newer run) is never complete on disk; an unreadable file is not complete.
        assertFalse(TomorrowLogPolicy.completeOnDisk(mapOf(d to JSONObject().put("run", "TM_2230").put("complete", false).toString()), d))
        assertFalse(TomorrowLogPolicy.completeOnDisk(null, d))
        assertFalse(TomorrowLogPolicy.completeOnDisk(mapOf(d to JSONObject().put("complete", true).toString()), d1))
        // Today's limited-video hold (d) is not tomorrow's (d1), and only its own run and card clear it.
        val hp = prefs("hold"); assertTrue(LimitedVideoHold.arm(hp, d, "limited_a", "RT_1"))
        assertNull(LimitedVideoHold.owner(hp, d1)); LimitedVideoHold.clear(hp, d, "RT_2", "limited_a"); assertNotNull(LimitedVideoHold.owner(hp, d))
        // Tomorrow's facts are exactly what the pass left, read back by a new instance (restart).
        assertEquals(before, prefs("tomorrow").all.toMap())
        assertEquals("RESERVED", TomorrowReserveStore(prefs("tomorrow")).cardState(d1, id(Cat.WALK, walk5)))
        assertEquals("UNLOCKED_BY_AD", TomorrowReserveStore(prefs("tomorrow")).tabState(d1, Cat.WALK))
        // Mode: only today → no pass at all; only tomorrow → the pass does not wait for a today run that never comes.
        assertEquals(TomorrowGateResult.Skip("mode_today"), TomorrowGate.decide(AnaMode.TODAY, true, 22 * 60 + 30, 19 * 60, true, false, false, false, false, false))
        assertEquals(TomorrowGateResult.Start, TomorrowGate.decide(AnaMode.TOMORROW, true, 22 * 60 + 30, 19 * 60, true, false, false, false, false, false))
    }

    /** Acceptance 2: duplicate alarms, a restart after the pre-tap mark, and concurrent triggers never dispatch twice. */
    @Test fun duplicateAlarmRestartAndConcurrentTriggersNeverDispatchTwice() {
        // MOV_ANY shows only a non-travel input: nothing to reserve there, and it never holds the pass open.
        val pages = mapOf(Cat.WALK to listOf(card(Cat.WALK, walk2)), Cat.MOV_ANY to listOf(card(Cat.MOV_ANY, counter)))
        val out = mapOf(id(Cat.WALK, walk2) to ReserveOutcome("RESERVED", "done", 5, true))
        val a = Ana(pages, out); assertTrue(runner(a, "dup", "TM_A").complete)
        val b = Ana(pages, out); val again = runner(b, "dup", "TM_B")         // same alarm again, a new process and run id
        assertEquals(listOf(id(Cat.WALK, walk2)), a.dispatched); assertTrue(b.dispatched.isEmpty())
        assertEquals("ALREADY_HANDLED", again.outcomes.single().result); assertTrue(again.complete)
        // A crash right after the pre-tap mark (SUBMITTED, no result): read-only next time, never tapped, kept open.
        assertTrue(TomorrowReserveStore(prefs("crash")).submit(d1, id(Cat.WALK, walk2), "TM_X"))
        val c = Ana(pages, out); val after = runner(c, "crash", "TM_Y")
        assertTrue(c.dispatched.isEmpty()); assertEquals("UNCONFIRMED", after.outcomes.single().result)
        assertFalse(after.complete); assertEquals(1, after.held)
        // Eight triggers at once on one card: exactly one pre-tap mark is accepted.
        val race = TomorrowReserveStore(prefs("race")); val pool = Executors.newFixedThreadPool(8); val go = CountDownLatch(1)
        val wins = (1..8).map { n -> pool.submit(Callable { go.await(); race.submit(d1, id(Cat.WALK, walk2), "TM_$n") }) }
        go.countDown(); assertEquals(1, wins.count { it.get() }); pool.shutdown()
        // Two passes at once: the second cannot begin while the first is active; the gate defers while any run holds the phone.
        val p = ReserveDay.begin(d, "TM_1")
        try {
            val refused = try { ReserveDay.begin(d, "TM_2"); false } catch (e: IllegalStateException) { true }
            assertTrue(refused); assertEquals(p, ReserveDay.active)
        } finally { ReserveDay.end(p) }
        assertNull(ReserveDay.active)
        assertEquals(TomorrowGateResult.Defer("another_run_active"),
            TomorrowGate.decide(AnaMode.BOTH, true, 22 * 60 + 30, 19 * 60, true, true, false, false, true, false))
    }

    /** Acceptance 2: same-name cards of today and tomorrow (and of two target days) stay apart; nothing pending is hidden. */
    @Test fun sameNameCardsOfTodayAndTomorrowStayApart() {
        val s = settings()
        assertEquals(TomorrowKind.WRONG_DAY, TomorrowReservePolicy.list(card(Cat.WALK, walk5, day = 6), d1, s).kind)
        assertNotEquals(id(Cat.WALK, walk5, 6), id(Cat.WALK, walk5, 7))
        // The pass of d (target d1) and the pass of d1 (target d2): one record per target day for the same title.
        val st = TomorrowReserveStore(prefs("same"))
        assertTrue(st.submit(d1, id(Cat.WALK, walk5, 7), "TM_d")); st.card(d1, id(Cat.WALK, walk5, 7), "TM_d", "PARTIAL", "x")
        assertTrue(st.submit(d2, id(Cat.WALK, walk5, 8), "TM_d1"))
        assertEquals("PARTIAL", st.cardState(d1, id(Cat.WALK, walk5, 7))); assertEquals("SUBMITTED", st.cardState(d2, id(Cat.WALK, walk5, 8)))
        assertNull(st.cardState(d2, id(Cat.WALK, walk5, 7))); assertEquals(1, st.openCards(d1)); assertEquals(1, st.openCards(d2))
        // Two same-title cards on one 明日 page: one dispatch only (one identity per title and day).
        val twins = Ana(mapOf(Cat.WALK to listOf(card(Cat.WALK, walk2), card(Cat.WALK, walk2))), mapOf(id(Cat.WALK, walk2) to ReserveOutcome("RESERVED", "done", 5, true)))
        val r = runner(twins, "twins", "TM_T")
        assertEquals(1, twins.dispatched.size); assertEquals(listOf("RESERVED", "ALREADY_HANDLED"), r.outcomes.map { it.result })
        // On the target day, a second instance still joinable under the reserved key is 待核実 in the main run: no join, no PASS.
        val step = ColumnSweepPolicy.decide(0, listOf(key(walk2)), emptySet(), emptySet(), setOf(key(walk2)))
        assertEquals(ColumnSweepPolicy.Verdict.PENDING_REVIEW, step.verdict); assertEquals(listOf(key(walk2)), step.pendingReview)
        assertTrue(step.process.isEmpty())
        val busy = ColumnSweepPolicy.decide(4, listOf(key(walk1), key(walk2)), emptySet(), emptySet(), setOf(key(walk2)))
        assertEquals(ColumnSweepPolicy.Verdict.NO_PROGRESS, busy.verdict); assertTrue(key(walk2) in busy.pendingReview)
        // Today's own same-key row (no reservation source) is today's: never handed over, counted by its own state.
        val today = todayRow(Cat.WALK, walk5, d1, "BOOST_MAX_OBSERVED", 5)
        assertFalse(ReserveDay.handedOver(today, d1)); assertTrue(HomeStatusPolicy.rowDone(today, d1))
        assertTrue(HomeStatusPolicy.handoverOpen(listOf(today), d1).isEmpty())
        // A reservation row whose attribution or identity does not hold is 待核実 (written two days earlier, recorded under
        // another date, max only observed, no key).
        assertTrue(HomeStatusPolicy.handoverSettled(reserveRow(Cat.WALK, walk2, "BOOST_MAX_CONFIRMED", true, 5), d1))
        assertFalse(HomeStatusPolicy.handoverSettled(reserveRow(Cat.WALK, walk2, "BOOST_MAX_CONFIRMED", true, 5).apply{remove("ads")}, d1))
        assertFalse(HomeStatusPolicy.handoverSettled(reserveRow(Cat.WALK, walk2, "BOOST_MAX_CONFIRMED", true, 5, runDay = "2026-12-05"), d1))
        assertFalse(HomeStatusPolicy.handoverSettled(reserveRow(Cat.WALK, walk2, "BOOST_MAX_CONFIRMED", true, 5).put("date", d2), d1))
        assertFalse(HomeStatusPolicy.handoverSettled(reserveRow(Cat.WALK, walk2, "BOOST_MAX_OBSERVED", true, 5), d1))
        assertFalse(HomeStatusPolicy.handoverSettled(reserveRow(Cat.WALK, walk2, "BOOST_MAX_CONFIRMED", true, 5).put("key", ""), d1))
        assertFalse(HomeStatusPolicy.handoverSettled(reserveRow(Cat.WALK, walk2, "BOOST_MAX_CONFIRMED", true, 4), d1))
    }

    @Test fun preparticipationMaxSettlesOnlyTheOriginalDatedTaskAndPreservesItsUnknownAd() {
        val row = reserveRow(Cat.MOV_ANY, any5, "UNCONFIRMED", false, 0)
        val started = jst(6, 22, 40)
        val ad = JSONObject().put("runId", "CH_r").put("index", 1).put("startedAt", started).put("initialJoin", true)
            .put("dispatchPhase", "DISPATCHED").put("adDepartureObserved", true).put("state", "UNCONFIRMED")
            .put("officialBinding", OfficialChallengeBinding.reserve(OfficialChallengeIdentity(3911, null, null),
                d1, key(any5), "CH_r", 1, started, "TM_2230", 0, null, true, started))
        row.getJSONArray("ads").put(ad)
        val original = row.getJSONArray("ads").toString()
        assertNull(ReserveHandoverMax.observation(row, d1, OfficialChallengeIdentity(4000, 33, null), 100, started))
        assertNull(ReserveHandoverMax.observation(row, d2, OfficialChallengeIdentity(3911, 33, null), 100, started))
        val proof = ReserveHandoverMax.observation(row, d1, OfficialChallengeIdentity(3911, 33, null), 100, jst(7, 12, 0))
        assertNotNull(proof)
        row.put(ReserveHandoverMax.FIELD, proof)
        assertTrue(HomeStatusPolicy.handoverSettled(row, d1))
        assertEquals(original, row.getJSONArray("ads").toString())
        assertEquals("UNCONFIRMED", row.getString("state"))
        assertFalse(HomeStatusPolicy.handoverSettled(row, d2))
    }

    @Test fun preparticipationMaxCannotSwitchAnAlreadyBoundParticipation() {
        val row = reserveRow(Cat.WALK, walk2, "JOINED", true, 2)
        val started = jst(6, 22, 40)
        val original = OfficialChallengeIdentity(3961, 77, 1)
        val ad = JSONObject().put("runId", "CH_r").put("index", 3).put("startedAt", started).put("initialJoin", false)
            .put("offeredBefore", 40)
            .put("officialBinding", OfficialChallengeBinding.reserve(original, d1, key(walk2), "CH_r", 3,
                started, "TM_2230", 1, 40, false, started))
        row.getJSONArray("ads").put(ad)
        assertNull(ReserveHandoverMax.observation(row, d1, original.copy(participationId=78), 150, jst(7, 12, 0)))
        val proof = ReserveHandoverMax.observation(row, d1, original, 150, jst(7, 12, 0))
        assertNotNull(proof)
        assertTrue(HomeStatusPolicy.handoverSettled(row.put(ReserveHandoverMax.FIELD, proof), d1))
        assertFalse(ReserveDay.mayOwnAnonymousResume(row, d1))
    }

    /**
     * User 12/06 「统一验收补充」: today checks the check-in first, then the travel columns (an open item is listed, never a
     * reason to skip the rest), then the 25 counter; today is complete only with evidence for all three. Tomorrow is judged
     * only from its own dated travel records.
     */
    @Test fun todayOrderIsCheckinThenTravelThenCounterAndTomorrowReadsOnlyItsTravel() {
        class Port(val travel: RoutineStepResult) : RoutinePort {
            val order = mutableListOf<String>()
            override fun stopped() = false
            override fun sameDate() = true
            override suspend fun progress(stage: String, result: RoutineStepResult) {}
            override suspend fun startup(): RoutineStepResult { order.add("CHECKIN"); return RoutineStepResult("REWARD_CONFIRMED", "签到") }
            override suspend fun challenges(): RoutineStepResult { order.add("TRAVEL"); return travel }
            override suspend fun ads(): RoutineStepResult { order.add("COUNTER"); return RoutineStepResult("LIMIT_REACHED", "官方 25/25") }
            override suspend fun rewards(blockedBefore: Boolean): RoutineStepResult { order.add("REWARDS"); return RoutineStepResult("DONE", "") }
        }
        val complete = Port(RoutineStepResult("DONE", "")); val outcome = runBlocking { RoutineSequence(complete).run() }
        assertEquals(listOf("CHECKIN", "TRAVEL", "COUNTER", "REWARDS"), complete.order); assertEquals("DONE", outcome.state)
        // Travel with open items (待核実 listed): the counter still runs after it, and the day is not DONE.
        val open = Port(RoutineStepResult("PARTIALLY_COMPLETED", "WALK · 徒歩で5km（待核实）"))
        assertEquals("PARTIALLY_COMPLETED", runBlocking { RoutineSequence(open).run() }.state)
        assertEquals(listOf("CHECKIN", "TRAVEL", "COUNTER", "REWARDS"), open.order)
        // Travel stopped but independent of the counter (continueRun): the counter is not skipped; the day stays BLOCKED.
        val blocked = Port(RoutineStepResult("BLOCKED", "travel_blocked", true))
        assertEquals("BLOCKED", runBlocking { RoutineSequence(blocked).run() }.state)
        assertEquals(listOf("CHECKIN", "TRAVEL", "COUNTER", "REWARDS"), blocked.order)
        // Today complete = check-in, travel and counter all with evidence (rewards / limited as configured).
        fun inc(login: String, travel: Boolean, official: Int?) = HomeStatusPolicy.incomplete(true, travel, 0, true, official, login, false, false)
        assertFalse(inc("REWARD_CONFIRMED", false, 25))
        assertTrue(inc("", false, 25)); assertTrue(inc("REWARD_CONFIRMED", true, 25)); assertTrue(inc("REWARD_CONFIRMED", false, 24))
        // Tomorrow: the pass summary is complete from its own pages/outcomes/ledger count only (no check-in, no counter input),
        // and the tomorrow card reads only the pass log entry of its own run day and target.
        val t = TomorrowSummary(true, d1, listOf(TomorrowPage(Cat.WALK, "DONE")), emptyList())
        assertTrue(t.complete); assertFalse(t.copy(held = 1).complete)
        val other = TomorrowHome.Pass(false, "明日($d2)…", d2, true)
        assertEquals("今天尚未运行", TomorrowHome.value(AnaMode.BOTH, true, d1, other))   // another target day's pass is not d1's
    }

    /** Acceptance 2: switching pages only reads; every result is saved by the run itself (commit), never by a page switch. */
    @Test fun displayIsReadOnlyAndResultsAreSavedByTheRunNotByAPageSwitch() {
        fun src(n: String) = File("src/main/java/com/anapocket/auto/$n").readText()
        val home = src("TomorrowHome.kt")
        for (w in listOf(".edit()", ".commit()", ".apply()", "ChallengeStore", "ReliableLedger", "TomorrowReserveStore")) assertFalse(w, home.contains(w))
        val main = src("MainActivity.kt")
        for (w in listOf("TomorrowReserveLog.write", "TomorrowReserveLog.begin", "RoutineStore.update", "RoutineStore.finish", "TomorrowReserveStore"))
            assertFalse(w, main.contains(w))
        val showPage = main.lines().single { it.contains("private fun showPage(") }
        assertFalse(showPage.contains("saveSettings(")); assertFalse(showPage.contains("Store.")); assertFalse(showPage.contains("Log."))
        // The pass and the day's run save their own results, on disk, before they return.
        val step = src("TomorrowReserveStep.kt")
        assertTrue(step.contains("TomorrowReserveLog.write(svc, day, summary, run)")); assertTrue(step.contains(".commit()"))
        assertTrue(src("DailyRoutine.kt").contains("RoutineStore.finish(svc,date,run,saved,summary,evidenceComplete="))
        // The evening pass still cannot write today-only stores. Its one permitted Reward reference is the
        // read-only native scene veto, both before provisioning and at the active runner boundary.
        val pass = src("TomorrowReserve.kt") + step
        val veto = "RewardClaimPolicy.nativeRetained("
        assertTrue(step.substringAfter("override fun stopped()").substringBefore("private suspend fun").contains(veto))
        assertTrue(step.indexOf("check(!"+veto) in 0 until step.indexOf("val engine = AutomationEngine(svc, settings)"))
        val stopReason="RewardClaimPolicy.RETAINED_NATIVE"
        assertTrue(step.contains("check(!"+veto+"svc,day)){"+stopReason+"}"))
        val noReadOnlyVeto=pass.replace(veto,"nativeRead(").replace(stopReason,"retained")
        for (w in listOf("LoginBonusStore", "OfficialAdStore", "DailyAdStore", "RewardClaim", "RoutineStore", "LimitedTaskStep", "StartupFlow", "CheckinStore"))
            assertFalse(w, noReadOnlyVeto.contains(w))
        val probe=src("RewardClaim.kt").substringAfter("internal fun nativeRetained(").substringBefore("\n    }")
        assertTrue(probe.contains("RewardClaimStore.scenePending(")&&probe.contains("RewardClaimStore.read("))
        for(w in listOf(".edit(", ".commit(", ".apply(", "RewardClaimStore.write(", "RewardClaimStore.clear(", "click(", "launchApp("))
            assertFalse(w,probe.contains(w))
        // The tomorrow card and the records section are pure functions of the pass log snapshot.
        val snapshot = mapOf(d to JSONObject().put("run", "TM_2230").put("target", d1).put("line", "明日($d1)预约+Boost5：新约 1").put("complete", false).toString())
        val tonight = TomorrowHome.passOf(snapshot, d)
        assertEquals("今天未全部完成", TomorrowHome.value(AnaMode.BOTH, true, d1, tonight))
        assertEquals("今天尚未运行", TomorrowHome.value(AnaMode.BOTH, true, d2, TomorrowHome.passOf(snapshot, d1)))
        assertTrue(TomorrowHome.record(listOf(d to tonight)).startsWith("12/06 晚 → 目标 12/07"))
    }

    @Test fun aTomorrowOwnerUsesOnlyReadonlyRewardEvidenceAtTheActualNavigationEdge() {
        val previous=java.time.LocalDate.parse(d)
        val source=java.time.LocalDate.parse(d1)
        val original="徒歩で3km移動しよう！|"+previous+"|"+previous // expired, but an unknown accepted output can still arrive
        val book=linkedMapOf(previous to setOf(original))
        val before=book.toMap()
        val choice=mapOf("title" to listOf("受け取りたい報酬を選んでください"),
            "design_bottom_sheet" to listOf(""),"headerLayout" to listOf(""))
        var roles=emptyMap<String,List<String>>()
        var reads=0;var sent=0
        fun retained()=RewardClaimPolicy.retainsNativeScene(d1,d1,true,roles){
            reads++;RewardClaimPolicy.possibleSceneOrigins(book.entries.map{it.key to it.value},source).contains(original)
        }
        assertFalse(retained());assertEquals(0,reads)
        roles=choice // arrives after the old benign preflight; only the existing effect edge is fenced.
        assertFalse(ExistingUiInput.ordinaryNavigation(false,{!retained()}){sent++;true})
        assertEquals(0,sent);assertEquals(1,reads);assertEquals(before,book)
        roles=emptyMap()
        assertTrue(ExistingUiInput.ordinaryNavigation(false,{!retained()}){sent++;true})
        assertEquals(1,sent);assertEquals(1,reads);assertEquals(before,book)
    }
}
