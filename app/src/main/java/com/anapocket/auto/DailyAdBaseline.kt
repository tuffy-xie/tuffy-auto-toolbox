package com.anapocket.auto

/** A freshly reopened official page must settle before reserving another viewing. */
class DailyAdBaseline {
    private var value: Int? = null
    private var since = 0L
    private var samples = 0
    fun observe(now: Long, counter: Int?, entryReady: Boolean): Int? {
        if (!entryReady || counter == null || counter !in 0..25) { value = null; samples = 0; return null }
        if (counter != value) { value = counter; since = now; samples = 1 } else samples++
        return counter.takeIf { samples >= 4 && now - since >= 3000L }
    }
}

/** Temporary evidence for leaving a capped page, never a receipt or permission to start another viewing. */
internal class DailyQuotaProof {
    private var window:Int?=null
    private var verified=false
    fun clear(){window=null;verified=false}
    fun sample(id:Int?):Boolean {
        if(id==null||id<0||(window!=null&&window!=id)){clear();return false}
        window=id
        return true
    }
    fun settled(counter:Int){verified=counter==DAILY_AD_LIMIT&&window!=null}
    fun matches(id:Int?)=verified&&id==window
    fun mayLeave(id:Int?,run:String,date:String,rows:List<AdAttempt>,reviewed:Set<String>):Boolean =
        matches(id)&&rows.all{a->a.date==date&&a.terminal&&
            (OfficialLoadFailurePolicy.resolved(a,reviewed)||
                a.runId!=run&&when(a.dispatchPhase){
                    ""->true
                    "RESERVED"->!a.adDepartureObserved
                    "DISPATCHED"->a.adDepartureObserved
                    else->false
                })}
}

internal enum class DailyAdReceiptReviewCount { QUOTA_ONLY, EXACT_ONE, UNRESOLVED;
    companion object {
        fun fromStableOfficial(fresh:Int,prior:Int):DailyAdReceiptReviewCount=when{
            fresh==DAILY_AD_LIMIT->QUOTA_ONLY
            fresh in 1 until DAILY_AD_LIMIT&&fresh==prior+1->EXACT_ONE
            else->UNRESOLVED
        }
    }
}

internal object DailyAdRoutineStage {
    // The configured batch ending normally is not quota completion or a retryable failure.
    fun state(limitReached:Boolean,stopped:Boolean,blockedReason:String,detail:String,receiptStateSafe:Boolean):String=when{
        stopped||blockedReason.isNotBlank()||!receiptStateSafe->"BLOCKED"
        limitReached->"LIMIT_REACHED"
        detail=="controlled_run_finished"->"PARTIALLY_COMPLETED"
        else->"BLOCKED"
    }
}

/** Only a deliberate NEW run, after a verified fresh official page; never resolve old ambiguous ads. */
object DailyAdCounterRefreshPolicy {
    fun candidate(rows: List<AdAttempt>, runId: String, halt: String): Boolean =
        halt == "counter_jump_ambiguous" && rows.size < DAILY_AD_LIMIT && rows.isNotEmpty() &&
        rows.all { it.terminal && it.runId != runId && it.state in setOf(AdState.UNCONFIRMED, AdState.AD_FINISHED, AdState.REWARD_CONFIRMED) } &&
        rows.last().let { it.state == AdState.UNCONFIRMED && it.failureReason == "counter_jump_ambiguous" &&
            it.officialBefore in 0..23 && it.officialAfter in (it.officialBefore + 2)..25 }

    fun canContinue(rows: List<AdAttempt>, runId: String, halt: String, refreshed: Int?): Boolean {
        val old = rows.filter { it.runId != runId }
        val own = rows.filter { it.runId == runId }
        return refreshed != null && refreshed in 0..24 && candidate(old, runId, halt) &&
            refreshed >= old.last().officialAfter && rows.size < DAILY_AD_LIMIT &&
            own.all { it.terminal && it.state == AdState.REWARD_CONFIRMED && it.completed && it.rewardConfirmed }
    }
}
