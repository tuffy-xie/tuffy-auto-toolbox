package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * H14 R5b: tomorrow's card is reserved with the video key and Boosted to 5/5 on the spot (real device 12/05 12:51–13:02:
 * 徒歩500m, 「参加予約ができました！ 1回目のブーストをしますか？」, Boost 1–5, 「最大値に到達しました」, 150 pt).
 */
class H14Round5bReserveBoostTest {
    @get:Rule val tmp = TemporaryFolder()
    private val runDay = "2026-12-05"; private val target = "2026-12-06"
    private val pass = ReserveDay.Pass(runDay, target, "TM_1")

    @Test fun dayGateIsTheOldRuleWithoutAPass() {
        assertTrue(ReserveDay.live(null, runDay, runDay, 23 * 60 + 59, "any"))
        assertFalse(ReserveDay.live(null, target, runDay, 19 * 60, "TM_1"))
    }
    @Test fun aPassWorksOnTheTargetLedgerOnlyOnItsRunDayBefore2330AndForItsOwnRun() {
        assertTrue(ReserveDay.live(pass, target, runDay, 19 * 60, "TM_1"))
        assertTrue(ReserveDay.live(pass, target, runDay, 23 * 60 + 29, "TM_1"))
        assertFalse(ReserveDay.live(pass, target, runDay, 23 * 60 + 30, "TM_1"))
        assertFalse(ReserveDay.live(pass, target, target, 0, "TM_1"))           // midnight: the pass is over
        assertFalse(ReserveDay.live(pass, target, runDay, 19 * 60, "CH_today"))  // another run owns the service
        assertFalse(ReserveDay.live(pass, target, runDay, 19 * 60, null))
        // Today's own ledger keeps the plain rule even while a pass is set.
        assertTrue(ReserveDay.live(pass, runDay, runDay, 19 * 60, "x"))
        assertFalse(ReserveDay.live(pass, "2026-12-07", runDay, 19 * 60, "TM_1"))
    }
    @Test fun detailDateIsStrictForTodayAndForTheTarget() {
        assertTrue(ReserveDay.detailDate("2026/12/5", emptyList(), runDay, null))
        assertFalse(ReserveDay.detailDate("明日から2026/12/5", emptyList(), runDay, null))
        assertTrue(ReserveDay.detailDate("明日から2026/12/6", emptyList(), target, pass))
        assertTrue(ReserveDay.detailDate("2026/12/6", listOf("期限", "明日から", "2026/12/6"), target, pass))
        assertFalse(ReserveDay.detailDate("2026/12/6", listOf("期限", "2026/12/6"), target, pass))        // no 明日から anywhere
        assertFalse(ReserveDay.detailDate("2026/12/6", listOf("明日から", "明日から"), target, pass))      // ambiguous
        assertFalse(ReserveDay.detailDate("明日から2026/12/7", emptyList(), target, pass))
        assertFalse(ReserveDay.detailDate("明日から2026/12/6 2026/12/7", emptyList(), target, pass))
        assertFalse(ReserveDay.detailDate("明日から", emptyList(), target, pass))
        assertFalse(ReserveDay.detailDate(null, listOf("明日から"), target, pass))
        assertFalse(ReserveDay.detailDate("明日から2026/12/6", emptyList(), target, ReserveDay.Pass(runDay, "2026-12-07", "TM_1")))
        val nye = ReserveDay.Pass("2026-12-31", "2027-01-01", "TM_2")
        assertTrue(ReserveDay.detailDate("明日から2027/1/1", emptyList(), "2027-01-01", nye))
        assertFalse(ReserveDay.detailDate("明日から2026/1/1", emptyList(), "2027-01-01", nye))
    }
    @Test fun listPeriodNeedsTheTargetDeadline() {
        assertTrue(ReserveDay.listPeriod("2026/12/6まで", target))
        assertTrue(ReserveDay.listPeriod("明日から2026/12/6まで", target))
        assertFalse(ReserveDay.listPeriod("2026/12/5まで", target))
        assertFalse(ReserveDay.listPeriod("2026/12/6", target))
        assertFalse(ReserveDay.listPeriod(null, target))
    }

    private val steps = listOf(50, 50, 50, 50, 100)
    private fun panel(title: String) = listOf(title, "1回目のブーストをしますか？", "現在のチャレンジ達成後の報酬：50pt", "+50", "+50", "+50", "+50", "+100")
    @Test fun theReservationReceiptIsItsOwnKind() {
        val reserved = panel("参加予約ができました！"); val joined = panel("チャレンジをはじめました！")
        assertTrue(InitialJoinReceiptPolicy.matches(50, steps, reserved, reserve = true))
        assertFalse(InitialJoinReceiptPolicy.matches(50, steps, reserved))
        assertTrue(InitialJoinReceiptPolicy.matches(50, steps, joined))
        assertFalse(InitialJoinReceiptPolicy.matches(50, steps, joined, reserve = true))
        assertFalse(InitialJoinReceiptPolicy.matches(50, steps, reserved + "チャレンジをはじめました！", reserve = true))
        assertFalse(InitialJoinReceiptPolicy.matches(40, steps, reserved, reserve = true))                // wrong baseline
        assertFalse(InitialJoinReceiptPolicy.matches(50, listOf(50, 50, 50, 50, 50), reserved, reserve = true))
        assertFalse(InitialJoinReceiptPolicy.matches(50, steps, listOf("参加予約ができました！", "OK"), reserve = true)) // the free reserve's OK
        assertTrue(ChallengeSignals.dialog(reserved)); assertTrue(ChallengeSignals.reserved(reserved)); assertFalse(ChallengeSignals.joined(reserved))
    }

