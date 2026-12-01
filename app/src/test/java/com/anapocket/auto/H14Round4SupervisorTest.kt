package com.anapocket.auto

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** H14 R4: the production TaskSupervisor over a file-backed store; a new instance over the same file is a restart. */
class H14Round4SupervisorTest {
    @get:Rule val tmp=TemporaryFolder()
    private val date="2026-12-01"
    private fun file()=File(tmp.root,"ana_task_supervisor_v1.prefs")
    private fun fresh()=TaskSupervisor(FileSharedPreferences(file()))

    @Test fun repeatedRestartsWithoutProgressExitInsteadOfReopening() {
        val s=fresh()
        val a=s.beforeRestart(date,TaskSupervisor.REWARD_RESTART,"claimed=16","RT_A")
        val b=s.beforeRestart(date,TaskSupervisor.REWARD_RESTART,"claimed=16","RT_A")
        val c=s.beforeRestart(date,TaskSupervisor.REWARD_RESTART,"claimed=16","RT_A")
        assertTrue(a.allowed);assertTrue(b.allowed)
        assertFalse(c.allowed);assertEquals(TaskSupervisor.EXIT_REASON,c.reason)
        assertTrue(s.snapshot(date,TaskSupervisor.REWARD_RESTART).exited)
        // The exit is durable: a new process (new instance, same file) and a new run keep refusing.
        val restarted=fresh()
        val d=restarted.beforeRestart(date,TaskSupervisor.REWARD_RESTART,"claimed=16","RT_B_retry")
        assertFalse(d.allowed);assertEquals(TaskSupervisor.EXITED_REASON,d.reason)
        assertEquals(2,restarted.snapshot(date,TaskSupervisor.REWARD_RESTART).restartsWithoutProgress)
    }

    @Test fun replayOfTheDec1NightAllowsTwoRestartsInsteadOfTen() {
        // 12/1 night shape: one card after another, reward ad not started, ANA restarted for each, nothing claimed.
        val s=fresh();var restarts=0;var exits=0
        repeat(10){card->val d=s.beforeRestart(date,TaskSupervisor.REWARD_RESTART,"claimed=16","RT_NIGHT");if(d.allowed)restarts++ else exits++
            if(card>=2)assertFalse("card $card must not reopen ANA",d.allowed)}
        assertEquals(2,restarts);assertEquals(8,exits)
    }

    @Test fun progressBetweenRestartsNeverTriggersAnExitAndLiftsOne() {
        val s=fresh()
        for(i in 1..6)assertTrue(s.beforeRestart(date,TaskSupervisor.ANA_RESTART,"fp-$i","RT_A").allowed)
        // Exit on fp-6, then real progress lifts it.
        assertTrue(s.beforeRestart(date,TaskSupervisor.ANA_RESTART,"fp-6","RT_A").allowed)
        assertFalse(s.beforeRestart(date,TaskSupervisor.ANA_RESTART,"fp-6","RT_A").allowed)
        val after=s.beforeRestart(date,TaskSupervisor.ANA_RESTART,"fp-7","RT_A")
        assertTrue(after.allowed);assertEquals(1,after.restartsWithoutProgress)
        assertFalse(s.snapshot(date,TaskSupervisor.ANA_RESTART).exited)
    }

    @Test fun aRestartIsAllowedOnlyAfterItsCountIsDurable() {
        val p=FileSharedPreferences(file());val s=TaskSupervisor(p)
        p.failCommits=1
        val refused=s.beforeRestart(date,TaskSupervisor.REWARD_RESTART,"claimed=0","RT_A")
        assertFalse(refused.allowed);assertEquals(TaskSupervisor.NOT_DURABLE_REASON,refused.reason)
        assertNull("nothing half-written",fresh().snapshot(date,TaskSupervisor.REWARD_RESTART).progress)
        assertTrue(s.beforeRestart(date,TaskSupervisor.REWARD_RESTART,"claimed=0","RT_A").allowed)
        assertEquals(1,fresh().snapshot(date,TaskSupervisor.REWARD_RESTART).restartsWithoutProgress)
    }

    @Test fun scopesAndBusinessDaysAreSupervisedSeparately() {
        val s=fresh()
        repeat(3){s.beforeRestart(date,TaskSupervisor.REWARD_RESTART,"claimed=3","RT_A")}
        assertFalse(s.beforeRestart(date,TaskSupervisor.REWARD_RESTART,"claimed=3","RT_A").allowed)
        assertTrue("other scope untouched",s.beforeRestart(date,TaskSupervisor.ANA_RESTART,"fp","RT_A").allowed)
        assertTrue("next business day starts clean",s.beforeRestart("2026-12-02",TaskSupervisor.REWARD_RESTART,"claimed=3","RT_C").allowed)
    }

    @Test fun decisionLogIsOneRedactedLine() {
        val line=SupervisorDecision(false,TaskSupervisor.EXIT_REASON,2,TaskSupervisor.REWARD_RESTART,date).logLine("RT_1796000000000\nserial=fakeserial0000x1")
        assertFalse(line.contains('\n'));assertFalse(line.contains("fakeserial0000x1"))
        assertTrue(line.startsWith("SUPERVISOR EXIT scope=reward_restart date=2026-12-01 run=RT_1796000000000"))
        assertTrue(line.contains("reason=no_progress_after_restarts"))
    }
}
