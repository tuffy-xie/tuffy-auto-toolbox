package com.anapocket.auto

import org.junit.Assert.*
import org.junit.Test

/** Codex review of B12 (ca6bf7a), local synthetic states only. */
class StateIntegrityRound12Test {
    /** Codex B12: a higher 「今日」 option next to the 「明日」 control (menu open, stale tree) is never taken as done. */
    @Test fun twoDateNodesInTheControlBandAreUnread(){
        assertEquals(TomorrowBackPolicy.UNREAD,TomorrowBackPolicy.of(listOf("今日","明日")))
        assertEquals(TomorrowBackPolicy.UNREAD,TomorrowBackPolicy.of(listOf("明日","今日")))
        assertEquals(TomorrowBackPolicy.UNREAD,TomorrowBackPolicy.of(listOf("今日","今日")))
        assertEquals(TomorrowBackPolicy.DONE,TomorrowBackPolicy.of(listOf("今日")))
    }

    /** Codex B12: an older run that wakes up later never writes over the day's latest pass; an unmarked day is never written. */
    @Test fun onlyTheRunThatMarkedTheDayWritesIt(){
        assertTrue(TomorrowLogPolicy.mayWrite("TMnew","TMnew"))
        assertFalse(TomorrowLogPolicy.mayWrite("TMnew","TMold"))
        assertFalse(TomorrowLogPolicy.mayWrite(null,"TMnew"))
        assertFalse(TomorrowLogPolicy.mayWrite("","TMnew"))
    }

    /** Codex B13: the start placeholder keeps the earlier pass's text (never its completion), without nesting. */
    @Test fun thePlaceholderKeepsTheEarlierText(){
        val b=TomorrowLogPolicy.BEGIN
        assertEquals(b,TomorrowLogPolicy.beginLine(null))
        assertEquals(b,TomorrowLogPolicy.beginLine(""))
        val first=TomorrowLogPolicy.beginLine("新约 2 · 已有 3 · 完成")
        assertEquals("$b；上一轮：新约 2 · 已有 3 · 完成",first)
        assertEquals(first,TomorrowLogPolicy.beginLine(first))  // an interrupted placeholder passes the same text on
        assertEquals(b,TomorrowLogPolicy.beginLine(b))
    }
}
