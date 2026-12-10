package com.anapocket.auto
import org.json.JSONObject

/** Distinguishes documented non-delivery BEFORE Android input from an unknown/armed send.
 * A successful observation is not permission to start a reward or rewrite the original row. */
internal object FixedOriginalRecheck {
    const val ZERO="fixed_rejected_before_android_input_v1"
    fun prior(r:JSONObject,pass:ReserveDay.Pass,card:ChallengeCard,list:TomorrowCard):Long? {
        if(r.optString("date")!=pass.target||r.optString("key")!=card.key||r.optString("reserveRunDay")!=pass.runDay||
            r.optString("reserveSource")!=ReserveDay.SOURCE||r.opt("joined")!=false||r.optInt("boost",-1)!=0)return null
        val key=FixedCardCoverage.key(pass.target,card.cat,card,list.period)?:return null
        if(key!=r.optString("fixedListPeriodKey"))return null
        val ads=r.optJSONArray("ads")?:return null
        val a=ads.optJSONObject(0)?.takeIf{ads.length()==1}?:return null
        if(a.opt("initialJoin")!=true||a.opt("confirmed")!=false||a.optString("dispatchPhase")!="NOT_DISPATCHED"||
            a.optString("gridNoInputProof")!=ZERO||a.has("officialReceiptIdentity")||a.optBoolean("adDepartureObserved")||
            !OfficialChallengeBinding.valid(r,a))return null
        return a.getJSONObject("officialBinding").optLong("missionId").takeIf{it>0}
    }
    fun classify(m:Long?,a:OfficialChallengeIdentity?,b:OfficialChallengeIdentity?,sameScope:Boolean):String {
        if(!sameScope||m==null||a==null||b==null||a!=b||a.missionId!=m)return "inconclusive_no_input"
        return if(a.participationId==null)"same_original_unjoined_no_input" else "same_mission_now_has_participant_no_attribution"
    }
}