    private fun row(state: String, boost: Int, joined: Boolean, source: String? = ReserveDay.SOURCE, runDay: String = this.runDay,
                    unconfirmed: Boolean = false) = JSONObject().put("key", "WALK|徒歩で500m移動しよう！").put("date", target).put("cat", "WALK")
        .put("title", "徒歩で500m移動しよう！").put("meters", 500).put("joined", joined).put("boost", boost).put("state", state)
        .apply { if (source != null) put("reserveSource", source).put("reserveRunDay", runDay).put("reserveRun", "TM_1") }
        .put("ads", JSONArray().put(JSONObject().put("runId", "CHa").put("index", 1).put("initialJoin", true).put("confirmed", !unconfirmed)
            .put("state", if (unconfirmed) "UNCONFIRMED" else "REWARD_CONFIRMED")))
    @Test fun outcomeReadsTheSavedRowOnly() {
        assertEquals(ReserveOutcome("RESERVED", "done", 5, true), TomorrowReserveOutcomePolicy.of(row("BOOST_MAX_CONFIRMED", 5, true), "done", "ROUTED"))
        assertFalse(TomorrowReserveOutcomePolicy.of(row("BOOST_MAX_CONFIRMED", 5, true), "done", "FAILED").pageTrusted)
        assertEquals("RESERVED", TomorrowReserveOutcomePolicy.of(row("BOOST_MAX_CONFIRMED", 5, true), "done", null).result)
        assertEquals("PARTIAL", TomorrowReserveOutcomePolicy.of(row("JOINED", 3, true), "error:x", null).result)
        assertEquals(3, TomorrowReserveOutcomePolicy.of(row("JOINED", 3, true), "error:x", null).boost)
        assertEquals("UNCONFIRMED", TomorrowReserveOutcomePolicy.of(row("UNCONFIRMED", 0, false), "done", null).result)
        assertEquals("UNCONFIRMED", TomorrowReserveOutcomePolicy.of(null, "error:x", null).result)
        // A today row of the same key is never read as a reservation.
        assertEquals("UNCONFIRMED", TomorrowReserveOutcomePolicy.of(row("BOOST_MAX_CONFIRMED", 5, true, source = null), "done", "ROUTED").result)
    }
    @Test fun aFinishedPassNoLongerHoldsTheTargetDaysNavigation() {
        val left = row("UNCONFIRMED", 2, true, runDay = "2000-01-01", unconfirmed = true)
        assertTrue(ReserveDay.handedOver(left, target)); assertFalse(ChallengeStore.navigationBlockingAd(left))
        assertTrue(ChallengeStore.unconfirmedAd(left))  // the fact itself stays recorded
        val same = row("UNCONFIRMED", 2, true, runDay = TokyoDate.of(), unconfirmed = true)
        assertFalse(ReserveDay.handedOver(same)); assertTrue(ChallengeStore.navigationBlockingAd(same))
        val today = row("UNCONFIRMED", 2, true, source = null, unconfirmed = true)
        assertFalse(ReserveDay.handedOver(today, target)); assertTrue(ChallengeStore.navigationBlockingAd(today))
        assertFalse(ReserveDay.handedOver(row("JOINED", 1, true, source = "other", runDay = "2000-01-01"), target))
    }
    @Test fun onePassAtATime() {
        val p = ReserveDay.begin(runDay, "TM_9")
        try {
            assertEquals(target, p.target); assertTrue(ReserveDay.reserving(target)); assertFalse(ReserveDay.reserving(runDay))
            assertEquals(target, ReserveDay.ledgerDay())
            assertThrows(IllegalStateException::class.java) { ReserveDay.begin(runDay, "TM_10") }
        } finally { ReserveDay.end(p) }
        assertNull(ReserveDay.active); assertFalse(ReserveDay.reserving(target))
    }

    // ---- runner with the production TomorrowReserveRunner and a scripted phone
    private open class Port(val cards: List<TomorrowCard>, val outcomes: ArrayDeque<ReserveOutcome>) : TomorrowPort {
        val reserved = mutableListOf<String>(); var current: TomorrowCard? = null; var closes = 0
        override fun stopped() = false
        override suspend fun prepare(cat: Cat) = true
        override suspend fun locked() = false
        override suspend fun unlock(beforeTap: () -> Boolean) = UnlockTap.NOT_OFFERED
        override suspend fun scan(cat: Cat): List<TomorrowCard> = cards.filter { it.page == cat }
        override suspend fun open(card: TomorrowCard): Boolean { current = card; return true }
        override suspend fun detail() = TomorrowDetail(current!!.title, "2026/12/6", false, null, 1, true, "5ptに参加予約", true)
        override suspend fun reserveAndBoost(card: TomorrowCard, regular: ChallengeCard): ReserveOutcome {
            reserved.add(regular.key); return outcomes.removeFirst() }
        override suspend fun close() { closes++ }
        override fun log(line: String) {}
    }
    private fun settings() = AppSettings(anaMode = "BOTH", catEnabled = Cat.values().associate { it.name to (it == Cat.WALK) },
        catKm = Cat.values().associate { it.name to 5 })
    private fun store() = TomorrowReserveStore(FileSharedPreferences(File(tmp.root, "r.prefs")))
    private val a = TomorrowCard(Cat.WALK, "徒歩で1km移動しよう！", "2026/12/6まで")
    private val b = TomorrowCard(Cat.WALK, "徒歩で2km移動しよう！", "2026/12/6まで")

