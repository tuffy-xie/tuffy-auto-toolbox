package com.anapocket.auto

import org.junit.Assert.*
import org.junit.Test

/** H14 R5b UI: the home 「明日预约」 card and records section (display only; never the business ledger). */
class H14TomorrowHomeTest {
    private val target = "2026-12-06"
    private fun done(t: String? = target, complete: Boolean = true) = TomorrowHome.Pass(false, "L", t, complete)

    @Test fun valueComesFromTonightsPassForTheTargetOnly() {
        val none = TomorrowHome.Pass.NONE
        assertEquals("未开启", TomorrowHome.value(AnaMode.TODAY, true, target, none))
        assertEquals("今晚尚未运行", TomorrowHome.value(AnaMode.BOTH, true, target, none))
        assertEquals("自动预约已关闭", TomorrowHome.value(AnaMode.BOTH, false, target, none))
        assertEquals("今晚已完成", TomorrowHome.value(AnaMode.BOTH, true, target, done()))
        assertEquals("今晚未全部完成", TomorrowHome.value(AnaMode.BOTH, true, target, done(complete = false)))
        // H14 X2: the mode is named first; tonight's result stays visible behind it after the mode is turned off.
        assertEquals("未开启 · 今晚已完成", TomorrowHome.value(AnaMode.TODAY, false, target, done()))
        assertEquals("未开启 · 今晚未全部完成", TomorrowHome.value(AnaMode.TODAY, true, target, done(complete = false)))
        assertEquals("未开启", TomorrowHome.value(AnaMode.TODAY, true, target, done("2026-12-05")))
        assertEquals("今晚已完成", TomorrowHome.value(AnaMode.BOTH, false, target, done()))
        // A pass for another target day, or an unknown target, is not this target's result.
        assertEquals("今晚尚未运行", TomorrowHome.value(AnaMode.BOTH, true, target, done("2026-12-05")))
        assertEquals("今晚尚未运行", TomorrowHome.value(AnaMode.BOTH, true, null, done()))
        // An unreadable log is shown as unknown, never as 「not run」.
        assertEquals("—", TomorrowHome.value(AnaMode.BOTH, true, target, TomorrowHome.Pass.FAILED))
        assertEquals("—", TomorrowHome.value(AnaMode.TOMORROW, false, target, TomorrowHome.Pass.FAILED))
        assertEquals("未开启", TomorrowHome.value(AnaMode.TODAY, false, target, TomorrowHome.Pass.FAILED))
    }
    @Test fun passReadsTheCompleteFlagStrictly() {
        assertTrue(TomorrowHome.pass("""{"line":"L","target":"2026-12-06","complete":true}""").complete)
        assertFalse(TomorrowHome.pass("""{"line":"L","target":"2026-12-06","complete":false}""").complete)
        assertFalse(TomorrowHome.pass("""{"line":"L","target":"2026-12-06","complete":"true"}""").complete)
        assertFalse(TomorrowHome.pass("""{"line":"L","target":"2026-12-06"}""").complete)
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
        // A document type declaration (entities / external resources) is refused before parsing.
        assertNull(TomorrowHome.parsePrefsXml("<?xml version='1.0'?><!DOCTYPE map [<!ENTITY e \"x\">]><map><string name=\"a\">&e;</string></map>"))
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
