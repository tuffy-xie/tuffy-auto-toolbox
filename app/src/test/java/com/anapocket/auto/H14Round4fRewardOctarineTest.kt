package com.anapocket.auto

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

/**
 * H14 R4f, from the 12/02 night run (read-only phone records):
 * - the claimed sheet at 05:59:30 (reward_RTad329520…_ad_not_confirmed_1796158770216.txt) shows 受取日, not 受取期限;
 * - the ad option was tapped at y 2615-2711 on a 1650 px screen while the sheet slid in; at y 1108-1204 the ad started;
 * - Google's OctarineActivity followed an ad twice and nothing returned from it.
 */
class H14Round4fRewardOctarineTest {
    private val today = LocalDate.of(2026, 12, 2)
    private val title = "移動手段問わず5km移動しよう！"
    private val cardJoined = "参加日：2026/11/18"
    // Visible ANA labels of that claimed sheet, in screen order.
    private val sheet = listOf("移動手段を問わないチャレンジ", "全移動手段", "5", "km", title, "チャレンジ達成！報酬を受け取りましょう！",
        "115", "pt", "ブースト4回", "報酬受け取り済み", "受取日：2026/12/2", "参加日時：2026/11/18 07:31", "達成日：2026/11/18", "シェア", "詳細")

    @Test fun realClaimedSheetIsThisCardsReceipt() {
        assertTrue(RewardClaimPolicy.ownedReceiptAfterClaim("報酬受け取り済み", title, sheet, title, cardJoined, today))
        // The old rule (受取期限 must match) is what missed it.
        assertFalse(RewardClaimPolicy.ownedReceipt("報酬受け取り済み", title, "受取日：2026/12/2", title, LocalDate.of(2026, 12, 18)))
    }

    @Test fun otherSheetsAreNoReceipt() {
        val p = RewardClaimPolicy
        assertFalse(p.ownedReceiptAfterClaim("報酬を受け取る", title, sheet, title, cardJoined, today))
        assertFalse(p.ownedReceiptAfterClaim(null, title, sheet, title, cardJoined, today))
        assertFalse(p.ownedReceiptAfterClaim("報酬受け取り済み", "移動手段問わず10km移動しよう！", sheet, title, cardJoined, today))
        // Claimed on another day, or two claim dates on screen.
        assertFalse(p.ownedReceiptAfterClaim("報酬受け取り済み", title, sheet.map { if (it.startsWith("受取日")) "受取日：2026/12/1" else it }, title, cardJoined, today))
        assertFalse(p.ownedReceiptAfterClaim("報酬受け取り済み", title, sheet + "受取日：2026/12/1", title, cardJoined, today))
        // Same title, another participation (the same daily title repeats every day).
        assertFalse(p.ownedReceiptAfterClaim("報酬受け取り済み", title, sheet, title, "参加日：2026/11/19", today))
        assertFalse(p.ownedReceiptAfterClaim("報酬受け取り済み", title, sheet + "参加日時：2026/11/19 08:00", title, cardJoined, today))
        // Only a list card's 参加日 (no sheet 参加日時) proves nothing; an unreadable card 参加日 neither.
        assertFalse(p.ownedReceiptAfterClaim("報酬受け取り済み", title, sheet.filterNot { it.startsWith("参加日時") } + cardJoined, title, cardJoined, today))
        assertFalse(p.ownedReceiptAfterClaim("報酬受け取り済み", title, sheet, title, "", today))
        assertFalse(p.ownedReceiptAfterClaim("報酬受け取り済み", title, sheet.filterNot { it.startsWith("受取日") }, title, cardJoined, today))
    }

