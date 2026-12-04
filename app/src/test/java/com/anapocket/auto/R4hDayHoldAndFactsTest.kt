package com.anapocket.auto

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

/** 12/04 review: day-level limited hold (daily digest, home page) and the parsed-facts-only reward diagnostic. */
class R4hDayHoldAndFactsTest {
    private val d = "2026-12-05"
    private fun row(date: String, run: String, limited: String?) = RoutineStore.merged(null, date, run, "ADS", "LIMIT_REACHED", "25", 1).also {
        if (limited != null) it.getJSONObject("steps").put("LIMITED", JSONObject().put("state", limited).put("detail", "x"))
    }
    private fun rows(current: JSONObject?, vararg oldestFirst: JSONObject) =
        LimitedStepReport.rowsNewestFirst(current, JSONArray().apply { oldestFirst.forEach { put(JSONObject(it.toString())) } })

    @Test fun openLimitedStatesHoldTheDaySettledOnesDoNot() {
        assertEquals("限定任务（部分检查）", LimitedStepReport.dayHold(true, rows(row(d, "RT_2", "PARTIAL")), d))
        assertEquals("限定任务", LimitedStepReport.dayHold(true, rows(row(d, "RT_2", "UNCONFIRMED")), d))
        assertEquals("限定任务", LimitedStepReport.dayHold(true, rows(row(d, "RT_2", "RUNNING")), d))      // left by a dead process
        assertEquals("限定任务（时间上限）", LimitedStepReport.dayHold(true, rows(row(d, "RT_2", "LIMIT_REACHED")), d))
        assertNull(LimitedStepReport.dayHold(true, rows(row(d, "RT_2", "DONE")), d))
        assertNull(LimitedStepReport.dayHold(true, rows(row(d, "RT_2", "UNCHANGED")), d))
        assertNull(LimitedStepReport.dayHold(false, rows(row(d, "RT_2", "PARTIAL")), d))               // switch off: no hold
    }
    @Test fun noLimitedRunTodayIsNotStartedNeverEmpty() {
        assertEquals("限定任务（未开始）", LimitedStepReport.dayHold(true, rows(null), d))
        assertEquals("限定任务（未开始）", LimitedStepReport.dayHold(true, rows(row(d, "RT_1", null)), d))   // travel stopped first
        // Yesterday's DONE says nothing about today.
        assertEquals("限定任务（未开始）", LimitedStepReport.dayHold(true, rows(null, row("2026-12-04", "RT_0", "DONE")), d))
    }
    @Test fun aLaterPassThatDidNotCheckDoesNotUndoAnEarlierResult() {
        // Full run checked everything; a later retry pass was not started / a travel-only rescan deferred it.
        assertNull(LimitedStepReport.dayHold(true, rows(row(d, "RT_3", "NOT_STARTED"), row(d, "RT_1", "DONE")), d))
        assertNull(LimitedStepReport.dayHold(true, rows(row(d, "RT_3", "DEFERRED"), row(d, "RT_1", "DONE")), d))
        // An earlier partial stays open until a later run actually finishes the check.
        assertEquals("限定任务（部分检查）", LimitedStepReport.dayHold(true, rows(row(d, "RT_3", "DEFERRED"), row(d, "RT_1", "PARTIAL")), d))
        assertNull(LimitedStepReport.dayHold(true, rows(row(d, "RT_3", "DONE"), row(d, "RT_1", "PARTIAL")), d))
        // A dead run's RUNNING followed by a finished check: the newest check decides.
        assertNull(LimitedStepReport.dayHold(true, rows(row(d, "RT_3", "DONE"), row(d, "RT_1", "RUNNING")), d))
        // Only passes that never checked: still not started.
        assertEquals("限定任务（未开始）", LimitedStepReport.dayHold(true, rows(row(d, "RT_3", "NOT_STARTED")), d))
    }

    // Synthetic copy of the 12/04 06:17 sheet: the badge header, this card, 受取日 today, 参加日時 and a long description.
    private val title = "徒歩で3km移動しよう！"
    private val sheet = listOf("🏅デイリーチャレンジ（バッジ対象）", "徒歩", "3", "km", title, "チャレンジ達成！報酬を受け取りましょう！", "350", "pt",
        "ブースト5回", "報酬受け取り済み", "受取日：2026/12/4", "参加日時：2026/12/2 00:28", "達成日：2026/12/2", "シェア", "詳細",
        "今日1日で、徒歩で3km移動したら最大350ポイントをゲット！参加日時：2026/12/9 も含む長い説明文")
    private fun noScreenText(s: String) = s.none { it in '぀'..'ヿ' || it in '一'..'鿿' || it in '＀'..'￯' || it.code > 0xFFFF || Character.isSurrogate(it) }

