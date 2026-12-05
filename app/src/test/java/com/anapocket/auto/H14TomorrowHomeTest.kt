package com.anapocket.auto

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** H14 R5b UI: the home 「明日预约」 card and records section (display only). */
class H14TomorrowHomeTest {
    private val target = "2026-12-06"
    private fun row(state: String, boost: Int, joined: Boolean, source: String? = ReserveDay.SOURCE, date: String = target) =
        JSONObject().put("date", date).put("state", state).put("boost", boost).put("joined", joined)
            .apply { if (source != null) put("reserveSource", source) }

    @Test fun countsOnlyTheEveningPassesRowsForTheTarget() {
        val rows = listOf(row("BOOST_MAX_CONFIRMED", 5, true), row("BOOST_MAX_CONFIRMED", 5, true), row("JOINED", 3, true),
            row("UNCONFIRMED", 0, false), row("BOOST_MAX_CONFIRMED", 5, true, source = null), row("BOOST_MAX_CONFIRMED", 5, true, date = "2026-12-05"))
        assertEquals(TomorrowHome.Counts(3, 2, 2), TomorrowHome.counts(rows, target))
        assertEquals(TomorrowHome.Counts(0, 0, 0), TomorrowHome.counts(emptyList(), target))
    }
    @Test fun valueTellsOffNothingYetAndProgress() {
        assertEquals("未开启", TomorrowHome.value(AnaMode.TODAY, true, TomorrowHome.Counts(0, 0, 0)))
        assertEquals("暂无本机预约记录", TomorrowHome.value(AnaMode.BOTH, true, TomorrowHome.Counts(0, 0, 0)))
        assertEquals("自动预约已关闭", TomorrowHome.value(AnaMode.BOTH, false, TomorrowHome.Counts(0, 0, 0)))
        assertEquals("已约 3 · 5/5 3", TomorrowHome.value(AnaMode.BOTH, true, TomorrowHome.Counts(3, 3, 0)))
        // Rows already written stay visible after the mode or the master switch is turned off.
        assertEquals("已约 3 · 5/5 2 · 未结 1", TomorrowHome.value(AnaMode.TODAY, true, TomorrowHome.Counts(3, 2, 1)))
        assertEquals("已约 1 · 5/5 1", TomorrowHome.value(AnaMode.BOTH, false, TomorrowHome.Counts(1, 1, 0)))
        // An unreadable block is shown as unknown, never as zero.
        assertEquals("—", TomorrowHome.value(AnaMode.BOTH, true, null))
        assertEquals("—", TomorrowHome.value(AnaMode.TODAY, false, null))
    }
    @Test fun shortDayNeverThrows() {
        assertEquals("12/06", TomorrowHome.shortDay("2026-12-06"))
        assertEquals("—", TomorrowHome.shortDay("x"))
        assertEquals("—", TomorrowHome.shortDay(""))
        assertEquals("—", TomorrowHome.shortDay(null))
        assertEquals("—", TomorrowHome.shortDay("2026-12-6"))
    }
    @Test fun slotsAndNextFollowTheWindowPolicy() {
        assertEquals("19:00 / 22:30（23:30 截止）", TomorrowHome.slots(19, 0))
        assertEquals("22:30（23:30 截止）", TomorrowHome.slots(22, 30))
        assertEquals("今晚 19:00", TomorrowHome.next(17 * 60, 19, 0))
        assertEquals("今晚 22:30", TomorrowHome.next(20 * 60, 19, 0))
        assertEquals("明晚 19:00", TomorrowHome.next(23 * 60, 19, 0))
    }
    @Test fun detailShowsThePlanAndTheLastPass() {
        val on = TomorrowHome.detail(AnaMode.BOTH, true, 20 * 60, 19, 0, "明日(2026-12-06)预约+Boost5：新约 2", null)
        assertTrue(on, on.startsWith("下次计划：今晚 22:30") && on.endsWith("今晚：明日(2026-12-06)预约+Boost5：新约 2"))
        assertTrue(TomorrowHome.detail(AnaMode.BOTH, true, 60, 19, 0, null, "X").endsWith("昨晚：X"))
        assertTrue(TomorrowHome.detail(AnaMode.TODAY, true, 60, 19, 0, null, null).startsWith("未开启"))
        assertTrue(TomorrowHome.detail(AnaMode.TODAY, true, 60, 19, 0, null, null).endsWith("暂无预约记录"))
        // Master switch off: never claim a next plan.
        val off = TomorrowHome.detail(AnaMode.BOTH, false, 20 * 60, 19, 0, null, null)
        assertTrue(off, off.startsWith("自动预约已关闭") && !off.contains("下次计划"))
        // Mode off wins over the master switch in the wording (the mode is what the user would change first).
        assertTrue(TomorrowHome.detail(AnaMode.TODAY, false, 60, 19, 0, null, null).startsWith("未开启"))
    }
    @Test fun recordNamesRunDayAndTargetDay() {
        assertEquals("12/05 晚 → 目标 12/06\nL", TomorrowHome.record(listOf(Triple("2026-12-05", "2026-12-06", "L"), Triple("2026-12-04", null, null))))
        assertEquals("暂无明日预约记录", TomorrowHome.record(listOf(Triple("2026-12-05", null, null))))
        // A malformed stored target is shown as 「—」, never thrown.
        assertEquals("12/05 晚 → 目标 —\nL", TomorrowHome.record(listOf(Triple("2026-12-05", "x", "L"))))
    }
}
