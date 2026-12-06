package com.anapocket.auto

import org.junit.Assert.*
import org.junit.Test

/** Codex review of B10 (e3bd51a), local synthetic states only. */
class StateIntegrityRound10Test {
    /** Codex B10: a result downgraded by the last check never carries the earlier finished-looking text. */
    @Test fun aDowngradedResultNeverCarriesTheOldSuccessText(){
        val done=RoutineOutcome("DONE","今日流程已处理",emptyMap())
        val stopped=RoutineFinalPolicy.settle(done,true,true)
        assertEquals("STOPPED",stopped.state)
        val s=RoutineFinalPolicy.changedSummary(stopped)
        assertFalse(s.contains("今日流程已处理"));assertTrue(s.contains("STOPPED"))
        val moved=RoutineFinalPolicy.changedSummary(RoutineFinalPolicy.settle(done,false,false))
        assertFalse(moved.contains("今日流程已处理"));assertTrue(moved.contains("BLOCKED"))
    }
}
