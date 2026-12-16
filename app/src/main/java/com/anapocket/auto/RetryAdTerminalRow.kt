package com.anapocket.auto

import java.time.LocalDate
import org.json.JSONObject
import org.json.JSONArray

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
        if (call.day != source.routineDay || call.parentRt != source.routineRt || (call.childAd.isBlank() || call.childAd==call.parentRt) ||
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

    /** A legacy non-String key or malformed serialized history is not authority. */
    fun readStored(day:LocalDate,rt:String,readRaw:()->String?):RetryAdEvidence.CommittedFinish?{
        return try{
            val raw=readRaw()?:return null
            findUnique(JSONArray(raw),day,rt)
        }catch(_:ClassCastException){
            null
        }catch(_:org.json.JSONException){
            null
        }
    }

    /**
     * The on-disk history is the only authority. A same-source duplicate (even an unfinished or
     * wrong-day copy) is ambiguous; never choose by newest, day singleton or whichever can decode.
     */
    fun findUnique(history:JSONArray?,day:LocalDate,rt:String):RetryAdEvidence.CommittedFinish?{
        if(history==null||rt.isBlank())return null
        var match:JSONObject?=null
        return try {
            for (i in 0 until history.length()){
                val row=history.getJSONObject(i)
                if(row.optString("runId")!=rt)continue
                if(match!=null)return null
                match=row
            }
            val row=match?:return null
            if(row.optString("state") !in setOf("BLOCKED","PARTIALLY_COMPLETED")||
                row.optJSONObject("steps")?.optJSONObject("ADS")?.optString("state")!="BLOCKED")return null
            val evidence=read(row,day,rt)?:return null
            val call=evidence.adInvocation?:return null
            val child=evidence.adFinish?:return null
            val official=child.official?:return null
            val receipt=child.unknownReceipt?:return null
            if(!listOf(call.startedAtMs,official.observedAtMs,child.finishedAtMs,
                    receipt.startedAtMs,evidence.finishedAtMs).all{RetryAdEvidence.onDay(it,day)})return null
            // Apply the exact same structural field validator as the committing path without mutating history.
            val copy=JSONObject(row.toString())
            decorate(copy,evidence)
            if(copy.optJSONObject(KEY)==null)null else evidence
        } catch (_:org.json.JSONException){
            null
        }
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
