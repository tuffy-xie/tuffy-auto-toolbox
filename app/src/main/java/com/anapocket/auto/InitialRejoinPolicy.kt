package com.anapocket.auto

import org.json.JSONObject

/**
 * User-approved 11/11: a first-join ad whose outcome stayed unknown may be watched once more per task per day, but only
 * when ANA itself shows the join never happened: the task was missing from a complete scan of 参加中 (isolation kind
 * ABSENT) and is back in this run's fresh 参加可能 list. Nothing else changes: a second unknown join is isolated as before
 * and there is never a third attempt.
 */
object InitialRejoinPolicy {
    fun mayRejoin(rowDate:String,today:String,joined:Boolean,adCount:Int,firstInitial:Boolean,firstConfirmed:Boolean,
        firstNoGain:Boolean,absentIsolatedToday:Boolean,inFreshJoinableList:Boolean,alreadyRejoined:Boolean):Boolean =
        rowDate==today&&!joined&&adCount==1&&firstInitial&&!firstConfirmed&&!firstNoGain&&
            absentIsolatedToday&&inFreshJoinableList&&!alreadyRejoined

    fun mayRejoin(row:JSONObject,today:String,inFreshJoinableList:Boolean):Boolean {
        val ads=row.optJSONArray("ads")?:return false
        val first=ads.optJSONObject(0)?:return false
        val iso=row.optJSONObject("submittedUnknownIsolation")
        val absent=iso!=null&&iso.optString("kind")==SubmittedUnknownIsolationPolicy.KIND_ABSENT&&SubmittedUnknownIsolation.isolated(row,today)
        // R4i review 12/05: a first attempt whose ad window was never seen (ANA's error before departure) is set aside only;
        // it never earns the re-join, so a mistaken absence reading can never start another join ad.
        if(!first.optBoolean("adDepartureObserved"))return false
        return mayRejoin(row.optString("date"),today,row.optBoolean("joined"),ads.length(),first.optBoolean("initialJoin"),
            first.optBoolean("confirmed"),first.optBoolean("officialNoGain"),absent,inFreshJoinableList,row.has("rejoin"))
    }

    /**
     * Last evening's reservation of this card stays history unless the same two official proofs show it was never made
     * (12/17: two reserve ads hung 95 s; today neither card was in 参加中 and both were joinable, yet both were skipped).
     */
    fun heldReservation(row:JSONObject,today:String)=ReserveDay.handedOver(row,today)&&!mayRejoin(row,today,true)

    /** Marks the old attempt with the official evidence and opens the single re-join. Returns the row to continue with. */
    fun prepare(row:JSONObject,runId:String,now:Long):JSONObject {
        val first=row.getJSONArray("ads").getJSONObject(0)
        first.put("officialNotJoined",true).put("officialNotJoinedEvidence","absent_from_participating_scan_and_present_in_fresh_joinable_list")
            .put("officialNotJoinedAt",now)
        // A failed reservation joined again today is today's own card from here on.
        if(row.has("reserveSource"))row.put("failedReserveRunDay",row.optString("reserveRunDay"))
        for(field in listOf("reserveSource","reserveRunDay","reserveRun"))row.remove(field)
        return row.put("rejoin",JSONObject().put("runId",runId).put("at",now).put("previousRunId",first.optString("runId")).put("count",1))
            .put("state","READY").put("runId",runId)
    }

    /** An attempt ANA proved never joined is resolved; it no longer holds the day open. */
    fun resolved(ad:JSONObject)=ad.optBoolean("officialNotJoined")
    /** The failed join attempt does not use up a Boost slot. */
    fun extraStarts(row:JSONObject)=if(row.has("rejoin"))1 else 0
}