    @Test fun dateReadersAcceptFullWidthAndSpaces() {
        assertEquals(today, RewardClaimPolicy.receiptDate("受取日：２０２６/１２/２"))
        assertEquals(today, RewardClaimPolicy.receiptDate("受取日: 2026/12/02"))
        assertNull(RewardClaimPolicy.receiptDate("受取期限：2026/12/2"))
        assertEquals(LocalDate.of(2026, 11, 18), RewardClaimPolicy.joinedDate("参加日時：2026/11/18 07:31"))
        assertEquals(LocalDate.of(2026, 11, 18), RewardClaimPolicy.joinedDate(cardJoined))
        assertNull(RewardClaimPolicy.joinedDate("達成日：2026/11/18"))
    }

    @Test fun optionIsTappedOnlyWhenFullyOnScreen() {
        assertFalse(RewardClaimPolicy.onScreen(80, 2615, 640, 2711, 720, 1650))
        assertTrue(RewardClaimPolicy.onScreen(80, 1108, 640, 1204, 720, 1650))
        assertFalse(RewardClaimPolicy.onScreen(80, 1600, 640, 1696, 720, 1650))
        assertFalse(RewardClaimPolicy.onScreen(80, 1108, 80, 1204, 720, 1650))
        assertFalse(RewardClaimPolicy.onScreen(-10, 1108, 640, 1204, 720, 1650))
    }

    @Test fun offscreenIsNeverCountedAsNoFill() {
        assertEquals(3, RewardClaimPolicy.noFillStreak(3, RewardClaimPolicy.OFFSCREEN, 5))
        assertEquals(4, RewardClaimPolicy.noFillStreak(3, "AD_NO_FILL", 5))
        assertEquals(0, RewardClaimPolicy.noFillStreak(3, "CLAIMED_AD", 5))
    }

    @Test fun googlePageAfterAdGetsOneBoundedBack() {
        val p = GoogleAdPageReturnPolicy()
        assertFalse(p.shouldBack(0, true, false, true))        // ad / store sheet on screen
        assertFalse(p.shouldBack(1_500, false, true, true))    // Google page appears
        assertFalse(p.shouldBack(2_500, false, true, true))    // stood 1 s
        assertTrue(p.shouldBack(3_600, false, true, true))     // stood 2.1 s -> Back
        assertEquals(1, p.backs)
        assertFalse(p.shouldBack(4_000, false, true, true))    // still there: dwell again
        assertTrue(p.shouldBack(6_100, false, true, true))     // second Back
        assertFalse(p.shouldBack(9_000, false, true, true))
        assertFalse(p.shouldBack(60_000, false, true, true))   // never a third
        assertEquals(2, p.backs)
        assertTrue(GoogleAdPageReturnPolicy.page("com.google.android.gms", "com.google.android.gms.octarine.ui.OctarineActivity"))
        assertFalse(GoogleAdPageReturnPolicy.page("com.google.android.gms", "com.google.android.gms.ads.AdActivity"))
        assertFalse(GoogleAdPageReturnPolicy.page("us.ana_pocket.ANAPocket", "com.google.android.gms.octarine.ui.OctarineActivity"))
    }

    @Test fun googlePageWithoutRecentAdOrFlowIsLeftAlone() {
        val noAd = GoogleAdPageReturnPolicy()
        for (t in 0L..60_000L step 1_000L) assertFalse(noAd.shouldBack(t, false, true, true))
        val old = GoogleAdPageReturnPolicy()
        assertFalse(old.shouldBack(0, true, false, true))
        assertFalse(old.shouldBack(25_000, false, true, true))  // ad seen 25 s ago
        assertFalse(old.shouldBack(30_000, false, true, true))
        val dead = GoogleAdPageReturnPolicy()
        assertFalse(dead.shouldBack(0, true, false, true))
        assertFalse(dead.shouldBack(1_000, false, true, false)) // flow no longer live
        assertFalse(dead.shouldBack(5_000, false, true, true))
        val other = GoogleAdPageReturnPolicy()
        assertFalse(other.shouldBack(0, true, false, true))
        assertFalse(other.shouldBack(1_000, false, false, true)) // something else in between
        assertFalse(other.shouldBack(25_000, false, true, true))
    }
}