    @Test fun eachCardGetsOneVideoReserveAndTheNextOnlyAfterATrustedPage() {
        val st = store()
        val port = Port(listOf(a, b), ArrayDeque(listOf(ReserveOutcome("RESERVED", "done", 5, true), ReserveOutcome("RESERVED", "done", 5, true))))
        val r = runBlocking { TomorrowReserveRunner(port, st, settings(), runDay, "TM_1").run() }
        assertEquals(listOf("WALK|徒歩で1km移動しよう！", "WALK|徒歩で2km移動しよう！"), port.reserved)
        assertEquals(2, r.reserved); assertTrue(r.complete)
        // The rescan never reserves again.
        val again = Port(listOf(a, b), ArrayDeque())
        val r2 = runBlocking { TomorrowReserveRunner(again, st, settings(), runDay, "TM_2").run() }
        assertTrue(again.reserved.isEmpty()); assertEquals(2, r2.already)
    }
    @Test fun aPartialBoostGoesOnOnceThePageIsBack() {
        // 12/17 12:15 real run: one 50km card without an ad in front ended the pass; walk, bike and car were never reached.
        val st = store()
        val port = Port(listOf(a, b), ArrayDeque(listOf(ReserveOutcome("PARTIAL", "error:boost_baseline_ordinal_mismatch", 1), ReserveOutcome("RESERVED", "done", 5, true))))
        val r = runBlocking { TomorrowReserveRunner(port, st, settings(), runDay, "TM_1").run() }
        assertEquals(2, port.reserved.size); assertFalse(r.stoppedEarly); assertFalse(r.complete); assertEquals(1, r.reserved); assertEquals(1, r.partial)
    }
    @Test fun anUnfinishedPassWithProgressGoesOnInFiveMinutes() {
        val f = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm").apply { timeZone = java.util.TimeZone.getTimeZone("Asia/Tokyo") }
        fun at(s: String) = f.parse(s)!!.time
        val noon = 12 * 60; val end = at("2026-12-17 12:15")
        fun log(again: Boolean) = JSONObject().put("at", end).put("stopped", !again).put("reserved", 0).put("videos", 1).put("complete", false)
        assertEquals(at("2026-12-17 12:20"), TomorrowAlarm.againAt(end, noon, log(true)))
        assertEquals(at("2026-12-17 13:01"), TomorrowAlarm.againAt(at("2026-12-17 13:00"), noon, log(true)))
        assertEquals(at("2026-12-17 22:30"), TomorrowAlarm.againAt(end, noon, log(false)))
        assertEquals(at("2026-12-17 22:30"), TomorrowAlarm.againAt(end, noon, null))
        assertEquals(at("2026-12-17 22:30"), TomorrowAlarm.againAt(at("2026-12-17 22:29"), noon, log(true)))
        assertEquals("no room left", at("2026-12-18 12:00"), TomorrowAlarm.againAt(at("2026-12-17 23:25"), noon, log(true)))
    }
    @Test fun aSheetStillLoadingIsReadAgain() {
        // 12/17 13:29-13:32 real run: key, period and title unread on three bike cards that were only still loading.
        val full = TomorrowDetail(a.title, "2026/12/6", false, null, 1, true, "5ptに参加予約", true)
        val reads = ArrayDeque(listOf(full.copy(title = null), full.copy(period = null), full.copy(videoReserve = false), full))
        val port = object : Port(listOf(a), ArrayDeque(listOf(ReserveOutcome("RESERVED", "done", 5, true)))) {
            override suspend fun detail() = reads.removeFirst()
        }
        val r = runBlocking { TomorrowReserveRunner(port, store(), settings(), runDay, "TM_1").run() }
        assertEquals(1, r.reserved); assertTrue(r.complete)
    }
    @Test fun aCategoryWithEveryCardReservedIsDone() {
        fun port(all: Boolean) = object : Port(listOf(a), ArrayDeque()) {
            override suspend fun prepare(cat: Cat) = false
            override fun allReserved(cat: Cat) = all
        }
        assertTrue(runBlocking { TomorrowReserveRunner(port(true), store(), settings(), runDay, "TM_1").run() }.complete)
        assertFalse(runBlocking { TomorrowReserveRunner(port(false), store(), settings(), runDay, "TM_2").run() }.complete)
    }
    @Test fun theSameFailureWithoutProgressIsNotStartedAgain() {
        val now = 1_797_480_000_000L; val noon = 12 * 60
        fun log(reserved: Int, videos: Int) = JSONObject().put("at", now).put("stopped", false).put("complete", false).put("reserved", reserved).put("videos", videos)
        assertEquals(TomorrowAlarm.nextAt(now, noon), TomorrowAlarm.againAt(now, noon, log(0, 0)))
        // A pass that only began (crash, kill) has no result and is not repeated either.
        assertEquals(TomorrowAlarm.nextAt(now, noon), TomorrowAlarm.againAt(now, noon, JSONObject().put("at", now).put("complete", false)))
    }
    @Test fun aFullyReservedCategoryDoesNotHoldTheNextCard() {
        // 12/17 12:43 real run: all six MOV_ANY cards reserved, its icon grey; the closed 50km card then blocked the walk card.
        assertTrue(MaxBoostDialogPolicy.reservedCategoryGone(true, "MOV_ANY", "category_strip_no_movement_MOV_ANY"))
        assertFalse(MaxBoostDialogPolicy.reservedCategoryGone(false, "MOV_ANY", "category_strip_no_movement_MOV_ANY"))
        assertFalse(MaxBoostDialogPolicy.reservedCategoryGone(true, "MOV_ANY", "startup_popup_blocks_category_navigation"))
        assertTrue(MaxBoostDialogPolicy.reservationClosed(true, "DETAIL"))
        assertFalse("not closed yet", MaxBoostDialogPolicy.reservationClosed(true, ""))
        assertFalse("today's own card", MaxBoostDialogPolicy.reservationClosed(false, "DETAIL"))
    }
    @Test fun aPartialBoostWithoutThePageStopsThePassAndIsNeverReservedAgain() {
        val st = store()
        var prepares = 0
        val port = object : Port(listOf(a, b), ArrayDeque(listOf(ReserveOutcome("PARTIAL", "error:boost_not_confirmed", 3)))) {
            override suspend fun prepare(cat: Cat) = prepares++ == 0
        }
        val r = runBlocking { TomorrowReserveRunner(port, st, settings(), runDay, "TM_1").run() }
        assertEquals(1, port.reserved.size); assertTrue(r.stoppedEarly); assertFalse(r.complete); assertEquals(1, r.partial)
        assertEquals(0, port.closes)  // no UI action after an untrusted page
        assertEquals("PARTIAL", st.cardState(target, TomorrowReservePolicy.identity(a)))
        val again = Port(listOf(a), ArrayDeque())
        val r2 = runBlocking { TomorrowReserveRunner(again, st, settings(), runDay, "TM_2").run() }
        assertTrue(again.reserved.isEmpty()); assertFalse(r2.complete)
    }
    @Test fun aMaxedCardWhoseFinalDialogDidNotRouteStillStopsThePass() {
        val st = store()
        val port = Port(listOf(a, b), ArrayDeque(listOf(ReserveOutcome("RESERVED", "error:MAX_BOOST_DIALOG_DISMISS_FAILED", 5, false))))
        val r = runBlocking { TomorrowReserveRunner(port, st, settings(), runDay, "TM_1").run() }
        // R5b review 2: 5/5 without a closed, routed final dialog is not settled; it blocks a second video and stays open.
        assertEquals(1, port.reserved.size); assertTrue(r.stoppedEarly); assertEquals(0, r.reserved); assertFalse(r.complete)
        assertEquals("UNROUTED", st.cardState(target, TomorrowReservePolicy.identity(a))); assertEquals(1, r.held)
    }

