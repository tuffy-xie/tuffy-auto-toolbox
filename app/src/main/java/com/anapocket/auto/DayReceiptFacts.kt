package com.anapocket.auto

import android.content.Context
import org.json.JSONObject

/** One parser for local day evidence. A raw count or no-task state is not a paid reward receipt. */
internal object DayReceiptFacts {
    enum class CountSource { UNPROVEN, OFFICIAL_NATIVE, OFFICIAL_SHARED_QUOTA }
    enum class LoginSource(val displayState:String) {
        MISSING(""), NO_PROMPT_OBSERVED("NOT_PRESENT"), VERIFY_NEEDED("UNCONFIRMED"), CONFIRMED_NATIVE_OR_HISTORY("REWARD_CONFIRMED")
    }
    data class Counter(val observed:Int?,val source:CountSource) {
        val official get()=observed.takeIf{source!=CountSource.UNPROVEN}
        val complete get()=official==DAILY_AD_LIMIT
    }

    fun observed(o:JSONObject?):Int?=o?.optInt("watched",-1)?.takeIf{it in 0..DAILY_AD_LIMIT}

    private val nativeSources=setOf(
        "fresh_native_reopened_entry_stable_4samples_3seconds",
        "fresh_native_counter_past_original_position_no_receipt_attributed",
        "new_reserved_ad_fresh_receipt_and_exact_plus_one",
        "same_original_ad_fresh_reward_receipt_and_exact_plus_one_after_recovery",
        "original_durable_receipt_fresh_exact_counter_no_new_start",
        "uncounted_receipt_counted_after_ana_restart_no_new_start",
        "reviewed_uncounted_receipt_counted_late_before_next_start"
    )
    private val sharedQuotaSources=setOf(
        "fresh_native_shared_counter_advance_between_viewings",
        "fresh_native_shared_counter_advance_original_receipt_unattributed",
        "stable_native_daily_quota_cap",
        "standalone_fresh_current_day_cap_without_watch",
        "native_official_aggregate_daily_cap",
        "stable_official_counter_after_unconfirmed_receipt_no_local_credit",
        "new_reserved_ad_own_receipt_plus_prior_reviewed_late_count",
        "own_durable_receipt_fresh_plus_two_prior_reviewed_uncounted_late_count"
    )
    private fun sameDayNativeCounterContext(day:String,o:JSONObject?,count:Int?):Boolean =
        o!=null&&count!=null&&o.opt("watched")==count&&o.optString("date")==day&&
            UnifiedSweepFacts.id(o.optString("runId"),"AD")&&o.optLong("checkedAt")>0&&
            TokyoDate.of(o.getLong("checkedAt"))==day

    fun counter(day:String,o:JSONObject?):Counter {
        val count=observed(o)
        if(!sameDayNativeCounterContext(day,o,count)||o==null)return Counter(count,CountSource.UNPROVEN)
        val source=when(o.optString("source")){
            in nativeSources->CountSource.OFFICIAL_NATIVE
            in sharedQuotaSources->CountSource.OFFICIAL_SHARED_QUOTA
            else->CountSource.UNPROVEN
        }
        return Counter(count,source)
    }
    /** Equal current raw observation cannot erase a prior real same-day cap, or create a cap by itself. */
    internal fun keepProvenCap(day:String,prior:JSONObject?,fresh:JSONObject):Boolean =
        prior!=null&&counter(day,prior).complete&&observed(fresh)==DAILY_AD_LIMIT&&
            sameDayNativeCounterContext(day,fresh,DAILY_AD_LIMIT)&&
            counter(day,fresh).source==CountSource.UNPROVEN&&fresh.optLong("checkedAt")>=prior.optLong("checkedAt")

    internal fun readableCounter(day:String,read:()->JSONObject?)=counter(day,runCatching(read).getOrNull())
    fun counter(c:Context,day:String)=readableCounter(day){OfficialAdStore.observation(c,day)}
    fun login(day:String,row:JSONObject?,state:String=row?.optString("state").orEmpty()):LoginSource {
        if(row==null||state.isBlank())return LoginSource.MISSING
        if(state=="NOT_PRESENT")return if(row.optString("state")==state&&row.optString("date")==day&&
            row.optString("runId").isNotBlank()&&row.optLong("checkedAt")>0&&TokyoDate.of(row.getLong("checkedAt"))==day&&
            row.opt("completed")==false&&row.opt("rewardConfirmed")==false)
            LoginSource.NO_PROMPT_OBSERVED else LoginSource.VERIFY_NEEDED
        val native=row.optString("evidence") in setOf("fresh_foreground_ANA_reward_receipt_after_reserved_login_ad",
            "same_bound_login_fresh_native_reward_receipt_after_blank_return")
        val history=row.optString("evidence")==LoginHistoryPolicy.SOURCE&&row.optInt("historyPoints")>0&&
            row.optLong("historyCheckedAt")>=row.optLong("startedAt")
        return if(state=="REWARD_CONFIRMED"&&row.optString("state")==state&&row.optString("date")==day&&
            row.optString("runId").isNotBlank()&&row.optString("dispatchPhase")=="DISPATCHED"&&(native||history)&&
            row.opt("rewardConfirmed")==true&&row.opt("completed")==true&&row.optLong("startedAt")>0&&
            TokyoDate.of(row.getLong("startedAt"))==day)LoginSource.CONFIRMED_NATIVE_OR_HISTORY else LoginSource.VERIFY_NEEDED
    }
}
