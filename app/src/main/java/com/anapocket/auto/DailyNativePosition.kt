package com.anapocket.auto

/** Safe handback of an independently reverified official daily position, never reward attribution. */
internal object DailyNativePosition {
    const val COPY_HOLD="native_daily_receipt_shape_unverified"
    const val ADVANCED="native_daily_counter_advanced_original_unattributed"
    const val SOURCE="fresh_native_shared_counter_advance_original_receipt_unattributed"

    internal fun actualNativeReturn(home:ForegroundActivityEvent?,enteredAt:Long,sdk:ForegroundActivityEvent?,
        returned:ForegroundActivityEvent?):Boolean=
        home!=null&&sdk!=null&&returned!=null&&home.pkg==StartupPolicy.ANA&&sdk.pkg==home.pkg&&returned.pkg==home.pkg&&
            home.component==VisibleDailyCounter.HOME&&returned.component==home.component&&AdSdkWindows.contains(sdk.component)&&
            home.window>=0&&sdk.window>=0&&returned.window>=0&&sdk.window!=home.window&&sdk.window!=returned.window&&
            home.sequence<sdk.sequence&&sdk.sequence<returned.sequence&&enteredAt>=0L&&enteredAt>=home.atUptime&&
            sdk.atUptime>enteredAt&&returned.atUptime>sdk.atUptime
    internal fun sourceDayClear(admitted:String?,observed:String)=admitted!=null&&admitted==observed
    internal fun observedNext(before:Int,returned:Int?,refreshed:Int?,accepted:Boolean,exactDeparture:Boolean,live:Boolean)=
        before in 0 until DAILY_AD_LIMIT&&returned==before+1&&refreshed==before+1&&accepted&&exactDeparture&&live

    /** One local episode, not a durable stop. A seen, unsupported native receipt never becomes clear merely by repaint. */
    internal class CopyVeto(private val observe:()->Boolean) {
        var held=false
            private set
        fun hold(){held=true}
        fun clear():Boolean{
            if(!held&&observe())hold()
            return !held
        }
        fun action(emit:()->Boolean)=clear()&&emit()
    }
    fun heldStep()=RoutineStepResult("BLOCKED",COPY_HOLD,false,COPY_HOLD)
    fun heldOutcome()=RoutineOutcome("BLOCKED",COPY_HOLD,mapOf("STARTUP" to heldStep()))
    internal fun allPastAtTwentyFive(rows:List<AdAttempt>,reviewed:Set<String>,date:String,
        sameDayOfficialCap:Boolean,nativeCounter:Int?,noLiveConflict:Boolean)=
        sameDayOfficialCap&&nativeCounter==DAILY_AD_LIMIT&&noLiveConflict&&rows.all{it.terminal}&&
            OfficialAdQuota.isPastUnresolvedPositions(rows,reviewed,date,DAILY_AD_LIMIT)

    internal fun unresolvedMayOwnCopy(a:AdAttempt?)=
        a!=null&&!a.rewardConfirmed&&a.dispatchPhase in setOf("ARMED","DISPATCHED")&&
            (!a.terminal||a.state==AdState.UNCONFIRMED)

    internal suspend fun exactTabRoundTrip(veto:CopyVeto,live:()->Boolean,adsSelected:()->Boolean,stepsSelected:()->Boolean,
        toSteps:()->Boolean,toAds:()->Boolean,pause:suspend(Long)->Unit):Boolean {
        fun ready()=veto.clear()&&live()
        if(!ready()||!adsSelected()||!veto.action(toSteps))return false
        repeat(10){
            pause(500L)
            if(!ready())return false
            if(stepsSelected()){
                if(adsSelected()||!ready())return false
                pause(250L)
                if(!ready()||adsSelected()||!stepsSelected()||!veto.action(toAds))return false
                pause(1500L)
                return ready()&&adsSelected()&&!stepsSelected()
            }
        }
        return false
    }
    internal fun uncreditedPosition(row:AdAttempt,finishedAt:Long,after:Int):AdAttempt? =
        row.copy(state=AdState.UNCONFIRMED,finishedAt=finishedAt,officialAfter=after,
            failureReason=ADVANCED,evidence="accepted_native_departure_and_refreshed_official_position_no_receipt")
            .takeIf{!row.terminal&&OfficialAdQuota.hasBoundUnattributedPosition(it)}

    internal fun waiting(r:RoutineStepResult):Boolean=r.blockedReason==COPY_HOLD||r.detail==COPY_HOLD
    internal fun waiting(r:RoutineOutcome):Boolean=r.steps.values.any{result->waiting(result)}

    internal fun preservesOriginal(row:AdAttempt,proofDay:String,attempt:AdAttempt,controller:String,after:Int):Boolean{
        if(row.terminal||row.date!=proofDay||row.date!=attempt.date||row.runId!=attempt.runId||
            row.index!=attempt.index||row.startedAt!=attempt.startedAt||row.officialBefore!=attempt.officialBefore||
            row.officialBinding!=attempt.officialBinding||row.officialBefore !in 0 until DAILY_AD_LIMIT||
            after!=row.officialBefore+1||row.dispatchPhase!="DISPATCHED"||!row.adDepartureObserved||
            row.completed||row.rewardConfirmed||row.dispatchArmedAt<row.startedAt||
            row.dispatchCompletedAt<row.dispatchArmedAt||!OfficialAdQuota.exactNativeBinding(row,requireController=true))
            return false
        return runCatching{org.json.JSONObject(row.officialBinding).getString("controllerRun")==controller}.getOrDefault(false)
    }
}
