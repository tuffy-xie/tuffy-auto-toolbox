package com.anapocket.auto

import java.time.LocalDate
import org.json.JSONObject

/** Add to the RT terminal row inside its existing transaction; not a second store or a lastResult read. */
internal object RetryAdTerminalRow {
    private const val KEY = "sameRunAdEvidenceV1"

    fun decorate(row: JSONObject, source: RetryAdEvidence.CommittedFinish?) {
        row.remove(KEY) // A reused in-memory day row must not retain older finish evidence.
        if (source == null || row.optString("date") != source.routineDay.toString() ||
            row.optString("runId") != source.routineRt || row.optString("state") == "STOPPED" ||
            row.optLong("finishedAt") != source.finishedAtMs) return
        val call = source.adInvocation ?: return
        val end = source.adFinish ?: return
        val read = end.official ?: return
        val receipt = end.unknownReceipt ?: return
        val scope = source.enabledScopeKey?.takeIf { it.isNotBlank() } ?: return
        if (call.day != source.routineDay || call.parentRt != source.routineRt || call.childAd.isBlank() ||
            call != end.invocation || end.invocation != read.invocation || receipt.day != call.day ||
            read.observedAtMs !in call.startedAtMs..end.finishedAtMs || end.finishedAtMs > source.finishedAtMs ||
            read.count !in 0..24 || (read.observedElapsedMs?:0L)<=0L || end.reason != RetryFlowPolicy.AdHold.RECORDED_RECEIPT_UNCONFIRMED_NO_REPLAY ||
            receipt.originalAd.isBlank() || receipt.index <= 0 || receipt.startedAtMs !in 1..read.observedAtMs
        ) return
        row.put(KEY, JSONObject()
            .put("parentRt", call.parentRt).put("ad", call.childAd).put("adStartedAt", call.startedAtMs)
            .put("adFinishedAt", end.finishedAtMs).put("reason", end.reason.name)
            .put("count", read.count).put("readAt", read.observedAtMs).put("readElapsed",read.observedElapsedMs)
            .put("receiptAd", receipt.originalAd).put("receiptIndex", receipt.index)
            .put("receiptStartedAt", receipt.startedAtMs).put("scope", scope))
    }

    /** Called only on an exact terminal-history hit. Always revalidate through RetryAdEvidence before use. */
    fun read(row: JSONObject?, day: LocalDate, rt: String): RetryAdEvidence.CommittedFinish? {
        if (row == null || row.optString("date") != day.toString() || row.optString("runId") != rt ||
            row.optString("state") in setOf("", "RUNNING", "STOPPED") || row.optString("summary").isBlank()) return null
        return try {
            val payload = row.optJSONObject(KEY) ?: return null
            if (payload.getString("parentRt") != rt) return null
            val call = RetryAdEvidence.Invocation(day, rt, payload.getString("ad"), payload.getLong("adStartedAt"))
            val elapsed=payload.getLong("readElapsed")
            if(elapsed<=0)return null
            val read = RetryAdEvidence.OfficialRead(call, payload.getInt("count"), payload.getLong("readAt"),elapsed)
            val pending = RetryAdEvidence.PendingReceipt(day, payload.getString("receiptAd"),
                payload.getInt("receiptIndex"), payload.getLong("receiptStartedAt"))
            RetryAdEvidence.CommittedFinish(day, rt, call, RetryAdEvidence.ChildFinish(call,
                payload.getLong("adFinishedAt"), RetryFlowPolicy.AdHold.valueOf(payload.getString("reason")),
                read, pending), row.getLong("finishedAt"), payload.getString("scope"))
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: org.json.JSONException) {
            null
        }
    }
}
