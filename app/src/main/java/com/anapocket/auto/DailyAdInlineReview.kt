package com.anapocket.auto

/** One phase-local wait and reuse of the existing durable review; never dispatch or free a slot itself. */
internal object DailyAdInlineReview {
    /** Immutable native window; the same port retains the controller's original ownership token and business scope. */
    data class Continuation(val port:DailyAdInlineNativePort,val frame:DailyAdInlineNavigation.Frame) {
        fun fresh():DailyAdInlineNavigation.Frame?=port.read()?.takeIf{sameWindow(frame,it)}
        fun watching(count:Int):DailyAdInlineNavigation.Frame?=fresh()?.takeIf{it.count==count&&port.canWatch(it)}
    }
    fun sameWindow(proof:DailyAdInlineNavigation.Frame,current:DailyAdInlineNavigation.Frame?)=
        proof.page==DailyAdInlineNavigation.Page.ADS&&current?.page==proof.page&&current.window==proof.window

    suspend fun run(waitAge:Long,clock:()->Long,pause:suspend (Long)->Unit,live:()->Boolean,
        stillSameAndSafe:()->Boolean,review:suspend ()->Boolean,settled:suspend ()->Int?):Int? {
        val entered=clock()
        while(live()){
            val elapsed=clock()-entered
            if(elapsed<0)return null
            if(elapsed>=waitAge)break
            pause(minOf(1000L,waitAge-elapsed))
        }
        if(!live()||!stillSameAndSafe()||!review()||!live())return null
        return settled()
    }
    /** Derive the exception result from the persisted row, never the initial RESERVED snapshot. */
    fun interrupted(original:AdAttempt,persisted:AdAttempt,date:String,finished:Long,cause:String):AdAttempt? {
        if(original.date!=date||persisted.date!=date||persisted.terminal||
            OfficialLoadFailurePolicy.key(original)!=OfficialLoadFailurePolicy.key(persisted))return null
        val neverArmed=persisted.dispatchPhase=="RESERVED"&&persisted.dispatchArmedAt==0L&&
            persisted.dispatchCompletedAt==0L&&!persisted.adDepartureObserved&&!persisted.rewardConfirmed&&
            !persisted.completed&&persisted.officialBefore in 0 until DAILY_AD_LIMIT&&
            original.officialBefore==persisted.officialBefore
        return persisted.copy(state=AdState.UNCONFIRMED,finishedAt=finished,completed=false,
            failureReason=if(neverArmed)"process_interrupted" else cause,
            evidence=if(neverArmed)"inline_continuation_not_armed" else "inline_continuation_interrupted")
    }

    /** Same original daily policy, scoped to the exact durable attempt we reviewed here. */
    fun lateBeforeNext(original:AdAttempt,rows:List<AdAttempt>,reviewed:Set<String>,expected:Int?,
        native:Int,recordedReceipt:Boolean):Boolean {
        val last=rows.lastOrNull()?:return false
        return recordedReceipt&&native in 0 until DAILY_AD_LIMIT&&last.date==original.date&&
            OfficialLoadFailurePolicy.key(last)==OfficialLoadFailurePolicy.key(original)&&
            OfficialLoadFailurePolicy.lateCountBeforeNext(rows,reviewed,expected,native)
    }
}
