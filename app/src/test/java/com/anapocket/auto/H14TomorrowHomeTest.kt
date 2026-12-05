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
        assertEquals("未开启", TomorrowHome.value(AnaMode.TODAY, TomorrowHome.Counts(0, 0, 0)))
        assertEquals("尚未预约", TomorrowHome.value(AnaMode.BOTH, TomorrowHome.Counts(0, 0, 0)))
        assertEquals("已约 3 · 5/5 3", TomorrowHome.value(AnaMode.BOTH, TomorrowHome.Counts(3, 3, 0)))
        // Rows already written stay visible after the mode is switched off.
        assertEquals("已约 3 · 5/5 2 · 未结 1", TomorrowHome.value(AnaMode.TODAY, TomorrowHome.Counts(3, 2, 1)))
    }
    @Test fun slotsAndNextFollowTheWindowPolicy() {
        assertEquals("19:00 / 22:30（23:30 截止）", TomorrowHome.slots(19, 0))
        assertEquals("22:30（23:30 截止）", TomorrowHome.slots(22, 30))
        assertEquals("今晚 19:00", TomorrowHome.next(17 * 60, 19, 0))
        assertEquals("今晚 22:30", TomorrowHome.next(20 * 60, 19, 0))
        assertEquals("明晚 19:00", TomorrowHome.next(23 * 60, 19, 0))
    }
    @Test fun detailShowsThePlanAndTheLastPass() {
        val on = TomorrowHome.detail(AnaMode.BOTH, 20 * 60, 19, 0, "明日(2026-12-06)预约+Boost5：新约 2", null)
        assertTrue(on, on.startsWith("下次计划：今晚 22:30") && on.endsWith("今晚：明日(2026-12-06)预约+Boost5：新约 2"))
        assertTrue(TomorrowHome.detail(AnaMode.BOTH, 60, 19, 0, null, "X").endsWith("昨晚：X"))
        assertTrue(TomorrowHome.detail(AnaMode.TODAY, 60, 19, 0, null, null).startsWith("未开启"))
        assertTrue(TomorrowHome.detail(AnaMode.TODAY, 60, 19, 0, null, null).endsWith("暂无预约记录"))
    }
    @Test fun recordNamesRunDayAndTargetDay() {
        assertEquals("12/05 晚 → 目标 12/06\nL", TomorrowHome.record(listOf(Triple("2026-12-05", "2026-12-06", "L"), Triple("2026-12-04", null, null))))
        assertEquals("暂无明日预约记录", TomorrowHome.record(listOf(Triple("2026-12-05", null, null))))
    }
}
