package com.anapocket.auto

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/**
 * H14 X5 (user 12/06 「先收敛本地日期与完成证据」). Synthetic inputs through the real pure functions:
 * - one verdict ([DayCompletion]) gives the home page, the routine summary and the digest the same 「完成」 answer;
 * - a row without a stable identity for today (last evening's same key) never closes today's open entry;
 * - a simulated run keeps its frozen day through finish / stop / defer (source guards: the Android paths have no JVM harness).
 */
class H14X5DayEvidenceTest {
    private val d0 = "2026-12-05"; private val d1 = "2026-12-06"; private val d2 = "2026-12-07"

    private fun row(cat: String, title: String, state: String, boost: Int, joined: Boolean = true, runDay: String? = null) = JSONObject()
        .put("date", d1).put("cat", cat).put("key", "$cat|$title").put("title", title).put("state", state).put("boost", boost).put("joined", joined)
        .apply {
            if (runDay != null) put("reserveRunDay", runDay).put("reserveSource", ReserveDay.SOURCE)
            if (runDay != null && boost == 5) withConfirmedFinalBoost()
        }

    private fun facts(
        columns: Map<String, Boolean> = mapOf("WALK" to true, "BIKE" to true),
        rows: List<JSONObject> = listOf(row("WALK", "A", "BOOST_MAX_CONFIRMED", 5)),
        journal: List<String> = emptyList(), adsOn: Boolean = true, officialLimit:Boolean=true, login: String = "REWARD_CONFIRMED",
        rewardOn: Boolean = false, rewardDone: Boolean = false, limited: Boolean = false, safety: Boolean = false,
    ) = DayCompletion.Facts(d1, columns, rows, journal, adsOn, login, rewardOn, rewardDone, limited, safety,officialLimit)

    /** The three readers' conclusions for one synthetic input, as each caller now derives them. */
    private fun conclusions(f: DayCompletion.Facts): Triple<Boolean, Boolean, Boolean> {
        val v = DayCompletion.judge(f)
        val homeComplete = !(true && !v.complete)                     // MainActivity: incomplete = hasTodayWork && !verdict.complete
        val summaryComplete = RoutineMessage.render(d1, emptyList(), emptyList(), emptyList(), v.travelOpen, "", "", "", false, v.complete)
            .contains("今日任务完成")
        val digest = DigestAna(v.complete, 0, 0, f.adsOn, DigestPolicy.loginLabel(f.login), 0, DigestPolicy.openReason(v, null),officialLimit=f.officialAdLimitObserved)
        val digestComplete = DigestPolicy.anaLine(digest).startsWith("✅")
        return Triple(homeComplete, summaryComplete, digestComplete)
    }

    @Test fun everyItemNeedsItsOwnEvidenceAndAllThreeReadersAgree() {
        val cases = mapOf(
            "all evidence" to (facts() to true),
            "check-in without popup is evidence" to (facts(login = "NOT_PRESENT") to true),
            "check-in unconfirmed" to (facts(login = "UNCONFIRMED") to false),
            "check-in failed" to (facts(login = "FAILED") to false),
            "check-in mid ad" to (facts(login = "AD_PLAYING") to false),
            "check-in never read" to (facts(login = "") to false),
            "column open" to (facts(columns = mapOf("WALK" to true, "BIKE" to false)) to false),
            "own card 3/5" to (facts(rows = listOf(row("WALK", "A", "BOOST_PARTIAL", 3))) to false),
            "journal open" to (facts(journal = listOf("WALK · B（仍可接取，待核实）")) to false),
            "no precise official limit" to (facts(officialLimit=false) to false),
            "ads off" to (facts(adsOn = false, officialLimit=false) to true),
            "reward pending" to (facts(rewardOn = true, rewardDone = false) to false),
            "reward done" to (facts(rewardOn = true, rewardDone = true) to true),
            "limited hold" to (facts(limited = true) to false),
            "safety hold" to (facts(safety = true) to false),
        )
        for ((name, pair) in cases) {
            val (f, expected) = pair
            assertEquals(name, expected, DayCompletion.judge(f).complete)
            assertEquals(name, Triple(expected, expected, expected), conclusions(f))
        }
    }

