package com.anapocket.auto

import org.json.JSONObject

/** Stops an already-proven shared CH continuation at the same original, without granting any recovery authority. */
internal object SharedChallengeContinuation {
    const val HOLD = "shared_resume_original_completion_pending"
    const val HOLD_DETAIL = "原任务续领未完成：尚未核对同一任务 5/5 与收尾，未转到下一任务。"

    fun hold() = RoutineStepResult("BLOCKED", HOLD_DETAIL, false, HOLD)
    fun held(result: RoutineStepResult?) = result?.state == "BLOCKED" && result.blockedReason == HOLD
    fun held(outcome: RoutineOutcome) = outcome.state == "BLOCKED" && held(outcome.steps["CHALLENGES"])

    fun nativeCloseScope(pkg:String?,activity:String)=pkg==StartupPolicy.ANA&&
        (AdSdkWindows.contains(activity)||activity==NativeDialogAdClosePolicy.ACTIVITY)

    fun <T> oneNativeClose(pkg:String?,activity:String,warning:Boolean,nodes:List<T>,isObservedClose:(T)->Boolean):T? =
        if(!warning&&nativeCloseScope(pkg,activity))nodes.singleOrNull(isObservedClose) else null

    /** The protected route can only leave an exact native detail or keep an already-proven list. No relaunch/prepare port. */
    suspend fun returnToMeasuredList(page:MaxBoostPage,leaveExactDetail:suspend ()->Boolean,observe:suspend ()->Boolean):Boolean {
        when(page){
            MaxBoostPage.DETAIL->if(!leaveExactDetail())return false
            MaxBoostPage.LIST->Unit
            else->return false
        }
        return observe()
    }
    data class ListStamp(val window:Int,val day:String,val category:Cat,val position:String)
    internal fun sameNativePosition(stamp:ListStamp,emptyBody:()->String?,ordinaryPosition:()->String?):Boolean =
        (if(stamp.position.startsWith("VERIFIED_NATIVE_EMPTY:"))emptyBody() else ordinaryPosition())==stamp.position
    suspend fun stableList(day:String,category:Cat,live:()->Boolean,sample:suspend ()->ListStamp?,pause:suspend (Long)->Unit):Boolean {
        if(!live())return false
        val first=sample()?:return false
        if(!live()||first.window<0||first.day!=day||first.category!=category||first.position.isBlank())return false
        pause(350)
        return live()&&sample()==first&&live()
    }

