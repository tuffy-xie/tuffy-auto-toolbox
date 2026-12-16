package com.anapocket.auto

import java.time.Instant
import java.time.LocalDate
import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class RetryAdTerminalRowTest {
    private val day = LocalDate.parse("2026-12-15")
    private val t = Instant.parse("2026-12-15T13:00:00Z").toEpochMilli()
    private val invocation = RetryAdEvidence.Invocation(day, "RT-source", "AD-returned", t)
    private val receipt = RetryAdEvidence.PendingReceipt(day, "AD-original", 15, t - 1000)
    private val evidence = RetryAdEvidence.ChildFinish(invocation, t + 80,
        RetryFlowPolicy.AdHold.RECORDED_RECEIPT_UNCONFIRMED_NO_REPLAY,
        RetryAdEvidence.OfficialRead(invocation, 14, t + 50, 10050), receipt)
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
            source.copy(adFinish = evidence.copy(official = evidence.official!!.copy(observedElapsedMs = null))),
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

    @Test fun freshlyReopenedStableChildOnlyKeepsSameUnknownWithoutGrantingPlayback() {
        val capture=RetryAdHoldCapture(invocation,receipt){ w,c ->
            RetryAdHoldCapture.VerifiedPage(invocation,w,c)
        }
        val seen=RetryAdHoldCapture.Clock(t+3_500,20_500)
        val finish=RetryAdHoldCapture.Clock(t+4_000,21_000)
        assertNull(capture.originalStillHeld(finish,receipt,true,42))
        val unqualified=RetryAdHoldCapture(invocation,receipt)
        unqualified.observed(15,42,seen)
        assertEquals(15,unqualified.diagnostic!!.count)
        assertNull(unqualified.originalStillHeld(finish,receipt,true,42))
        val wrongAd=RetryAdHoldCapture(invocation,receipt){w,c->
            RetryAdHoldCapture.VerifiedPage(invocation.copy(childAd="AD-manual"),w,c)
        }
        wrongAd.observed(15,42,seen)
        assertNull(wrongAd.originalStillHeld(finish,receipt,true,42))
        capture.observed(15,42,seen)
        val proof=capture.originalStillHeld(finish,receipt,true,42)!!
        assertEquals(15,proof.official!!.count)
        assertEquals(seen.wallMs,proof.official!!.observedAtMs)
        assertEquals(seen.elapsedMs,proof.official!!.observedElapsedMs)
        assertEquals(receipt,proof.unknownReceipt)
        assertNull(capture.originalStillHeld(finish,receipt.copy(index=16),true,42))
        assertNull(capture.originalStillHeld(finish,receipt,false,42))
        assertNull(capture.originalStillHeld(finish,receipt,true,43))
        assertNull(capture.originalStillHeld(finish.copy(wallMs=t+6_000),receipt,true,42))
        assertNull(capture.originalStillHeld(finish.copy(elapsedMs=40_000),receipt,true,42))
        capture.clear()
        capture.observed(25,42,seen)
        assertNull(capture.originalStillHeld(finish,receipt,true,42))
        capture.observed(14,42,seen.copy(wallMs=t+14L*60*60*1000))
        assertNull(capture.originalStillHeld(finish,receipt,true,42))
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
    @Test fun exactHistoryLookupDoesNotUseTheLatestRunOrAcceptDuplicateAndPartialTerminals(){
        fun terminal():JSONObject=row().put("steps",JSONObject().put("ADS",JSONObject().put("state","BLOCKED")))
            .also{RetryAdTerminalRow.decorate(it,source)}
        fun get(vararg rows:JSONObject)=RetryAdTerminalRow.findUnique(JSONArray().apply{
            rows.forEach{put(it)}
        },day,"RT-source")
        val old=terminal()
        val later=row().put("runId","RT-manual").put("state","DONE").put("summary","new unrelated report")
        val unchanged=old.toString()
        assertEquals(source,get(old,later))
        assertEquals(unchanged,old.toString())
        assertNull(get(later))
        assertNull(get(old,terminal()))
        assertNull(get(old,row().put("state","RUNNING")))
        assertNull(get(old,row().put("date","2026-12-16")))
        assertNull(get(terminal().put("state","RUNNING")))
        assertNull(get(terminal().put("summary","")))
        assertNull(get(terminal().put("steps",JSONObject())))
        assertNull(get(terminal().put("steps",JSONObject().put("ADS",JSONObject().put("state","LIMIT_REACHED")))))
        assertNull(get(row().put("steps",JSONObject().put("ADS",JSONObject().put("state","BLOCKED")))))
    }
    @Test fun serializedHistoryPrefTypeLegacyOrMalformedCannotBeUsedAsSource(){
        val published=row().put("steps",JSONObject().put("ADS",JSONObject().put("state","BLOCKED")))
        RetryAdTerminalRow.decorate(published,source)
        val raw=JSONArray().put(published).toString()
        assertEquals(source,RetryAdTerminalRow.readStored(day,"RT-source"){raw})
        assertNull(RetryAdTerminalRow.readStored(day,"RT-source"){null})
        assertNull(RetryAdTerminalRow.readStored(day,"RT-source"){throw ClassCastException("legacy non-text key")})
        assertNull(RetryAdTerminalRow.readStored(day,"RT-source"){"{broken"})
        assertNull(RetryAdTerminalRow.readStored(day,"RT-source"){JSONArray().put("not a terminal").toString()})
        try{
            RetryAdTerminalRow.readStored(day,"RT-source"){error("unexpected dependency error")}
            fail("only known data errors are handled")
        }catch(expected:IllegalStateException){
            assertEquals("unexpected dependency error",expected.message)
        }
    }
    @Test fun allNativeAndReceiptWallTimesMustFallWithinActualJstDay(){
        fun record(payload:RetryAdEvidence.CommittedFinish):String{
            val terminal=row().put("finishedAt",payload.finishedAtMs)
                .put("steps",JSONObject().put("ADS",JSONObject().put("state","BLOCKED")))
            RetryAdTerminalRow.decorate(terminal,payload)
            assertTrue("structurally valid fixture",terminal.has("sameRunAdEvidenceV1"))
            return JSONArray().put(terminal).toString()
        }
        val first=day.atStartOfDay(java.time.ZoneId.of("Asia/Tokyo")).toInstant().toEpochMilli()
        val next=first+86_400_000L
        val badReceipt=evidence.copy(unknownReceipt=receipt.copy(startedAtMs=first-1))
        val childOverMidnight=evidence.copy(finishedAtMs=next)
        val atEdgeInvocation=invocation.copy(startedAtMs=first)
        val good=source.copy(adInvocation=atEdgeInvocation,
            adFinish=evidence.copy(invocation=atEdgeInvocation,official=evidence.official!!.copy(invocation=atEdgeInvocation)))
        assertEquals(good,RetryAdTerminalRow.readStored(day,"RT-source"){record(good)})
        assertNull(RetryAdTerminalRow.readStored(day,"RT-source"){record(source.copy(adFinish=badReceipt))})
        assertNull(RetryAdTerminalRow.readStored(day,"RT-source"){record(source.copy(adFinish=childOverMidnight,finishedAtMs=next+1))})
        assertNull(RetryAdTerminalRow.readStored(day,"RT-source"){record(source.copy(finishedAtMs=next))})
    }
}