    @Test fun orderAndReasonFollowCheckinThenTravelThenCounter() {
        val v = DayCompletion.judge(facts(login = "UNCONFIRMED", columns = mapOf("WALK" to false), officialLimit=false))
        assertFalse(v.checkin); assertFalse(v.travel); assertFalse(v.counter)
        assertEquals("签到结果未确认", DigestPolicy.openReason(v, null))
        assertTrue(DigestPolicy.openReason(DayCompletion.judge(facts(columns = mapOf("WALK" to false), officialLimit=false)), null).startsWith("出行未完成：徒步"))
        assertEquals("每日广告未完成", DigestPolicy.openReason(DayCompletion.judge(facts(officialLimit=false)), null))
    }

    @Test fun lastEveningsReservationOfACategoryNowOffStillHoldsTheDayInAllThree() {
        // BIKE is off today; last evening's BIKE reservation reached only 3/5 → listed and the day stays open everywhere.
        val held = row("BIKE", "C", "BOOST_PARTIAL", 3, runDay = d0)
        val f = facts(columns = mapOf("WALK" to true), rows = listOf(row("WALK", "A", "BOOST_MAX_CONFIRMED", 5), held))
        val v = DayCompletion.judge(f)
        assertFalse(v.travel)
        assertTrue(v.travelOpen.single(), v.travelOpen.single().contains("C（昨晚预约，Boost 3/5 未确认满5次，待核实）"))
        assertEquals(Triple(false, false, false), conclusions(f))
        // Settled (date + identity + 5/5 confirmed) it completes the day.
        val settled = row("BIKE", "C", "BOOST_MAX_CONFIRMED", 5, runDay = d0)
        assertTrue(DayCompletion.judge(facts(columns = mapOf("WALK" to true), rows = listOf(row("WALK", "A", "BOOST_MAX_CONFIRMED", 5), settled))).complete)
        // A pass row for another target (run day = today, i.e. tomorrow's) is not today's handover and never counted here.
        val tomorrows = row("BIKE", "D", "RESERVED", 0, joined = false, runDay = d1)
        assertFalse(ReserveDay.handedOver(tomorrows, d1))
    }

    @Test fun withoutAStableIdentityTwoUncertainRecordsAreNeverMerged() {
        // Same key 「WALK|C」: last evening's row says joined (its own instance); today's journal still has C open.
        val lastEvening = row("WALK", "C", "BOOST_PARTIAL", 3, runDay = d0)
        assertFalse("last evening's joined never proves today's same-name card", ReserveDay.provesTodayJoin(lastEvening, d1))
        assertTrue(ReserveDay.provesTodayJoin(row("WALK", "C", "BOOST_PARTIAL", 1), d1))
        assertTrue(ReserveDay.provesTodayJoin(row("WALK", "C", "BOOST_MAX_OBSERVED", 5, joined = false), d1))
        assertFalse(ReserveDay.provesTodayJoin(row("WALK", "C", "UNCONFIRMED", 0, joined = false), d1))
        assertFalse(ReserveDay.provesTodayJoin(null, d1))
        // Both stay listed, separately: the handover line and the open journal entry.
        val v = DayCompletion.judge(facts(rows = listOf(lastEvening), journal = listOf("WALK · C（仍可接取，待核实）")))
        assertEquals(2, v.travelOpen.size)
        assertFalse(v.complete)
        // A title-only lookup cannot close a carried observation.
        val sweep = File("src/main/java/com/anapocket/auto/ChallengeBoost.kt").readText()
        assertFalse(sweep.contains("ledger_joined_or_max_observed"))
    }

    @Test fun duplicateAndRepeatedEvaluationIsStable() {
        val f = facts(rows = listOf(row("WALK", "A", "BOOST_PARTIAL", 3)), journal = listOf("步行 · A（Boost 3/5）", "步行 · A（Boost 3/5）"))
        val a = DayCompletion.judge(f); val b = DayCompletion.judge(f)
        assertEquals(a, b)
        assertEquals("duplicate lines are listed once", a.travelOpen.distinct(), a.travelOpen)
    }

