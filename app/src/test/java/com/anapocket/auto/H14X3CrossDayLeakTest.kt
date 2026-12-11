package com.anapocket.auto

import org.junit.Assert.*
import org.junit.Test
import java.io.File

/**
 * H14 X3 (Codex X1 review 12/06, must-fix 2–3, the parts fixable without a device): the reservation pass never writes
 * today's check-in through any startup entry; a run that finishes after midnight only closes its own day; leaving Settings
 * without an edit writes nothing. Pure rules plus source guards (the Android paths have no JVM harness).
 */
class H14X3CrossDayLeakTest {
    private fun src(n: String) = File("src/main/java/com/anapocket/auto/$n").readText()

    @Test fun aRunEndingAfterMidnightIsCrossedAndQueuesNoRetry() {
        assertTrue(RoutineRetryPolicy.crossedMidnight("2026-12-06", "2026-12-07"))
        assertFalse(RoutineRetryPolicy.crossedMidnight("2026-12-07", "2026-12-07"))
        val retry = src("RoutineRetry.kt")
        val body = retry.substringAfter("fun afterRun(").substringBefore("private fun write(")
        assertTrue(body.contains("runDay:String=TokyoDate.of()"))
        assertTrue(body.contains("val date=runDay"))
        assertTrue(body.contains("val delay=if(crossed)null else normal?:noFill"))
        assertFalse("afterRun must not re-read the wall-clock day for its keys", body.contains("val date=TokyoDate.of()"))
        // X4: re-checked right before the alarm is set, and a late turn withdraws the pending mark.
        val late = body.indexOf("crossed_midnight_before_alarm")
        assertTrue(late > 0 && late < body.indexOf("Scheduler.scheduleRoutineRetry"))
    }

    @Test fun theRunsOwnDayIsCarriedToEveryFinishPath() {
        val svc = src("AutoAccessibilityService.kt")
        val routine = svc.substringAfter("fun startDailyRoutine(").substringBefore("kotlinx.coroutines.delay(ROUTINE_WATCHDOG_MS)")
        assertTrue(routine.contains("runDay:String=TokyoDate.of()"))
        assertEquals(3, Regex("controllerFinished\\([^)]*,runDay\\)").findAll(routine).count())
        assertFalse(Regex("controllerFinished\\(this@AutoAccessibilityService,\"?\\w+\"?\\)").containsMatchIn(routine))
        assertTrue(routine.contains("RoutineRetry.afterRun(this@AutoAccessibilityService,run,finalState,endDetail,runDay)"))
        val rec = src("AnaProcessRecovery.kt").substringAfter("fun controllerFinished(").substringBefore("fun defer(")
        assertTrue(rec.startsWith("c:Context,state:String,date:String=TokyoDate.of())"))
        assertFalse(rec.contains("val date=TokyoDate.of()"))
    }

    @Test fun everyStartupEntryIsNavigationOnlyWhileAReservationPassIsActive() {
        val s = src("StartupFlow.kt")
        val entry = s.substringAfter("suspend fun prepare(").substringBefore("private suspend fun prepareGated(")
        assertTrue(entry.contains("prepareGated(run,launch,allowLoginSubmission&&p==null,recordLogin&&p==null,checkLegacyHandover)"))
        assertTrue(entry.contains("ReserveDay.active"))
        assertTrue(s.contains("checkLegacyHandover&&recordLogin&&ReserveDay.active==null&&ChallengeStore.rows"))
        // The only public entry is the gated one, so the home/relaunch recovery callers that omit the flags are covered too.
        assertEquals(1, Regex("fun prepare\\(").findAll(s).count())
    }

    @Test fun leavingSettingsWithoutAnEditWritesNothing() {
        val m = src("MainActivity.kt")
        val save = m.substringAfter("private fun saveSettings(").substringBefore("private fun requestChallengeScan(")
        val noop = save.indexOf("if(next==current)")
        assertTrue(noop > 0)
        assertTrue("the no-op check comes before the durable write", noop < save.indexOf("Prefs.saveBlocking"))
    }
}
