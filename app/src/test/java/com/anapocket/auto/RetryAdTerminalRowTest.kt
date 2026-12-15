package com.anapocket.auto

import java.time.Instant
import java.time.LocalDate
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RetryAdTerminalRowTest {
    private val day = LocalDate.parse("2026-12-15")
    private val t = Instant.parse("2026-12-15T13:00:00Z").toEpochMilli()
    private val invocation = RetryAdEvidence.Invocation(day, "RT-source", "AD-returned", t)
    private val receipt = RetryAdEvidence.PendingReceipt(day, "AD-original", 15, t - 1000)
    private val evidence = RetryAdEvidence.ChildFinish(invocation, t + 80,
        RetryFlowPolicy.AdHold.RECORDED_RECEIPT_UNCONFIRMED_NO_REPLAY,
        RetryAdEvidence.OfficialRead(invocation, 14, t + 50), receipt)
    private val source = RetryAdEvidence.CommittedFinish(day, "RT-source", invocation, evidence, t + 90, "today")
    private fun row() = JSONObject().put("runId", "RT-source").put("date", day.toString())
        .put("state", "BLOCKED").put("summary", "unchanged report").put("finishedAt", t + 90)

    @Test fun payloadCommitsAsPartOfExactTerminalAndSurvivesManualReplacementOfOtherRow() {
        val row = row()
        RetryAdTerminalRow.decorate(row, source)
        val committed = row.toString()
        val manual = row().put("runId", "RT-manual")
        RetryAdTerminalRow.decorate(manual, null)
        assertEquals(source, RetryAdTerminalRow.read(JSONObject(committed), day, "RT-source"))
        assertNull(RetryAdTerminalRow.read(manual, day, "RT-source"))
        assertNull(RetryAdTerminalRow.read(JSONObject(committed), day, "RT-manual"))
        assertNull(RetryAdTerminalRow.read(JSONObject(committed), day.plusDays(1), "RT-source"))
        assertEquals("unchanged report", row.optString("summary"))
    }

    @Test fun absentProofStoppedMissingCountAndWrongChildNeverPublish() {
        val row = row()
        RetryAdTerminalRow.decorate(row, source)
        assertNotNull(RetryAdTerminalRow.read(row, day, "RT-source"))
        RetryAdTerminalRow.decorate(row, null)
        assertNull(RetryAdTerminalRow.read(row, day, "RT-source"))
        for (wrong in listOf(
            source.copy(adFinish = evidence.copy(official = null)),
            source.copy(adFinish = evidence.copy(unknownReceipt = null)),
            source.copy(adInvocation = invocation.copy(childAd = "AD-other")),
            source.copy(enabledScopeKey = null)
        )) {
            RetryAdTerminalRow.decorate(row, wrong)
            assertNull(RetryAdTerminalRow.read(row, day, "RT-source"))
        }
        val stopped = row.put("state", "STOPPED")
        RetryAdTerminalRow.decorate(stopped, source)
        assertNull(RetryAdTerminalRow.read(stopped, day, "RT-source"))
    }

    @Test fun handoffIsAnExplicitInProcessResultNotAnOldResultJsonOrWrongChild() {
        fun result(id: String, reason: String) =
            DailyAdResult(id, day.toString(), 0, 0, 0, 0, 1, false, false, reason, "")
        val reason = "recorded_daily_receipt_counter_unconfirmed_no_replay"
        val good = result("AD-returned", reason).withRetryAdFinish(evidence)
        assertEquals(evidence, good.retryAdFinish)
        assertFalse(good.toJson().has("sameRunAdEvidenceV1"))
        assertNull(DailyAdResult.fromJson(good.toJson().toString())?.retryAdFinish)
        assertNull(result("AD-manual", reason).withRetryAdFinish(evidence).retryAdFinish)
        assertNull(result("AD-returned", "recorded_daily_receipt_page_unavailable").withRetryAdFinish(evidence).retryAdFinish)
    }
}