    @Test fun aSimulatedRunKeepsItsFrozenDayAcrossMidnightStopDeferAndRetry() {
        // The run started on d1 and finishes / is stopped / is retried on d2's wall clock.
        assertTrue(RoutineRetryPolicy.crossedMidnight(d1, d2))
        assertFalse(RoutineRetryPolicy.crossedMidnight(d2, d2))
        fun src(n: String) = File("src/main/java/com/anapocket/auto/$n").readText()
        val svc = src("AutoAccessibilityService.kt")
        val routine = svc.substringAfter("fun startDailyRoutine(").substringBefore("kotlinx.coroutines.delay(ROUTINE_WATCHDOG_MS)")
        assertTrue(routine.contains("runDay:String=TokyoDate.of()"))
        assertTrue(routine.contains("currentRun=ActiveRun(run,runDay)"))
        for (call in listOf("controllerStarting(this@AutoAccessibilityService,run,mode,runDay)",
                "defer(this@AutoAccessibilityService,\"foreground_start_temporarily_disallowed\",runDay)",
                "deferUnstarted(this@AutoAccessibilityService,run,runDay)",
                "val routine=DailyRoutineController(this@AutoAccessibilityService)",
                // #27 ② adds the trigger after the frozen day; the day is still the run's own.
                "routine.run(run,mode.manual,mode.challengesOnly,runDay",
                "RoutineRetry.afterRun(this@AutoAccessibilityService,run,finalState,endDetail,runDay)"))
            assertTrue(call, routine.contains(call))
        assertTrue(svc.contains("stoppedRun.routineDay?.let{AnaProcessRecovery.markUserStop(this,stoppedRun.id,it)}"))
        // Inside the recovery store and the main run, these entries take the frozen day instead of re-reading the clock.
        val rec = src("AnaProcessRecovery.kt")
        for (fn in listOf("fun markUserStop(c:Context,run:String,date:String=TokyoDate.of())", "fun deferUnstarted(c:Context,run:String,date:String=TokyoDate.of())",
                "fun resumePending(c:Context,date:String=TokyoDate.of())", "fun controllerStarting(c:Context,run:String,mode:RoutineRunMode,date:String=TokyoDate.of())",
                "fun controllerFinished(c:Context,state:String,date:String=TokyoDate.of())", "fun defer(c:Context,reason:String,date:String=TokyoDate.of())"))
            assertTrue(fn, rec.contains(fn))
        for (fn in listOf("markUserStop", "deferUnstarted", "resumePending", "controllerStarting", "controllerFinished", "defer(c")) {
            val body = rec.substringAfter("fun $fn").substringBefore("\n    fun ").substringBefore("\n    suspend fun ")
            assertFalse("$fn re-reads the wall-clock day", body.contains("val date=TokyoDate.of()"))
        }
        val main = src("DailyRoutine.kt").substringAfter("suspend fun run(run:String,manual:Boolean,challengesOnly:Boolean=false,date:String=TokyoDate.of())")
        assertFalse(main.substringBefore("val port=").contains("val date=TokyoDate.of()"))
    }

    @Test fun oneShownThresholdForAllThreeIncludingTheFinalState() {
        val full = DayCompletion.judge(facts()).complete
        assertTrue(full)
        assertTrue(DayCompletion.shownComplete(full, "DONE", true, false))
        // Full evidence but a PARTIALLY_COMPLETED / STOPPED / BLOCKED / running / unfinished day: not complete anywhere.
        for (st in listOf("PARTIALLY_COMPLETED", "STOPPED", "BLOCKED", "RUNNING", null)) assertFalse("$st", DayCompletion.shownComplete(full, st, true, false))
        assertFalse(DayCompletion.shownComplete(full, "DONE", false, false))
        assertFalse(DayCompletion.shownComplete(full, "DONE", true, true))
        assertFalse(DayCompletion.shownComplete(false, "DONE", true, false))
        // The summary title follows exactly that threshold.
        fun title(st: String) = RoutineMessage.render(d1, emptyList(), emptyList(), emptyList(), emptyList(), "", "", "", st != "DONE",
            DayCompletion.shownComplete(full, st, true, false)).contains("今日任务完成")
        assertTrue(title("DONE")); assertFalse(title("PARTIALLY_COMPLETED")); assertFalse(title("STOPPED"))
        fun src(n: String) = File("src/main/java/com/anapocket/auto/$n").readText()
        assertTrue(src("MainActivity.kt").contains("showResultsOnly=DayCompletion.shownComplete("))
        assertTrue(src("RoutineSummary.kt").contains("DayCompletion.shownComplete(row.optBoolean(\"evidenceComplete\"),row.optString(\"state\"),row.has(\"finishedAt\"),running)"))
        assertTrue(src("DailyDigest.kt").contains("val done=DayCompletion.shownComplete(verdict.complete,routine?.optString(\"state\"),routineFinished,AutoAccessibilityService.isRunning)"))
        val svc = src("AutoAccessibilityService.kt")
        assertTrue(svc.contains("@Volatile private var currentRun=ActiveRun("))
        assertFalse(svc.contains("var currentRunDay"))
    }