    @Test fun aStuckCardRestartsAnaAndThePassGoesOnWithoutTappingItAgain() {
        // 12/06 21:05 real run: a playable stuck the 20km card; the pass stopped and every later pass was blocked.
        val st = store(); var recovers = 0
        val port = object : TomorrowPort by Port(listOf(a, b), ArrayDeque(listOf(ReserveOutcome("UNCONFIRMED", "error:ad_timeout", 0), ReserveOutcome("RESERVED", "done", 5, true)))) {
            override suspend fun recoverUntrusted(card: TomorrowCard): Boolean { recovers++; return true }
        }
        val r = runBlocking { TomorrowReserveRunner(port, st, settings(), runDay, "TM_1").run() }
        assertEquals(1, recovers); assertFalse(r.stoppedEarly); assertEquals(1, r.reserved); assertEquals(1, r.unconfirmed)
        assertEquals("UNCONFIRMED", st.cardState(target, TomorrowReservePolicy.identity(a)))
        assertEquals("RESERVED", st.cardState(target, TomorrowReservePolicy.identity(b)))
        // A failed restart keeps the old stop.
        val st2 = TomorrowReserveStore(FileSharedPreferences(File(tmp.root, "r2.prefs")))
        val p2 = object : TomorrowPort by Port(listOf(a, b), ArrayDeque(listOf(ReserveOutcome("UNCONFIRMED", "error:ad_timeout", 0)))) {
            var prepares = 0
            override suspend fun prepare(cat: Cat) = prepares++ == 0
            override suspend fun recoverUntrusted(card: TomorrowCard) = false
        }
        assertTrue(runBlocking { TomorrowReserveRunner(p2, st2, settings(), runDay, "TM_1").run() }.stoppedEarly)
        // Codex B18h: a 5/5 whose final dialog did not route (UNROUTED) is never restarted; its dialog stays for the handover.
        val st3 = TomorrowReserveStore(FileSharedPreferences(File(tmp.root, "r3.prefs"))); var asked = 0
        val p3 = object : TomorrowPort by Port(listOf(a, b), ArrayDeque(listOf(ReserveOutcome("RESERVED", "error:MAX_BOOST_DIALOG_DISMISS_FAILED", 5, false)))) {
            override suspend fun recoverUntrusted(card: TomorrowCard): Boolean { asked++; return true }
        }
        assertTrue(runBlocking { TomorrowReserveRunner(p3, st3, settings(), runDay, "TM_1").run() }.stoppedEarly); assertEquals(0, asked)
        // The restart helper refuses without a live ad window and keeps its own liveness (it may clear after 23:23).
        val step = File("src/main/java/com/anapocket/auto/TomorrowReserveStep.kt").readText().substringAfter("override suspend fun recoverUntrusted(")
        assertTrue(step.contains("AutoAccessibilityService.foregroundStamp")); assertTrue(step.contains("wid == r.windowId"))
        assertTrue(step.contains("probe() != w1")); assertTrue(step.contains("restartedAttempts.add(attempt)"))
        assertFalse(step.substringBefore("override suspend fun").contains("AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity)"))
        val svc = File("src/main/java/com/anapocket/auto/AutoAccessibilityService.kt").readText()
        assertTrue(svc.contains("foregroundStamp = Triple(component, event.packageName?.toString().orEmpty(), event.windowId)"))
    }
    @Test fun onlyTheOriginalStalledReservationSceneMayBeRemovedOnTheNextPass() {
        val sdk = "com.unity3d.ads.adplayer.FullScreenWebViewDisplay"
        val ad = JSONObject().put("state", "UNCONFIRMED").put("reason", "ad_timeout_95s")
            .put("dispatchPhase", "DISPATCHED").put("adDepartureObserved", true)
            .put("startedAt", 1_000L).put("stallBackRequestedAt", 90_000L).put("finishedAt", 104_000L)
            .put("stallBackActivity", sdk).put("stallReview", JSONObject().put("quietMs", 30_879L)
                .put("frameKey", "tree:original").put("finishedAt", 103_000L))
        assertTrue(ReservationStallRecovery.matches(ad, sdk, "tree:original"))
        assertFalse(ReservationStallRecovery.matches(ad, sdk, "tree:another"))
        assertFalse(ReservationStallRecovery.matches(ad, "com.google.android.gms.ads.AdActivity", "tree:original"))
        assertFalse(ReservationStallRecovery.matches(JSONObject(ad.toString()).put("confirmed", true), sdk, "tree:original"))
        assertFalse(ReservationStallRecovery.matches(JSONObject(ad.toString()).apply { remove("stallReview") }, sdk, "tree:original"))
    }
    @Test fun aLeftoverBoostPromptIsClearedByOneRestartWithoutTappingIt() {
        // 12/06 22:25: a user stop mid-Boost left 「2回目のブーストをしますか？」; every page of the next pass was blocked.
        val p = File("src/main/java/com/anapocket/auto/TomorrowReserveStep.kt").readText()
            .substringAfter("override suspend fun prepare(cat: Cat): Boolean").substringBefore("override suspend fun locked()")
        assertTrue(p.contains("promptRestarts >= 1")); assertTrue(p.contains("val next = ChallengeSignals.nextBoost(l)")); assertTrue(p.contains("next in 1..4"))
        assertTrue(p.contains("!MaxBoostCoordinator.visible(ctx)")); assertTrue(p.contains("promptWindow() != w1"))
        assertTrue(p.contains("ManagedAppCleanup.run(ctx, StartupPolicy.ANA"))
        // Nothing on the Boost prompt is ever tapped (no ブーストをやめる, no button_no click, no Back).
        val restart = p.substringAfter("val w1 = promptWindow()")
        assertFalse(restart.contains("ACTION_CLICK")); assertFalse(p.contains("tap(")); assertFalse(p.contains("GLOBAL_ACTION_BACK"))
        // 22:40 + user rule: the resume question goes through today's official 再開 loop for this pass's own reservation, never やめる.
        val resume = p.substringBefore("val w1 = promptWindow()")
        assertTrue(resume.contains("controller.resumeReservedInterrupted(")); assertTrue(resume.contains("inspectedResumeWindows[prompt.windowId]"))
        assertFalse(resume.contains("ACTION_CLICK")); assertFalse(resume.contains("\"やめる\""))
        assertTrue(p.contains("return resumed() == true"))
        val ch = File("src/main/java/com/anapocket/auto/ChallengeBoost.kt").readText()
            .substringAfter("suspend fun resumeReservedInterrupted(").substringBefore("suspend fun run(")
        // 12/17: one way only: tap, then ANA's own panel names the card. No ledger question stands before the tap.
        assertTrue(ch.contains("openUnassignedResume(runId, date, open, restartedAfterAd) { open }")); assertFalse(ch.contains("openResumeRows("))
        assertTrue(ch.contains("r.optString(\"reserveRunDay\")==pass.runDay")); assertTrue(ch.contains("ReserveDay.mayDispatch(TomorrowClock.nowMinute())"))
    }
    @Test fun aCloseControlWithoutAreaNeverHidesTheSdksOwnClose() {
        val close = File("src/main/java/com/anapocket/auto/AdUiClose.kt").readText().substringAfter("fun labelledClose(").substringBefore("// SDK stages precede")
        assertTrue(close.indexOf("b.width()<=0||b.height()<=0") in 1 until close.indexOf("if(!google)return true"))
    }
    /** 12/17 14:57 CAR 40km: 250pt before the fifth ad, ANA's max panel says 300pt. */
    @Test fun anasMaxPanelProvesALateFifthBoost() {
        val labels = listOf("チャレンジ達成後の報酬が", "最大値に到達しました！", "現在のチャレンジ達成後の報酬：", "300pt", "1回", "+50pt", "2回", "+50pt", "3回", "+50pt", "4回", "+50pt", "5回", "+50pt", "OK")
        assertEquals("ADVANCED", OpaqueRecoveryPolicy.outcome(4, 250, 300, listOf(50, 50, 50, 50, 50), labels))
        val visible = File("src/main/java/com/anapocket/auto/ChallengeBoost.kt").readText().substringAfter("suspend fun resumeVisibleReservation(").substringBefore("suspend fun run(")
        assertTrue(visible.contains("MaxBoostCoordinator.visible(svc)")); assertTrue(visible.contains("sameParticipation(shown)"))
    }
    /** 12/17: every reserved card's final OK prepared the whole column again (about 30 s each). */
    @Test fun aReservedCardKeepsTheListThatIsAlreadyThereLikeATodayCard() {
        val restore = File("src/main/java/com/anapocket/auto/MaxBoostCoordinator.kt").readText()
            .substringAfter("override suspend fun restoreCategory(").substringBefore("override suspend fun deferClosedList(")
        val keep = restore.indexOf("engine.keepCategory(c,if(reserving)1 else 0)")
        assertTrue(keep > restore.indexOf("page==MaxBoostPage.DETAIL")); assertTrue(restore.indexOf("engine.prepareTomorrowCategory(c)") > keep)
        val open = File("src/main/java/com/anapocket/auto/AutomationEngine.kt").readText()
            .substringAfter("suspend fun openLimitedCard(").substringBefore("private suspend fun findLimitedCard(")
        assertTrue(open.indexOf("findLimitedCard(card,8)") in 1 until open.indexOf("scrollToTop()"))
    }
    @Test fun theHomeButtonRunsOnlyTheSameReservationPass() {
        val home = File("src/main/java/com/anapocket/auto/MainActivity.kt").readText().substringAfter("btn(R.id.btnRunTomorrow).setOnClickListener{").substringBefore("btn(R.id.btnRescanChallenges).setOnClickListener")
        assertTrue(home.contains("triggerTomorrow(\"manual\")")); assertTrue(home.contains("AutoAccessibilityService.isRunning"))
        assertFalse(home.contains("startDailyRoutine")); assertFalse(home.contains("current.copy("))
    }
    @Test fun theReservationPassNoLongerRefusesTheApprovedSingleBack() {
        val src = File("src/main/java/com/anapocket/auto/ChallengeBoost.kt").readText()
        assertFalse(src.contains("stall_back_refused reason=reservation_pass"))
    }

