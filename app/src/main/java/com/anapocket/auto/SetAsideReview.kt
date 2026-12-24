package com.anapocket.auto

import org.json.JSONObject

/**
 * User 12/24: a card set aside today (再開 limit, or #27 ① held two runs) is looked up once in ANA's own 参加中 list after every
 * other task. Read only: no Boost, no 再開, no ad. The list's count picks the case: 5 is proved again on the card's own detail
 * (title, day, joined today, the same mission and participation) and settles the card like any other official 5/5; 0–4 is only
 * noted for the home page and the report. The unknown viewing stays unknown and never becomes a receipt.
 */
object SetAsideReviewPolicy {
    const val FIELD="setAsideObservation"
    const val SOURCE="native_joined_detail_same_participation_boost5"
    const val BUDGET_MS=3*60_000L
    private fun ads(row:JSONObject)=row.optJSONArray("ads")?.let{a->(0 until a.length()).map{a.getJSONObject(it)}}.orEmpty()
    /** After the other tasks, and only when the travel step itself ended without a stop. */
    fun mayRun(travelState:String?,challengesOnly:Boolean)=!challengesOnly&&travelState in setOf("DONE","ALREADY_DONE","PARTIALLY_COMPLETED")
    fun observed(row:JSONObject,date:String)=row.optJSONObject(FIELD)?.takeIf{it.optString("date")==date}
    /** Today's own joined card whose last viewing carries the set-aside mark, not read yet today. */
    fun due(row:JSONObject,date:String):Boolean {
        val last=ads(row).lastOrNull()?:return false
        return row.optString("date")==date&&!ReserveDay.handedOver(row,date)&&row.optBoolean("joined")&&
            row.optString("state")=="AD_BUDGET_REACHED"&&row.optInt("boost",-1) in 0..4&&
            last.optBoolean("resumeAbandoned")&&!last.optBoolean("confirmed")&&observed(row,date)==null
    }
    /** ANA's ids on screen are the ones this card's own viewings recorded; a card with no recorded participation never matches. */
    fun sameCard(row:JSONObject,seen:OfficialChallengeIdentity):Boolean {
        val bound=ads(row).filter{OfficialChallengeBinding.valid(row,it)}
        val mission=bound.map{it.getJSONObject("officialBinding").getLong("missionId")}.distinct().singleOrNull()
        val participation=bound.mapNotNull{OfficialChallengeBinding.participation(row,it)?.participationId}.distinct().singleOrNull()
        return mission==seen.missionId&&participation!=null&&participation==seen.participationId
    }
    /** The list's own count; anything but one digit 0–5 is not read. */
    fun count(label:String?):Int?=label?.trim()?.takeIf{Regex("[0-5]").matches(it)}?.toInt()
    /** Two cards of one title on the same day show two counts: neither is this card's for certain. */
    fun soleCount(labels:Set<String>?):Int?=labels?.singleOrNull()?.let{count(it)}
    fun settleMax(row:JSONObject,date:String,seen:OfficialChallengeIdentity,reward:Int,run:String,now:Long):Boolean {
        if(!due(row,date)||reward<=0||!sameCard(row,seen))return false
        row.put("setAsideBoostBefore",row.optInt("boost")).put("officialObservedBoost",5).put("officialObservedReward",reward)
            .put("officialObservedAt",now).put("officialObservationRunId",run).put("boost",5).put("offeredReward",reward)
            .put("state","BOOST_MAX_OBSERVED").put("automationHistoryComplete",false).put("observationSource",SOURCE).remove("error")
        return true
    }
    /** Below 5/5 only a note: the card's own Boost count, state and viewings stay as they are. */
    fun note(row:JSONObject,date:String,count:Int,run:String,now:Long):Boolean {
        if(!due(row,date)||count !in row.optInt("boost")..4)return false
        row.put(FIELD,JSONObject().put("date",date).put("count",count).put("observedAt",now).put("runId",run))
        return true
    }
    fun label(row:JSONObject,date:String):String=observed(row,date)?.let{"，官方显示 "+it.optInt("count")+"/5"}.orEmpty()
}