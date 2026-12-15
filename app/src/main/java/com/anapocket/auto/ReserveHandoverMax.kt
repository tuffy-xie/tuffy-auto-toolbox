package com.anapocket.auto

import org.json.JSONObject

/** The ANA detail proves the task's progress. It does not settle any individual ad. */
object ReserveHandoverMax {
    const val FIELD = "handoverMaxObservation"
    private const val SOURCE = "native_preparticipation_detail_max"
    const val ATTENDANCE_SUFFIX = " ※事前参加"

    private fun identityMatches(row: JSONObject, date: String, mission: Long, participation: Long): Boolean {
        if (!ReserveDay.handedOver(row, date) || row.optString("date") != date ||
            runCatching { TomorrowReservePolicy.target(row.optString("reserveRunDay")) }.getOrNull() != date ||
            row.optString("key").isBlank() || row.optString("title").isBlank() || mission <= 0 || participation <= 0) return false
        val history = row.optJSONArray("ads") ?: return false
        val ads = (0 until history.length()).map { history.getJSONObject(it) }
        val bound = ads.filter { OfficialChallengeBinding.valid(row, it) }
        if (bound.map { it.getJSONObject("officialBinding").getLong("missionId") }.distinct().singleOrNull() != mission) return false
        val ids = bound.mapNotNull { OfficialChallengeBinding.participation(row, it)?.participationId }.distinct()
        if (ids.isNotEmpty()) return ids.singleOrNull() == participation
        // A manually finished original reservation may have no bound participation in its one initial attempt.
        // The proof is the same mission's native pre-participation detail; the initial viewing stays unknown.
        val initial = bound.singleOrNull() ?: return false
        return ads.size == 1 && !row.optBoolean("joined") && initial.optBoolean("initialJoin") &&
            initial.optString("state") == "UNCONFIRMED" && initial.optBoolean("adDepartureObserved") &&
            initial.optString("dispatchPhase") == "DISPATCHED"
    }

    fun observation(row: JSONObject, date: String, identity: OfficialChallengeIdentity, reward: Int, at: Long): JSONObject? {
        val participation = identity.participationId ?: return null
        if (reward <= 0 || at <= 0 || !identityMatches(row, date, identity.missionId, participation)) return null
        return JSONObject().put("source", SOURCE).put("date", date).put("key", row.getString("key"))
            .put("missionId", identity.missionId).put("participationId", participation).put("boost", 5)
            .put("reward", reward).put("observedAt", at)
    }

    /** Record a positively re-acquired ordinary ANA page for this same observed task and RT. */
    fun recordReturned(row:JSONObject,date:String,run:String,at:Long):Boolean {
        val proof=verified(row,date)?:return false
        if(run.isBlank()||proof.optString("runId")!=run||at<proof.optLong("observedAt")||
            CheckinClock.date(at)!=date)return false
        proof.put("routedAt",at).put("routedRun",run)
        return true
    }

    /** MAX business completion and clearing its old recovery vote are separate proofs. */
    fun needsOwnerRoute(row:JSONObject,date:String,phase:String?):Boolean =
        verified(row,date)!=null&&ResumeQuota.anchor(row)?.let {
            !it.optBoolean("confirmed")&&!it.optBoolean("officialNoGain")
        }==true&&!oldPromptRuledOut(row,date,phase)

    /** Retire only old ownership votes; leave the underlying viewing and tap account exactly as stored. */
    fun oldPromptRuledOut(row:JSONObject,date:String,phase:String?):Boolean {
        val proof=verified(row,date)?:return false
        val observedAt=proof.optLong("observedAt")
        val routedAt=proof.optLong("routedAt")
        val explicitRoute=proof.optString("runId").isNotBlank()&&proof.optString("routedRun")==proof.optString("runId")&&
            routedAt>=observedAt&&CheckinClock.date(routedAt)==date
        if(CheckinClock.date(observedAt)!=date||!explicitRoute||
            phase!=null&&phase!="ROUTED"||row.optBoolean("maxFinalPending")&&phase!="ROUTED")return false
        val ads=row.optJSONArray("ads")?:return false
        val actionFields=listOf("startedAt","finishedAt","dispatchArmedAt","dispatchCompletedAt",
            "nativeRecoveryStartedAt","resumeAbandonedAt","resumeCloseIntentAt")
        if((0 until ads.length()).any { i ->
            val attempt=ads.optJSONObject(i)?:return@any true
            attempt.optLong("startedAt")<=0||actionFields.any { attempt.optLong(it)>observedAt }
        })return false
        val account=row.optJSONObject(ResumeQuota.FIELD)
        return account==null||account.optLong("countedAt")<=observedAt
    }

    fun verified(row: JSONObject, date: String): JSONObject? {
        val proof = row.optJSONObject(FIELD) ?: return null
        return proof.takeIf { it.optString("source") == SOURCE && it.optString("date") == date &&
            it.optString("key") == row.optString("key") && it.optInt("boost") == 5 && it.optInt("reward") > 0 &&
            it.optLong("observedAt") > 0 && identityMatches(row, date, it.optLong("missionId"), it.optLong("participationId")) }
    }
}