    // ---- R5b review 3: leftover dialog close-only binding
    private fun reservedRow(key: String, pid: Long, runDay: String = "2000-01-01", joined: Boolean = true, dispatched: Boolean = true,
                            source: String? = ReserveDay.SOURCE) = JSONObject().put("key", key).put("date", target).put("joined", joined)
        .apply { if (source != null) put("reserveSource", source).put("reserveRunDay", runDay) }
        .put("ads", JSONArray().put(JSONObject().put("dispatchPhase", if (dispatched) "DISPATCHED" else "ARMED").put("adDepartureObserved", dispatched)
            .put("confirmed", dispatched).put("officialReceiptIdentity", JSONObject().put("missionId", 3960).put("participationId", pid))))
    @Test fun aLeftoverDialogBindsOnlyToOneHandedOverJoinedReservationByAnaIds() {
        val a = reservedRow("WALK|a", 11L); val b = reservedRow("WALK|b", 22L)
        assertEquals("WALK|a", ReserveHandover.owner(listOf(a, b), 3960, 11L, target)?.optString("key"))
        assertNull(ReserveHandover.owner(listOf(a, b), 3960, null, target))                      // ids unreadable
        assertNull(ReserveHandover.owner(listOf(a, b), 3961, 11L, target))                       // another mission
        assertNull(ReserveHandover.owner(listOf(a, reservedRow("WALK|c", 11L)), 3960, 11L, target)) // ambiguous
        assertNull(ReserveHandover.owner(listOf(reservedRow("WALK|a", 11L, runDay = target)), 3960, 11L, target)) // pass not over
        assertNull(ReserveHandover.owner(listOf(reservedRow("WALK|a", 11L, source = null)), 3960, 11L, target))   // a today row
        assertNull(ReserveHandover.owner(listOf(reservedRow("WALK|a", 11L, joined = false)), 3960, 11L, target))
        assertNull(ReserveHandover.owner(listOf(reservedRow("WALK|a", 11L, dispatched = false)), 3960, 11L, target)) // only ARMED
    }
    @Test fun onlyAnasOwnBoostDialogShapesAreLeftovers() {
        assertTrue(ReserveHandover.boostDialog(1, listOf("2回目のブーストをしますか？")))
        assertFalse(ReserveHandover.boostDialog(0, listOf("2回目のブーストをしますか？")))
        assertFalse(ReserveHandover.boostDialog(1, listOf("ホーム", "参加可能")))
    }

