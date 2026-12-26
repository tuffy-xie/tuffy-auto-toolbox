package com.anapocket.auto

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** 12/26 12:27 BIKE 2km: reservation receipt on ANA's panel, not in the ledger; both noon passes stopped there. */
class ReservedReceiptPolicyTest {
    private val run = "2026-12-26"; private val target = "2026-12-27"
    private val labels = listOf("参加予約ができました！", "1回目のブーストをしますか？", "現在のチャレンジ達成後の報酬：", "50pt", "1回", "+50", "pt",
        "2回", "+50", "pt", "3回", "+50", "pt", "4回", "+50", "pt", "5回", "+100", "pt", "動画を見て報酬をブースト", "ブーストしない")
    private val shown = OfficialChallengeIdentity(77L, 900L, 0)
    private fun row(key: String = "BIKE|2km", mission: Long = 77L) = JSONObject().put("key", key).put("date", target).put("joined", false).put("boost", 0)
        .put("state", "AD_OPENING").put("reserveSource", ReserveDay.SOURCE).put("reserveRunDay", run).put("ads", JSONArray().put(
            JSONObject().put("runId", "CH1").put("index", 1).put("startedAt", 2_000L).put("initialJoin", true).put("confirmed", false)
                .put("dispatchPhase", "DISPATCHED").put("adDepartureObserved", true).put("expectedJoinReward", 50)
                .put("initialBoostSteps", JSONArray(listOf(50, 50, 50, 50, 100)))
                .put("officialBinding", OfficialChallengeBinding.reserve(OfficialChallengeIdentity(mission, null, null), target, key, "CH1", 1, 2_000L, "TM1", 0, null, true, 1_000L))))
    private fun ad(r: JSONObject) = r.getJSONArray("ads").getJSONObject(0)
    private fun owner(rows: List<JSONObject>, today: List<JSONObject> = emptyList(), id: OfficialChallengeIdentity = shown, l: List<String> = labels) =
        ReservedReceiptPolicy.owner(rows, today, run, id, l)?.optString("key")

    @Test fun theOpenReceiptIsRecordedAndTheFirstBoostCanFollow() {
        val r = row(); val before = JSONObject(ad(r).toString())
        assertEquals("BIKE|2km", owner(listOf(r, row("BIKE|3km", 78L))))
        assertTrue(ReservedReceiptPolicy.confirm(r, shown, 9_000L))
        assertTrue(OfficialChallengeBinding.unchanged(before, ad(r)))
        assertNotNull(JoinedChallengeResumePolicy.confirmedOffer(r, ad(r)))
        assertTrue(OfficialChallengeBinding.participation(r, ad(r))!!.sameParticipation(shown))
        assertTrue(JoinedChallengeResumePolicy.matches(true, 1, 1, 0, 50, listOf(50, 50, 50, 50, 100), labels))
        assertFalse("once only", ReservedReceiptPolicy.confirm(r, shown, 9_001L)); assertNull(owner(listOf(r)))
    }
    @Test fun anythingElseOnScreenIsNotThisReceipt() {
        assertNull("other mission", owner(listOf(row(mission = 78L))))
        assertNull("no participation", owner(listOf(row()), id = OfficialChallengeIdentity(77L, null, 0)))
        assertNull("already boosted", owner(listOf(row()), id = OfficialChallengeIdentity(77L, 900L, 1)))
        assertNull("another reward", owner(listOf(row()), l = labels.map { if (it == "+100") "+50" else it }))
        assertNull("today's join", owner(listOf(row()), l = labels.map { if (it.startsWith("参加予約")) "チャレンジをはじめました！" else it }))
        assertNull("two owners", owner(listOf(row(), row("BIKE|other"))))
        assertNull("never sent", owner(listOf(row().also { ad(it).put("dispatchPhase", "ARMED") })))
        assertNull("no ad seen", owner(listOf(row().also { ad(it).put("adDepartureObserved", false) })))
        assertNull("another day's pass", owner(listOf(row().put("reserveRunDay", "2026-12-25"))))
        val known = row("BIKE|known").also { ReservedReceiptPolicy.confirm(it, shown, 9_000L) }
        assertNull("participation already recorded", owner(listOf(row(), known))); assertNull(owner(listOf(row()), listOf(known)))
    }
    @Test fun aPassThatCouldNotOpenItsPagesTriesAgainThreeTimes() {
        val f = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm").apply { timeZone = java.util.TimeZone.getTimeZone("Asia/Tokyo") }
        fun at(s: String) = f.parse("2026-12-26 $s")!!.time
        val noon = 12 * 60; val end = at("12:34")
        fun log(stalls: Int, page: String = "PREPARE_FAILED", stopped: Boolean = false) = JSONObject().put("at", end).put("complete", false).put("stopped", stopped)
            .put("reserved", 0).put("videos", 0).put("stalls", stalls).put("pages", JSONObject().put("BIKE", page))
        fun next(l: JSONObject) = TomorrowAlarm.againAt(end, noon, l)
        assertEquals(at("12:44"), next(log(1))); assertEquals(at("13:04"), next(log(2))); assertEquals(at("13:34"), next(log(3)))
        assertEquals("then the evening slot", at("22:30"), next(log(4)))
        assertEquals("user stop", at("22:30"), next(log(1, stopped = true)))
        assertEquals("only unconfirmed cards left", at("22:30"), next(log(1, "PARTIAL")))
    }
}
