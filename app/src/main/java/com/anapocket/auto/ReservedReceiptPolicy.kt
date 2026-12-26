package com.anapocket.auto

import org.json.JSONObject

/**
 * The receipt of tomorrow's video reservation, still open on ANA's own panel but not yet in the ledger (12/26 12:27, BIKE 2km).
 * Pure, tested. Nothing is replayed: only the one dispatched reservation of this very mission, whose saved reward table is
 * exactly what the panel shows, takes the participation id ANA itself gives there.
 */
object ReservedReceiptPolicy {
    private fun soleAd(row: JSONObject) = row.optJSONArray("ads")?.takeIf { it.length() == 1 }?.optJSONObject(0)
    private fun open(row: JSONObject, ad: JSONObject) = row.optString("reserveSource") == ReserveDay.SOURCE && !row.optBoolean("joined") &&
        ad.optBoolean("initialJoin") && !ad.optBoolean("confirmed") && !ad.optBoolean("officialNoGain") &&
        ad.optString("dispatchPhase") == "DISPATCHED" && ad.optBoolean("adDepartureObserved")
    private fun taken(rows: List<JSONObject>, shown: OfficialChallengeIdentity) = rows.any { r ->
        val ads = r.optJSONArray("ads") ?: return@any false
        (0 until ads.length()).any { OfficialChallengeBinding.participation(r, ads.getJSONObject(it))?.sameParticipation(shown) == true } }

    fun owner(target: List<JSONObject>, today: List<JSONObject>, runDay: String, shown: OfficialChallengeIdentity, labels: List<String>): JSONObject? {
        if (shown.participationId == null || shown.boostCount != 0 || taken(target, shown) || taken(today, shown)) return null
        return target.filter { row ->
            val ad = soleAd(row) ?: return@filter false
            val steps = ad.optJSONArray("initialBoostSteps") ?: return@filter false
            row.optString("reserveRunDay") == runDay && open(row, ad) && OfficialChallengeBinding.matches(row, ad, shown) &&
                InitialJoinReceiptPolicy.matches(ad.optInt("expectedJoinReward"), (0 until steps.length()).map { steps.getInt(it) }, labels, reserve = true)
        }.singleOrNull()
    }

    /** The same fields an on-time receipt writes; false (nothing changed) when the row is no longer the open attempt. */
    fun confirm(row: JSONObject, shown: OfficialChallengeIdentity, now: Long): Boolean {
        val ad = soleAd(row) ?: return false
        if (!open(row, ad) || !OfficialChallengeBinding.matches(row, ad, shown)) return false
        ad.put("officialReceiptIdentity", JSONObject().put("missionId", shown.missionId).put("participationId", shown.participationId)
            .put("observedAt", now).put("source", OfficialChallengeBinding.SOURCE))
            .put("previousFailure", ad.optString("reason")).put("confirmed", true).put("state", AdState.REWARD_CONFIRMED.name)
            .put("receiptObservedAt", now).put("finishedAt", now).put("afterSerial", 1).put("offeredAfter", ad.getInt("expectedJoinReward")).put("reason", "")
        row.put("joined", true).put("boost", 0).put("state", "JOINED").put("offeredReward", ad.getInt("offeredAfter"))
            .put("rewardMeaning", "offered_on_real_challenge_completion_not_account_credit")
        row.remove("error")
        return true
    }
}