    @Test fun anUnreadableJournalHoldsTheDayOnlyWhenTravelIsInScope() {
        val bad = listOf(DayCompletion.JOURNAL_UNREADABLE)
        assertEquals(bad, DayCompletion.journalInScope(bad, true))
        assertEquals(emptyList<String>(), DayCompletion.journalInScope(bad, false))
        assertEquals(listOf("徒步 · B（待核实）"), DayCompletion.journalInScope(listOf("徒步 · B（待核实）", DayCompletion.JOURNAL_UNREADABLE), false))
        // The same text ChallengeScanStore.journalOpenTitles returns on a read failure.
        assertTrue(File("src/main/java/com/anapocket/auto/ChallengeScanStore.kt").readText().contains("\"" + DayCompletion.JOURNAL_UNREADABLE + "\""))
        // No travel at all and only the unreadable line: the day completes; with a column on it does not.
        assertTrue(DayCompletion.judge(facts(columns = emptyMap(), rows = emptyList(), journal = DayCompletion.journalInScope(bad, false))).complete)
        assertFalse(DayCompletion.judge(facts(journal = DayCompletion.journalInScope(bad, true))).complete)
    }

    @Test fun openingTheAppReadsSettingsAndLeavesSchedulingToTheService() {
        val main = File("src/main/java/com/anapocket/auto/MainActivity.kt").readText()
        val onCreate = main.substringAfter("override fun onCreate(").substringBefore("private fun setSettingsEntries(")
        assertFalse(onCreate.contains("Scheduler.schedule(this@MainActivity)"))
        val svc = File("src/main/java/com/anapocket/auto/AutoAccessibilityService.kt").readText()
        assertTrue(svc.substringAfter("override fun onServiceConnected(").contains("Scheduler.schedule(this)"))
    }

    @Test fun theThreeReadersTakeCompletionOnlyFromTheSharedVerdict() {
        fun src(n: String) = File("src/main/java/com/anapocket/auto/$n").readText()
        for (n in listOf("RoutineSummary.kt", "DailyDigest.kt"))
            assertTrue(n, src(n).contains("val facts=DayCompletion.facts(")&&src(n).contains("DayCompletion.judge(facts)"))
        assertTrue(src("MainActivity.kt").contains("DayCompletion.judge(facts)"))
        assertTrue(src("MainActivity.kt").contains("val incomplete=hasTodayWork&&!verdict.complete"))
        assertFalse("the old login rule is gone", src("DailyDigest.kt").contains("login.isNotEmpty()"))
        assertFalse(src("RoutineSummary.kt").contains("login==\"已领取\""))
    }

    @Test fun sameTitleObservationsAreClosedOnlyByTheMatchingOfficialInstance(){
        val title="WALK|徒歩で1km移動しよう！"
        fun entry(state:String)=JSONObject().put("key",title).put("cat","WALK").put("date",d1).put("outcome",state)
        val first=entry("UNCERTAIN").put(PreviousPendingPolicy.OBSERVATION_ID,"a")
        val second=entry("UNCERTAIN").put(PreviousPendingPolicy.OBSERVATION_ID,"b")
        val bound=entry("UNCERTAIN").put("missionId",1).put("participationId",2)
        val different=entry("JOINED").put("missionId",1).put("participationId",3)
        val nextDay=entry("JOINED").put("date",d2).put("missionId",1).put("participationId",2)
        val matching=entry("JOINED").put("missionId",1).put("participationId",2)
        val journal=org.json.JSONArray().put(first).put(second).put(bound).put(different).put(nextDay)
        assertEquals(listOf(first,second,bound),PreviousPendingPolicy.open(journal))
        assertEquals(listOf(first,second),PreviousPendingPolicy.open(journal.put(matching)))
    }
}
