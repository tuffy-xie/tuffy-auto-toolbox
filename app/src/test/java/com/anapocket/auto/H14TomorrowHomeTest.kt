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
        assertEquals("—", TomorrowHome.shortDay("2026-99-99"))
        assertEquals("—", TomorrowHome.shortDay("2026-02-30"))
        assertFalse(TomorrowHome.validDay("2026-13-01")); assertTrue(TomorrowHome.validDay("2026-12-31"))
    }
    @Test fun passKeepsThreeStates() {
        assertEquals(TomorrowHome.Pass.NONE, TomorrowHome.pass(null))
        assertEquals(TomorrowHome.Pass(false, "L", "2026-12-06"), TomorrowHome.pass("""{"line":"L","target":"2026-12-06"}"""))
        assertEquals(TomorrowHome.Pass(false, "L", null), TomorrowHome.pass("""{"line":"L"}"""))
        assertEquals(TomorrowHome.Pass.FAILED, TomorrowHome.pass("not json"))
        assertEquals(TomorrowHome.Pass.FAILED, TomorrowHome.pass("""{"target":"2026-12-06"}"""))
        // The line must be a non-blank string, never a coerced number/boolean.
        assertEquals(TomorrowHome.Pass.FAILED, TomorrowHome.pass("""{"line":5}"""))
        assertEquals(TomorrowHome.Pass.FAILED, TomorrowHome.pass("""{"line":true}"""))
        assertEquals(TomorrowHome.Pass.FAILED, TomorrowHome.pass("""{"line":" "}"""))
        assertEquals(TomorrowHome.Pass(false, "L", null), TomorrowHome.pass("""{"line":"L","target":7}"""))
    }
    @Test fun prefsXmlSnapshotIsParsedWithoutSharedPreferences() {
        val xml = "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n" +
            "    <string name=\"2026-12-05\">{&quot;line&quot;:&quot;明日预约 &lt;2&gt;&quot;,&quot;target&quot;:&quot;2026-12-06&quot;}</string>\n" +
            "    <int name=\"2026-12-04\" value=\"3\" />\n    <null name=\"2026-12-03\" />\n</map>\n"
        val snap = TomorrowHome.parsePrefsXml(xml)!!
        assertEquals(TomorrowHome.Pass(false, "明日预约 <2>", "2026-12-06"), TomorrowHome.passOf(snap, "2026-12-05"))
        // A value of another type is a read failure, an absent day is 「none」.
        assertEquals(TomorrowHome.Pass.FAILED, TomorrowHome.passOf(snap, "2026-12-04"))
        assertEquals(TomorrowHome.Pass.FAILED, TomorrowHome.passOf(snap, "2026-12-03"))
        assertEquals(TomorrowHome.Pass.NONE, TomorrowHome.passOf(snap, "2026-12-02"))
        // Unreadable snapshot or unknown day: failure, never 「none」.
        assertEquals(TomorrowHome.Pass.FAILED, TomorrowHome.passOf(null, "2026-12-05"))
        assertEquals(TomorrowHome.Pass.FAILED, TomorrowHome.passOf(snap, null))
        assertEquals(TomorrowHome.Pass.NONE, TomorrowHome.passOf(emptyMap(), "2026-12-05"))
        assertNull(TomorrowHome.parsePrefsXml("<map><string name=\"a\">x</str"))
        assertNull(TomorrowHome.parsePrefsXml("<other/>"))
        assertNull(TomorrowHome.parsePrefsXml(""))
    }
    @Test fun slotsAndNextFollowTheWindowPolicy() {
        assertEquals("19:00 / 22:30（23:30 截止）", TomorrowHome.slots(19, 0))
        assertEquals("22:30（23:30 截止）", TomorrowHome.slots(22, 30))
        assertEquals("今晚 19:00", TomorrowHome.next(17 * 60, 19, 0))
        assertEquals("今晚 22:30", TomorrowHome.next(20 * 60, 19, 0))
        assertEquals("明晚 19:00", TomorrowHome.next(23 * 60, 19, 0))
    }
    @Test fun detailShowsThePlanAndTheLastPass() {
        val none = TomorrowHome.Pass.NONE; val failed = TomorrowHome.Pass.FAILED
        fun p(l: String) = TomorrowHome.Pass(false, l, null)
        val on = TomorrowHome.detail(AnaMode.BOTH, true, 20 * 60, 19, 0, p("明日(2026-12-06)预约+Boost5：新约 2"), none)
        assertTrue(on, on.startsWith("下次计划：今晚 22:30") && on.endsWith("今晚：明日(2026-12-06)预约+Boost5：新约 2"))
        assertTrue(TomorrowHome.detail(AnaMode.BOTH, true, 60, 19, 0, none, p("X")).endsWith("昨晚：X"))
        assertTrue(TomorrowHome.detail(AnaMode.TODAY, true, 60, 19, 0, none, none).startsWith("未开启：在「ANA 任务」"))
        assertTrue(TomorrowHome.detail(AnaMode.TODAY, true, 60, 19, 0, none, none).endsWith("暂无预约记录"))
        // Master switch off: never claim a next plan.
        val off = TomorrowHome.detail(AnaMode.BOTH, false, 20 * 60, 19, 0, none, none)
        assertTrue(off, off.startsWith("自动预约已关闭") && !off.contains("下次计划"))
        // Both off: both conditions are named.
        val both = TomorrowHome.detail(AnaMode.TODAY, false, 60, 19, 0, none, none)
        assertTrue(both, both.contains("每日自动运行") && both.contains("今日+明日") && !both.contains("下次计划"))
        // A read failure is never shown as 「none」 and never falls back past today's failure.
        assertTrue(TomorrowHome.detail(AnaMode.BOTH, true, 60, 19, 0, failed, p("X")).endsWith("今晚记录读取失败"))
        assertTrue(TomorrowHome.detail(AnaMode.BOTH, true, 60, 19, 0, none, failed).endsWith("昨晚记录读取失败"))
    }
    @Test fun recordNamesRunDayAndTargetDay() {
        val none = TomorrowHome.Pass.NONE
        assertEquals("12/05 晚 → 目标 12/06\nL", TomorrowHome.record(listOf("2026-12-05" to TomorrowHome.Pass(false, "L", "2026-12-06"), "2026-12-04" to none)))
        assertEquals("暂无明日预约记录", TomorrowHome.record(listOf("2026-12-05" to none, null to none)))
        // A malformed stored target is shown as 「—」, never thrown; a failed read is shown as such.
        assertEquals("12/05 晚 → 目标 —\nL", TomorrowHome.record(listOf("2026-12-05" to TomorrowHome.Pass(false, "L", "x"))))
        assertEquals("12/05 晚\n记录读取失败", TomorrowHome.record(listOf("2026-12-05" to TomorrowHome.Pass.FAILED)))
        assertEquals("—", TomorrowHome.shortDay(null))
        assertEquals("— 晚\n记录读取失败", TomorrowHome.record(listOf(null to TomorrowHome.Pass.FAILED)))
    }
}