    /** The archived original stays fixed even as legitimate later Boost ordinals append on this same participation. */
    data class Original(val day: String,val key: String,val index: Int,val attempt: String,val identity: OfficialChallengeIdentity,
        private val originalUnappliedEpisode:String?=null,private val reservationRunDay:String?=null,
        private val nativeOfferOnly:Boolean=false) {
        private fun originalSettled(ad:JSONObject)=confirmed(ad)||originalUnappliedEpisode?.let{episode->
            episode.isNotBlank()&&ad.optInt("index")==index&&ResumeQuota.attemptOf(ad)==attempt&&
                ad.optString("nativeResumeNoGainEpisode")==episode&&ad.optString("state")=="FAILED"&&
                ad.optBoolean("officialNoGain")&&!ad.optBoolean("confirmed")&&
                ad.optString("officialPromptOutcome")=="NO_GAIN"&&
                ad.optString("reason")=="official_resumed_session_confirms_boost_not_applied"
        }==true
        private fun confirmed(ad:JSONObject)=ad.optBoolean("confirmed")&&!ad.optBoolean("officialNoGain")
        private fun settledPrevious(ad:JSONObject)=confirmed(ad)||ad.optInt("index")==index&&originalSettled(ad)
        fun requiresNativeOfferControl(nextIndex:Int)=(nativeOfferOnly||originalUnappliedEpisode!=null)&&nextIndex>index
        private fun original(row: JSONObject): JSONObject? {
            if(row.optString("date")!=day||row.optString("key")!=key||!row.optBoolean("joined"))return null
            if(ReserveDay.handedOver(row,day)&&
                (reservationRunDay==null||row.optString("reserveRunDay")!=reservationRunDay))return null
            return row.optJSONArray("ads")?.optJSONObject(index-1)?.takeIf{
                ResumeQuota.attemptOf(it)==attempt&&it.optString("dispatchPhase")=="DISPATCHED"&&
                    OfficialChallengeBinding.participation(row,it)?.sameParticipation(identity)==true
            }
        }

        private fun latest(row: JSONObject): JSONObject? {
            val ads=row.optJSONArray("ads")?:return null
            val ad=ads.optJSONObject(ads.length()-1)?:return null
            return ad.takeIf{it.optInt("index")==ads.length()&&it.optInt("index")>=index&&
                it.optString("dispatchPhase")=="DISPATCHED"&&OfficialChallengeBinding.participation(row,it)?.sameParticipation(identity)==true}
        }

        fun canStart(row: JSONObject): Boolean {
            val ad=original(row)?:return false
            val tail=latest(row)?:return false
            return row.optInt("boost",-1) in 0..5&&originalSettled(ad)&&settledPrevious(tail)
        }

        fun acceptsOffer(row: JSONObject, observed: OfficialChallengeIdentity) =
            canStart(row)&&identity.sameParticipation(observed)&&observed.boostCount==row.optInt("boost",-1)

        /** The newly ARMED ordinal is not itself proof. Its proven prior ordinal is still the continuation. */
        fun acceptsDispatch(row:JSONObject,pending:JSONObject,observed:OfficialChallengeIdentity):Boolean {
            val kept=original(row)?:return false
            val ads=row.optJSONArray("ads")?:return false
            val pendingIndex=pending.optInt("index")
            if(pendingIndex!=ads.length()||pendingIndex<=index||pending.optString("dispatchPhase")!="ARMED"||
                !identity.sameParticipation(observed)||observed.boostCount!=row.optInt("boost",-1))return false
            val actual=ads.optJSONObject(ads.length()-1)?:return false
            val prior=ads.optJSONObject(ads.length()-2)?:return false
            return originalSettled(kept)&&prior.optString("dispatchPhase")=="DISPATCHED"&&settledPrevious(prior)&&
                OfficialChallengeBinding.participation(row,prior)?.sameParticipation(identity)==true&&
                ResumeQuota.attemptOf(actual)==ResumeQuota.attemptOf(pending)&&actual.optString("dispatchPhase")=="ARMED"&&
                !actual.optBoolean("confirmed")&&OfficialChallengeBinding.participation(row,actual)?.sameParticipation(identity)==true
        }

        /** The latest dispatched ordinal and the original history survive up to the actual receipt transaction. */
        fun acceptsReceipt(row:JSONObject,pending:JSONObject,observed:OfficialChallengeIdentity,ordinal:Int):Boolean {
            val kept=original(row)?:return false
            val tail=latest(row)?:return false
            return ordinal in 1..5&&row.optInt("boost")==ordinal-1&&observed.boostCount==ordinal&&
                identity.sameParticipation(observed)&&originalSettled(kept)&&
                tail.optInt("index")>index&&ResumeQuota.attemptOf(tail)==ResumeQuota.attemptOf(pending)
        }

        fun madeProgress(before: Int,row: JSONObject): Boolean {
            val current=row.optInt("boost",-1)
            return before in 0..4&&current==before+1&&canStart(row)&&
                latest(row)?.let{it.optInt("afterSerial")==current+1&&exactReceipt(it)}==true
        }

        /** Regular receipt or the specifically reviewed ADVANCED workflow; a raw binding alone is not completion. */
        private fun exactReceipt(ad:JSONObject):Boolean {
            val receipt=ad.optJSONObject("officialReceiptIdentity")
            return if(ad.has("officialReceiptIdentity"))
                receipt?.optLong("missionId")==identity.missionId&&receipt?.optLong("participationId")==identity.participationId&&
                    receipt?.optString("source")==OfficialChallengeBinding.SOURCE&&(receipt?.optLong("observedAt")?:0L)>0L
            else ad.optString("officialPromptOutcome")=="ADVANCED"&&
                ad.optString("reason")=="bound_official_resume_confirms_boost_advance"
        }
        fun completedBinding(row: JSONObject): MaxBoostBinding? {
            if(!canStart(row)||row.optInt("boost")!=5||row.optString("state")!="BOOST_MAX_CONFIRMED")return null
            val ad=latest(row)?:return null
            return if(ad.optInt("afterSerial")==6&&exactReceipt(ad))MaxBoostCompletionStore.fromRow(row,day) else null
        }

        fun reachedEnd(row: JSONObject?,routed: (MaxBoostBinding)->Boolean) =
            row?.let(::completedBinding)?.let(routed)==true
    }

    /** One admitted episode: no further task starts until the original is proved complete. */
    suspend fun finishOriginal(day:String,row:JSONObject,live:()->Boolean,advance:suspend (Original)->Unit,
        read:(String)->JSONObject?,routed:(MaxBoostBinding)->Boolean,liveUnappliedEpisode:String?=null):Boolean {
        val original=pin(day,row)?.copy(originalUnappliedEpisode=liveUnappliedEpisode)?:return false
        if(!live()||!original.canStart(row))return false
        advance(original)
        if(!live())return false
        return original.reachedEnd(read(original.key),routed)
    }

    fun pin(day: String,row: JSONObject): Original? {
        if(row.optString("date")!=day||row.optString("key").isBlank())return null
        val ads=row.optJSONArray("ads")?:return null
        val ad=ads.optJSONObject(ads.length()-1)?:return null
        val identity=OfficialChallengeBinding.participation(row,ad)?:return null
        val attempt=ResumeQuota.attemptOf(ad)
        if(ad.optInt("index")!=ads.length()||ad.optString("runId").isBlank()||ad.optLong("startedAt")<=0L||
            ad.optString("dispatchPhase")!="DISPATCHED"||ResumeQuota.attempt(row)!=attempt)return null
        return Original(day,row.optString("key"),ad.optInt("index"),attempt,identity)
    }
}