    @Test fun diagnosticCarriesParsedFactsOnlyNoScreenText() {
        val wrongNode = RewardClaimPolicy.notOwnedFacts("🏅デイリーチャレンジ（バッジ対象）", 2, sheet, title, "参加日：2026/12/2", LocalDate.parse("2026-12-04"))
        assertTrue(wrongNode, noScreenText(wrongNode))
        assertFalse(wrongNode.contains(title)); assertFalse(wrongNode.contains("受取日")); assertFalse(wrongNode.contains("参加"))
        assertTrue(wrongNode, wrongNode.contains("nameMatch=false") && wrongNode.contains("names=2") && wrongNode.contains("receiptToday=true"))
        assertTrue(wrongNode, wrongNode.contains("receipts=2026-12-04") && wrongNode.contains("cardJoined=2026-12-02") && wrongNode.contains("sheetJoined=2026-12-02 "))
        assertTrue(wrongNode, wrongNode.contains("joinedMatch=true"))
        val right = RewardClaimPolicy.notOwnedFacts(title, 1, sheet, title, "参加日：2026/12/2", LocalDate.parse("2026-12-04"))
        assertTrue(right.contains("nameMatch=true")); assertTrue(noScreenText(right))
    }
    @Test fun sheetJoinedTimeNoLongerShiftsASingleDigitDay() {
        // The 12/04 06:17 sheet: joined 12/2 00:28 was read as 12/20, so the card's own claim was never recognised.
        assertEquals(LocalDate.parse("2026-12-02"), RewardClaimPolicy.joinedDate("参加日時：2026/12/2 00:28"))
        assertEquals(LocalDate.parse("2026-11-28"), RewardClaimPolicy.joinedDate("参加日時：2026/11/28 07:31"))
        assertEquals(LocalDate.parse("2026-12-09"), RewardClaimPolicy.joinedDate("参加日時：2026/12/9 23:59"))
        assertEquals(LocalDate.parse("2026-12-02"), RewardClaimPolicy.joinedDate("参加日：2026/12/2"))
        assertEquals(LocalDate.parse("2026-11-18"), RewardClaimPolicy.joinedDate("参加日：2026/11/18"))
        assertNull(RewardClaimPolicy.joinedDate("参加日：2026/12/2a3"))                                     // anything but a time or the end: unreadable
        assertNull(RewardClaimPolicy.joinedDate("参加日：2026/12/234"))                                     // three digits: unreadable, not 12/23
        // Codex same-version review: a single-digit hour must not move the 20th to the 2nd.
        assertEquals(LocalDate.parse("2026-12-20"), RewardClaimPolicy.joinedDate("参加日時：2026/12/20 3:20"))
        assertEquals(LocalDate.parse("2026-12-02"), RewardClaimPolicy.joinedDate("参加日時：2026/12/2 3:20"))
        assertEquals(LocalDate.parse("2026-12-20"), RewardClaimPolicy.joinedDate("参加日時：2026/12/20 03:20"))
        assertEquals(LocalDate.parse("2026-12-02"), RewardClaimPolicy.joinedDate("参加日時：２０２６/１２/２　００:２８"))  // full-width digits and space
        assertEquals(LocalDate.parse("2026-12-02"), RewardClaimPolicy.joinedDate("参加日時 ： 2026/12/2  00:28"))
        // Date run straight into the time: ambiguous, so unreadable (never owned) rather than guessed.
        assertNull(RewardClaimPolicy.joinedDate("参加日時：2026/12/203:20"))
        assertNull(RewardClaimPolicy.joinedDate("参加日時：2026/12/200:28"))
        assertNull(RewardClaimPolicy.joinedDate("参加日時：2026/12/23:20"))      // round 2: 12/2 3:20 squeezed is not the 23rd
        assertNull(RewardClaimPolicy.joinedDate("参加日時：2026/12/2 3:205"))
        assertNull(RewardClaimPolicy.joinedDate("参加日時：2026/12/2 済"))
        // Round 3: trailing text after the time is unreadable, and one unreadable 参加日時 label stops the sheet proving anything.
        assertNull(RewardClaimPolicy.joinedDate("参加日時：2026/12/2 3:20 済"))
        assertNull(RewardClaimPolicy.joinedDate("参加日時：2026/12/2 00:28x"))
        val mixed = sheet + "参加日時：2026/12/23:20"
        assertFalse(RewardClaimPolicy.ownedReceiptAfterClaim("報酬受け取り済み", title, mixed, title, "参加日：2026/12/2", LocalDate.parse("2026-12-04")))
        val tail = sheet.map { if (it.startsWith("参加日時")) "参加日時：2026/12/2 3:20 済" else it }
        assertFalse(RewardClaimPolicy.ownedReceiptAfterClaim("報酬受け取り済み", title, tail, title, "参加日：2026/12/2", LocalDate.parse("2026-12-04")))
        val mixedFacts = RewardClaimPolicy.notOwnedFacts(title, 1, mixed, title, "参加日：2026/12/2", LocalDate.parse("2026-12-04"))
        assertTrue(mixedFacts, mixedFacts.contains("sheetJoinedUnread=1") && mixedFacts.contains("joinedMatch=false"))
        val sheet23 = sheet.map { if (it.startsWith("参加日時")) "参加日時：2026/12/23:20" else it }
        assertFalse(RewardClaimPolicy.ownedReceiptAfterClaim("報酬受け取り済み", title, sheet23, title, "参加日：2026/12/23", LocalDate.parse("2026-12-04")))
        assertFalse(RewardClaimPolicy.ownedReceiptAfterClaim("報酬受け取り済み", title, sheet23, title, "参加日：2026/12/2", LocalDate.parse("2026-12-04")))
        // A 20th-joined sheet never proves a 2nd-joined card, and the reverse.
        val sheet20 = sheet.map { if (it.startsWith("参加日時")) "参加日時：2026/12/20 3:20" else it }
        assertFalse(RewardClaimPolicy.ownedReceiptAfterClaim("報酬受け取り済み", title, sheet20, title, "参加日：2026/12/2", LocalDate.parse("2026-12-04")))
        assertTrue(RewardClaimPolicy.ownedReceiptAfterClaim("報酬受け取り済み", title, sheet20, title, "参加日：2026/12/20", LocalDate.parse("2026-12-04")))
        // The same sheet now proves its own card; another card's name or another 参加日 still does not.
        assertTrue(RewardClaimPolicy.ownedReceiptAfterClaim("報酬受け取り済み", title, sheet, title, "参加日：2026/12/2", LocalDate.parse("2026-12-04")))
        assertFalse(RewardClaimPolicy.ownedReceiptAfterClaim("報酬受け取り済み", "徒歩で1km移動しよう！", sheet, title, "参加日：2026/12/2", LocalDate.parse("2026-12-04")))
        assertFalse(RewardClaimPolicy.ownedReceiptAfterClaim("報酬受け取り済み", title, sheet, title, "参加日：2026/12/3", LocalDate.parse("2026-12-04")))
        assertFalse(RewardClaimPolicy.ownedReceiptAfterClaim("報酬受け取り済み", title, sheet, title, "参加日：2026/12/2", LocalDate.parse("2026-12-05")))
    }

