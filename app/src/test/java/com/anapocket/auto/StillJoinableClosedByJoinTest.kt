package com.anapocket.auto

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** 12/17: BIKE 3km was re-joined to Boost 5/5, yet its column stayed unfinished because of an earlier "still joinable" note. */
class StillJoinableClosedByJoinTest {
    private var at=0L
    private fun row(outcome:String,reason:String="",key:String="BIKE|自転車で3km移動しよう！",vararg extra:Pair<String,Any>)=
        JSONObject().put("key",key).put("cat","BIKE").put("meters",3000).put("outcome",outcome).put("reason",reason).put("date","2026-12-17").put("at",++at)
            .also{r->extra.forEach{(k,v)->r.put(k,v)}}
    private val note="column_recheck_reserved_last_evening_still_joinable_PENDING_REVIEW"
    private fun open(vararg rows:JSONObject)=PreviousPendingPolicy.open(JSONArray(rows.toList()))

    @Test fun joiningTheCardClosesTheNoteOfAnEarlierRun() {
        val carried=row("UNCERTAIN",note,extra=arrayOf(PreviousPendingPolicy.OBSERVATION_ID to "CH1:3"))
        assertEquals(1,open(carried,row("PLANNED"),row("INSPECTING")).count{it.optString("outcome")=="UNCERTAIN"})
        val joined=row("JOINED",extra=arrayOf("missionId" to 3950L,"participationId" to 1842010124L))
        assertTrue(open(carried,row("PLANNED"),row("INSPECTING"),joined).isEmpty())
        assertTrue(open(row("UNCERTAIN","column_recheck_still_joinable_PENDING_REVIEW"),row("JOINED")).isEmpty())
    }
    @Test fun theFinalScanStillHoldsTheColumnAndOtherCardsKeepTheirNotes() {
        assertEquals("seen again after the join",1,open(row("JOINED"),row("UNCERTAIN",note)).size)
        assertEquals(1,open(row("UNCERTAIN",note,key="BIKE|自転車で15km移動しよう！"),row("JOINED")).size)
    }
    @Test fun aFailedAttemptIsNotClosedByTheNameAlone() {
        assertEquals(1,open(row("LOCAL_FAILURE","detail_open_timeout",extra=arrayOf(PreviousPendingPolicy.INSTANCE_UNBOUND to true)),row("JOINED")).size)
        assertEquals(1,open(row("UNCERTAIN","recorded_attempt_kept_no_rejoin"),row("JOINED")).size)
    }
}