    @Test fun noReservationAdStartsWithinSevenMinutesOf2330() {
        assertTrue(ReserveDay.mayDispatch(23 * 60 + 22)); assertFalse(ReserveDay.mayDispatch(23 * 60 + 23)); assertFalse(ReserveDay.mayDispatch(23 * 60 + 30))
    }

    // ---- R5b review (Codex 12/05 round 1)
    @Test fun aStaleTomorrowSheetIsNeverTodaysDetailAndTheThirdLayoutIsRead() {
        assertFalse(ReserveDay.detailDate("2026/12/6", listOf("明日から", "2026/12/6"), target, null))   // after midnight, no pass
        assertTrue(ReserveDay.detailDate("2026/12/6", listOf("期限", "2026/12/6"), target, null))
        assertTrue(ReserveDay.detailDate("明日から", listOf("期限", "明日から", "2026/12/6"), target, pass))
        assertFalse(ReserveDay.detailDate("明日から", listOf("明日から", "2026/12/6", "2026/12/7"), target, pass)) // two dates
        assertFalse(ReserveDay.detailDate("明日から", listOf("明日から", "2026/12/7"), target, pass))
    }
    @Test fun aHandedOverReservationNeitherHoldsNorCompletesATodayCategory() {
        val left = row("UNCONFIRMED", 2, true, runDay = "2000-01-01", unconfirmed = true)
        assertTrue(ChallengeScanStore.confirmedRows(JSONArray().put(left), target, Cat.WALK, 5000))
        assertFalse(ChallengeScanStore.confirmedRows(JSONArray().put(row("UNCONFIRMED", 2, true, source = null, unconfirmed = true)), target, Cat.WALK, 5000))
    }
    @Test fun aRescanCountsLedgerCardsThatLeftTheListAndNeverUpgradesThemToAlready() {
        val st = store()
        runBlocking { TomorrowReserveRunner(Port(listOf(a), ArrayDeque(listOf(ReserveOutcome("PARTIAL", "error:x", 3)))), st, settings(), runDay, "TM_1").run() }
        // 22:30: the card moved to 予約中, the 明日 list is empty.
        val gone = runBlocking { TomorrowReserveRunner(Port(emptyList(), ArrayDeque()), st, settings(), runDay, "TM_2").run() }
        assertEquals(1, gone.held); assertFalse(gone.complete); assertTrue(gone.line().contains("账本未结 1"))
        // Still listed, now showing the reservation mark: stays PARTIAL, never ALREADY.
        val marked = object : TomorrowPort by Port(listOf(a), ArrayDeque()) {
            override suspend fun detail() = TomorrowDetail(a.title, "2026/12/6", false, target, 1, true, "", false)
        }
        val r = runBlocking { TomorrowReserveRunner(marked, st, settings(), runDay, "TM_3").run() }
        assertEquals("PARTIAL", st.cardState(target, TomorrowReservePolicy.identity(a))); assertEquals(1, r.partial); assertFalse(r.complete)
    }