    @Test fun diagnosticNeverThrowsOnUnreadableInput() {
        val s = RewardClaimPolicy.notOwnedFacts(null, 0, emptyList(), "", "", LocalDate.parse("2026-12-04"))
        assertTrue(s, s.contains("nameMatch=false") && s.contains("nameLen=-1") && s.contains("cardJoined=unread") && s.contains("joinedMatch=false"))
        val odd = RewardClaimPolicy.notOwnedFacts("x", 3, listOf("受取日：2026/13/40", "参加日時：abc", ""), "y", "参加日：2026/2/30", LocalDate.parse("2026-12-04"))
        assertTrue(odd, odd.contains("receipts= ") && odd.contains("cardJoined=unread") && noScreenText(odd))
        // Codex same-version review: the diagnostic's own reads never escape (status read or facts throwing).
        assertNull(RewardClaimPolicy.notOwnedLine({ throw IllegalStateException("node recycled") }, { "x" }))
        assertNull(RewardClaimPolicy.notOwnedLine({ false }, { throw AssertionError() }))
        assertEquals("claimed_status_not_owned_by_card recorded=false facts_unreadable=IllegalStateException",
            RewardClaimPolicy.notOwnedLine({ true }, { throw IllegalStateException() }))
        assertEquals("claimed_status_not_owned_by_card recorded=false nameMatch=true", RewardClaimPolicy.notOwnedLine({ true }, { "nameMatch=true" }))
        // The diagnostic never decides ownership: the owned check itself still says not owned for the wrong node.
        assertFalse(RewardClaimPolicy.ownedReceiptAfterClaim("報酬受け取り済み", "🏅デイリーチャレンジ（バッジ対象）", sheet, title, "参加日：2026/12/2", LocalDate.parse("2026-12-04")))
    }
}
