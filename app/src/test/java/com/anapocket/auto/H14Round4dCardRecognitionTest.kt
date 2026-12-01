package com.anapocket.auto

import org.junit.Assert.*
import org.junit.Test

/**
 * H14 R4d: card recognition against the 60 distinct distance-like titles Tuffy itself recorded on the four category pages
 * (on-phone ui_category_* snapshots, read-only). Expected values are the 45025d3 results; only the "㎞" title may change.
 */
class H14Round4dCardRecognitionTest {
    private val oisix = "徒歩2㎞で達成！Oisixの「おせち」をお得にGETしよう！"
    private fun real() = javaClass.getResourceAsStream("/h14r4d/real_titles_before_45025d3.tsv")!!.bufferedReader(Charsets.UTF_8)
        .readLines().filter { it.isNotBlank() }.map { it.substringBefore('\t') to it.substringAfter('\t') }
    private fun show(c: ChallengeCard?) = if (c == null) "NULL" else c.cat.name + " " + c.meters

    @Test fun onlyTheSquareKmTitleChangesAcrossAllRealTitles() {
        val rows = real();assertEquals(60, rows.size)
        val changed = rows.filter { (before, title) -> show(Cards.fromTitle(title)) != before }.map { it.second }
        assertEquals(listOf(oisix), changed)
        assertEquals("WALK 2000", show(Cards.fromTitle(oisix)))
    }

    @Test fun sponsoredCardIsItsOwnTaskAndDedupedOnlyAgainstItself() {
        val daily = Cards.fromTitle("徒歩で2km移動しよう！")!!;val sponsored = Cards.fromTitle(oisix)!!
        assertNotEquals(daily.key, sponsored.key)
        val lazyRepeats = listOf(sponsored, daily, Cards.fromTitle(oisix)!!, Cards.fromTitle("徒歩で2km移動しよう！")!!)
        assertEquals(listOf(sponsored.key, daily.key), Cards.dedupe(lazyRepeats).map { it.key })
        assertEquals(2, Cards.select(lazyRepeats.distinctBy { it.key }, Cat.WALK, 5000).matched.size)
    }

    @Test fun exclusionsAndUnitsStayAsBefore() {
        assertNull(Cards.fromTitle("徒歩や自転車で合計2kmのエコ移動をしよう！"))
        assertNull(Cards.fromTitle("【毎週月曜日更新】移動手段問わず1週間で500km移動しよう！"))
        assertNull(Cards.fromTitle("ONEコラボ記念！1週間で徒歩7km移動しよう！"))
        assertEquals(2000, Dist.parse("徒歩2㎞")!!.meters)
        assertEquals(500, Dist.parse("徒歩500㍍")!!.meters)
        assertEquals(3000, Dist.parse("自転車3㌔")!!.meters)
    }

    @Test fun everySkippedDistanceCardGetsAReason() {
        val d = "2026-12-01"
        assertEquals("not_same_day_deadline", SkippedCardPolicy.reason(oisix, "2026/12/25まで", d))
        assertNull(SkippedCardPolicy.reason(oisix, "2026/12/1まで", d))
        assertNull(SkippedCardPolicy.reason("徒歩で2km移動しよう！", "2026/12/1まで", d))
        assertEquals("not_same_day_deadline", SkippedCardPolicy.reason("徒歩で2km移動しよう！", "2026/12/2まで", d))
        assertEquals("deadline_unreadable", SkippedCardPolicy.reason("徒歩で2km移動しよう！", null, d))
        assertEquals("weekly", SkippedCardPolicy.reason("【毎週月曜日更新】移動手段問わず1週間で500km移動しよう！", "2026/12/7まで", d))
        assertEquals("weekly", SkippedCardPolicy.reason("ONEコラボ記念！1週間で徒歩7km移動しよう！", "2026/12/7まで", d))
        assertEquals("compound", SkippedCardPolicy.reason("徒歩や自転車で合計2kmのエコ移動をしよう！", "2026/12/1まで", d))
        assertEquals("needs_survey_or_live", SkippedCardPolicy.reason("【徒歩1km移動】＋【アンケート合計1,000pt】のW達成で＋1,500pt！", "2026/12/1まで", d))
        assertEquals("needs_survey_or_live", SkippedCardPolicy.reason("【LIVE配信前に1km🚶で最大400pt】＋アンケート回答で3,000pt🎁", "2026/12/1まで", d))
        // Not distance cards: nothing to record.
        assertNull(SkippedCardPolicy.reason("通勤・通学の車移動を減らして徒歩や自転車移動を増やしてみよう！", null, d))
        assertNull(SkippedCardPolicy.reason("🚩短距離移動チャレンジ", null, d))
    }

    @Test fun everyRealTitleIsEitherTakenOrHasARecordedReason() {
        // With today's deadline every real title is taken (recognized) or skipped with a reason, except non-distance text.
        for ((_, title) in real()) {
            val taken = Cards.fromTitle(title) != null
            val reason = SkippedCardPolicy.reason(title, "2026/12/1まで", "2026-12-01")
            assertTrue(title, taken || reason != null || Dist.parse(title) == null)
            assertFalse(title, taken && reason != null)
        }
    }
}