    // ---- R5b review (Codex 12/05 round 4)
    private fun firstOnly(phase: String, joined: Boolean = false, runDay: String = "2000-01-01", departed: Boolean = phase == "DISPATCHED") =
        JSONObject().put("key", "WALK|n").put("date", target).put("joined", joined).put("boost", 0).put("state", "UNCONFIRMED")
            .put("reserveSource", ReserveDay.SOURCE).put("reserveRunDay", runDay)
            .put("ads", JSONArray().put(JSONObject().put("initialJoin", true).put("confirmed", false).put("dispatchPhase", phase)
                .put("adDepartureObserved", departed).put("officialBinding", JSONObject().put("missionId", 3970).put("participationId", JSONObject.NULL))))
    @Test fun theTapItselfKeepsOneMoreMinuteThanTheWriteAndNeverReaches2330() {
        assertTrue(ReserveDay.mayTap(23 * 60 + 23)); assertFalse(ReserveDay.mayTap(23 * 60 + 24))
        assertFalse(ReserveDay.mayDispatch(23 * 60 + 23))
        assertTrue((ReserveDay.LAST_DISPATCH_MINUTE + 1) * 60 + 300 <= TomorrowWindowPolicy.STOP_MINUTE * 60) // 300 s cap fits
    }
    private fun late(key: String, state: String, joined: Boolean, boost: Int, reward: Int) = LateMaxRow(key, target, state, joined, boost, false,
        boost + 1, boost + 1, false, false, true, "DISPATCHED", "completion_not_confirmed", reward, reward)
    @Test fun aSavedFifthReceiptBeforeItsFinalStateKeepsALateMaxDialogAmbiguous() {
        val today = late("CAR|t", "UNCONFIRMED", true, 4, 400)
        val base = LateMaxDialogPolicy.pick(listOf(today), target, 400)
        assertEquals("CAR|t", base)
        assertNull(LateMaxDialogPolicy.pick(listOf(today, late("WALK|r", "JOINED", true, 5, 400)), target, 400))
        assertEquals(base, LateMaxDialogPolicy.pick(listOf(today, late("WALK|r", "JOINED", true, 5, 150)), target, 400))
    }
    @Test fun anUnsavedReserveReceiptIsOwnedOnlyThroughAnasReservationCopyAndTheDispatchedMission() {
        val receipt = listOf("参加予約ができました！", "1回目のブーストをしますか？", "ブーストをやめる")
        val unsaved = firstOnly("DISPATCHED")
        assertEquals("WALK|n", ReserveHandover.owner(listOf(unsaved), 3970, 77L, target, receipt)?.optString("key"))
        assertNull(ReserveHandover.owner(listOf(unsaved), 3970, 77L, target))                                         // no reserve copy
        assertNull(ReserveHandover.owner(listOf(unsaved), 3970, 77L, target, listOf("参加予約ができました！", "2回目のブーストをしますか？")))
        assertNull(ReserveHandover.owner(listOf(unsaved), 3971, 77L, target, receipt))                                 // another mission
        assertNull(ReserveHandover.owner(listOf(firstOnly("ARMED")), 3970, 77L, target, receipt))                     // never dispatched
        assertNull(ReserveHandover.owner(listOf(firstOnly("DISPATCHED", departed = false)), 3970, 77L, target, receipt))
        assertNull(ReserveHandover.owner(listOf(firstOnly("DISPATCHED", runDay = target)), 3970, 77L, target, receipt)) // pass day
    }
    @Test fun aDisabledCloseIsNotAGoneDialog() {
        val p = "us.ana_pocket.ANAPocket:id/"
        assertTrue(ReserveHandover.dialogTrace(setOf(p + "title_count"), listOf("ホーム")))
        assertTrue(ReserveHandover.dialogTrace(setOf(p + "button_no"), listOf("ホーム")))
        assertTrue(ReserveHandover.dialogTrace(emptySet(), listOf("3回目のブーストをしますか？")))
        assertFalse(ReserveHandover.dialogTrace(setOf(p + "text_name"), listOf("ホーム", "ためる")))
    }
    @Test fun anAnonymousResumeStillCountsAMidBoostReservation() {
        assertTrue(ReserveDay.mayOwnAnonymousResume(row("JOINED", 3, true, runDay = "2000-01-01"), target))
        assertTrue(ReserveDay.mayOwnAnonymousResume(row("AD_BUDGET_REACHED", 0, true, runDay = "2000-01-01"), target))
        // A 5/5 reservation counts until its final dialog close was verified (ROUTED).
        assertTrue(ReserveDay.mayOwnAnonymousResume(row("BOOST_MAX_CONFIRMED", 5, true, runDay = "2000-01-01"), target))
        assertFalse(ReserveDay.mayOwnAnonymousResume(row("BOOST_MAX_CONFIRMED", 5, true, runDay = "2000-01-01"), target, maxRouted = true))
        assertFalse(ReserveDay.mayOwnAnonymousResume(row("UNCONFIRMED", 0, false, runDay = "2000-01-01"), target))
        assertFalse(ReserveDay.mayOwnAnonymousResume(row("JOINED", 3, true, runDay = target), target))
        assertFalse(ReserveDay.mayOwnAnonymousResume(row("JOINED", 3, true, source = null), target))
    }
    @Test fun anAnonymousResumeIsDeclinedOnlyWhenOnlyOneReservationCouldOwnIt() {
        val res = row("BOOST_MAX_CONFIRMED", 5, true, runDay = "2000-01-01")
        assertTrue(ReserveHandover.anonymousResumeIsReservations(listOf(res), target) { false })
        assertFalse(ReserveHandover.anonymousResumeIsReservations(listOf(res), target) { true })            // its close was verified
        val todayPending = row("JOINED", 2, true, source = null)
        assertFalse(ReserveHandover.anonymousResumeIsReservations(listOf(res, todayPending), target) { false }) // a today row could own it
        assertFalse(ReserveHandover.anonymousResumeIsReservations(listOf(res, JSONObject(res.toString()).put("key", "WALK|b")), target) { false })
        // R5b review 8: a today 5/5 not yet ROUTED could own it too; once ROUTED it cannot.
        val todayMax = row("BOOST_MAX_CONFIRMED", 5, true, source = null).put("key", "WALK|today")
        assertFalse(ReserveHandover.anonymousResumeIsReservations(listOf(res, todayMax), target) { false })
        assertTrue(ReserveHandover.anonymousResumeIsReservations(listOf(res, todayMax), target) { it.optString("key") == "WALK|today" })
    }
    @Test fun onlyAReservationsOwnDetailIsLeftBeforeTheJournal() {
        val res = row("JOINED", 3, true, runDay = "2000-01-01").put("title", "徒歩で1km移動しよう！")
        val today = row("BOOST_MAX_CONFIRMED", 5, true, source = null).put("title", "電車で5km移動しよう！")
        assertEquals(setOf("徒歩で1km移動しよう！"), ReserveHandover.reservationTitles(listOf(res, today), target, "電車で5km移動しよう！"))
        assertEquals(setOf("徒歩で1km移動しよう！"), ReserveHandover.reservationTitles(listOf(res, today), target, null))
        // Only today's ledger's handed-over rows; never the journal's own title.
        assertEquals(emptySet<String>(), ReserveHandover.reservationTitles(listOf(today), target, null))
        assertEquals(emptySet<String>(), ReserveHandover.reservationTitles(listOf(res), target, "徒歩で1km移動しよう！"))
    }
    @Test fun aStaleControllerEventIsAcceptedOnlyForTheCleanWindowJustVerified() {
        val p = "us.ana_pocket.ANAPocket:id/"
        val ids = setOf(p + "list"); val labels = listOf("参加可能")
        assertTrue(ReserveHandover.cleanWindowAccepted(7, target, 1_000, 7, target, 60_000, ids, labels))
        assertFalse(ReserveHandover.cleanWindowAccepted(null, null, null, 7, target, 60_000, ids, labels))
        assertFalse(ReserveHandover.cleanWindowAccepted(7, target, 1_000, 8, target, 60_000, ids, labels))       // another window
        assertFalse(ReserveHandover.cleanWindowAccepted(7, runDay, 1_000, 7, target, 60_000, ids, labels))       // another day
        assertFalse(ReserveHandover.cleanWindowAccepted(7, target, 1_000, 7, target, 200_000, ids, labels))      // too late
        assertFalse(ReserveHandover.cleanWindowAccepted(7, target, 1_000, 7, target, 60_000, ids + (p + "title_count"), labels)) // not clean
    }
    @Test fun aReservationDetailIsBoundByItsNameAndDayAndLeftOnlyForAListOrHome() {
        val p = "us.ana_pocket.ANAPocket:id/"
        val ids = setOf(p + "design_bottom_sheet", p + "close", p + "text_name", p + "text_date", p + "text_attended")
        val labels = listOf("徒歩で1km移動しよう！", "2026/12/6", "参加済み")
        val title = "徒歩で1km移動しよう！"
        assertTrue(ReserveHandover.detailOf(ids, labels, title, "2026/12/6", title, target))
        assertFalse(ReserveHandover.detailOf(ids, labels + "明日から", title, "2026/12/6", title, target))
        assertFalse(ReserveHandover.detailOf(ids, labels, "電車で5km移動しよう！", "2026/12/6", title, target))
        assertFalse(ReserveHandover.detailOf(ids, labels, title, "2026/12/7", title, target))
        assertFalse(ReserveHandover.detailOf(ids + "android:id/message", labels, title, "2026/12/6", title, target))
        assertFalse(ReserveHandover.detailOf(ids + (p + "title_count"), labels, title, "2026/12/6", title, target))
        assertTrue(ReserveHandover.listOrHome(setOf(p + "list"), listOf("参加可能")))
        assertFalse(ReserveHandover.listOrHome(setOf(p + "list", p + "title_count"), listOf("参加可能")))
        assertFalse(ReserveHandover.listOrHome(setOf(p + "list", "android:id/message"), listOf("参加可能")))
        // R5b review 12: the journal classifier's own overlay markers and a detail sheet are never "clean".
        for (m in listOf(p + "image_close", p + "title_join", p + "button_no", "android:id/button1", p + "design_bottom_sheet"))
            assertFalse(m, ReserveHandover.listOrHome(setOf(p + "list", m), listOf("参加可能")))
        assertTrue(ReserveHandover.listOrHome(setOf(p + "list", p + "text_name"), listOf("参加可能")))  // list cards carry text_name
        assertFalse(ReserveHandover.listOrHome(ids, labels))
    }
    @Test fun todaysJournalActsOnAMaxDialogOnlyWithItsOwnIds() {
        fun ad(m: Long, p: Long?) = JSONObject().put("officialBinding", JSONObject().put("missionId", m).also { if (p != null) it.put("participationId", p) })
        val res = row("BOOST_MAX_CONFIRMED", 5, true, runDay = "2000-01-01").put("key", "WALK|res")
            .put("ads", org.json.JSONArray().put(ad(7, 70)))
        val today = row("BOOST_MAX_CONFIRMED", 5, true, source = null).put("key", "WALK|today")
            .put("ads", org.json.JSONArray().put(ad(9, null)).put(ad(9, 90)))
        val rows = listOf(res, today)
        assertTrue(ReserveHandover.journalOwns(rows, "WALK|today", 9, 90, target))
        assertFalse(ReserveHandover.journalOwns(rows, "WALK|today", 7, 70, target))     // the reservation's dialog
        assertFalse(ReserveHandover.journalOwns(rows, "WALK|today", null, null, target)) // unreadable ids prove nothing
        assertFalse(ReserveHandover.journalOwns(rows, "WALK|today", 9, null, target))
        assertFalse(ReserveHandover.journalOwns(rows, "WALK|res", 7, 70, target))       // never a reservation's journal
        // An old today row without recorded ids: only when no reservation recorded that mission.
        val legacy = row("BOOST_MAX_CONFIRMED", 5, true, source = null).put("key", "WALK|old").put("ads", org.json.JSONArray().put(JSONObject()))
        assertTrue(ReserveHandover.journalOwns(listOf(res, legacy), "WALK|old", 9, 90, target))
        assertFalse(ReserveHandover.journalOwns(listOf(res, legacy), "WALK|old", 7, 71, target))
    }
    @Test fun aReservationStoppedAtZeroLeavesItsPromptButATodayCardNever() {
        val p = "us.ana_pocket.ANAPocket:id/"
        val ids = setOf("title_count", "current_point", "button_no", "button_no_text").map { p + it }.toSet()
        val ls = listOf("参加予約ができました！", "1回目のブーストをしますか？", "現在のチャレンジ達成後の報酬：50pt", "ブーストをやめる")
        assertTrue(BudgetBoostPromptPolicy.matches(ids, ls, "AD_BUDGET_REACHED", 0, 50, reserveZero = true))
        assertFalse(BudgetBoostPromptPolicy.matches(ids, ls, "AD_BUDGET_REACHED", 0, 50))
        assertFalse(BudgetBoostPromptPolicy.matches(ids, ls, "AD_BUDGET_REACHED", 1, 50, reserveZero = true))
    }
}
