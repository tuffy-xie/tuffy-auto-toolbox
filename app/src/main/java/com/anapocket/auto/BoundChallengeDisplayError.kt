package com.anapocket.auto

import org.json.JSONObject

/** Identifies visible native error copy, not ownership of its window. */
data class NativeChallengeDisplayError internal constructor(val window:Int,val time:Long,val controller:String)

internal object BoundChallengeDisplayError {
    const val FIELD="originalOfficialDisplayError"
    private const val TEXT="広告表示に失敗しました"
    private const val KIND="official_ad_display_failed"
    private const val SOURCE="official_predispatch_binding_not_live_dialog_identity"

    fun observe(window:Int,controller:String,time:Long,messages:List<String>):NativeChallengeDisplayError? {
        val label=messages.singleOrNull()?.trim()?.takeIf{it.startsWith(TEXT)}?:return null
        val suffix=label.removePrefix(TEXT)
        return if(window>=0&&controller.isNotBlank()&&time>0&&(suffix.isEmpty()||suffix[0] in "。.!！\n\r \u3000"))
            NativeChallengeDisplayError(window,time,controller) else null
    }

    fun currentOrigin(freshOriginal:Boolean,live:Boolean)=freshOriginal&&live

    fun record(row:JSONObject,ad:JSONObject,frame:NativeChallengeDisplayError?,freshOriginal:Boolean,live:Boolean):Boolean {
        if(!currentOrigin(freshOriginal,live)||frame==null||ad.has(FIELD)||ad.optBoolean("confirmed")||ad.optBoolean("initialJoin")||
            ad.optBoolean("officialNoGain")||ad.optBoolean("adDepartureObserved")||
            ad.optString("state")!="FAILED"||ad.optString("reason")!="official_error_dialog"||
            ad.optString("dispatchPhase")!="DISPATCHED"||!row.optBoolean("joined")||
            row.optString("title").isBlank()||row.optInt("meters")<=0)return false
        val attempts=row.optJSONArray("ads")?:return false
        val latest=attempts.optJSONObject(attempts.length()-1)?:return false
        if(ad.optInt("index")!=attempts.length()||ResumeQuota.attemptOf(ad)!=ResumeQuota.attemptOf(latest))return false
        val id=OfficialChallengeBinding.participation(row,ad)?:return false
        val binding=ad.optJSONObject("officialBinding")?:return false
        val began=ad.optLong("dispatchCompletedAt")
        if(frame.controller!=binding.optString("controllerRun")||began<=0L||frame.time !in began..ad.optLong("finishedAt"))return false
        ad.put(FIELD,JSONObject().put("kind",KIND).put("source",SOURCE)
            .put("date",row.getString("date")).put("key",row.getString("key"))
            .put("title",row.getString("title")).put("meters",row.getInt("meters"))
            .put("missionId",id.missionId).put("participationId",id.participationId)
            .put("runId",ad.getString("runId")).put("index",ad.getInt("index")).put("startedAt",ad.getLong("startedAt"))
            .put("observedAt",frame.time).put("window",frame.window))
        return true
    }
    /** Existing same-attempt saves must preserve the earliest accepted observation. */
    fun preserve(old:JSONObject,next:JSONObject) {
        old.optJSONObject(FIELD)?.let{if(next.optJSONObject(FIELD)?.toString()!=it.toString())next.put(FIELD,JSONObject(it.toString()))}
    }
    fun pending(row:JSONObject):Boolean {
        val attempts=row.optJSONArray("ads")?:return false
        val ad=attempts.optJSONObject(attempts.length()-1)?:return false
        val e=ad.optJSONObject(FIELD)?:return false
        val id=OfficialChallengeBinding.participation(row,ad)?:return false
        return !ad.optBoolean("confirmed")&&!ad.optBoolean("officialNoGain")&&ad.optString("state")=="FAILED"&&
            e.optString("source")==SOURCE&&e.optString("kind")==KIND&&e.optString("date")==row.optString("date")&&
            e.optString("key")==row.optString("key")&&e.optString("runId")==ad.optString("runId")&&
            e.optInt("index")==ad.optInt("index")&&e.optLong("startedAt")==ad.optLong("startedAt")&&
            e.optLong("missionId")==id.missionId&&e.optLong("participationId")==id.participationId
    }
}
