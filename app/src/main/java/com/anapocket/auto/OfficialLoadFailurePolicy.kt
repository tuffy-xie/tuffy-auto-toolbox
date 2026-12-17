package com.anapocket.auto

/** Fresh native load-failure proof grants a bounded replacement; original rows remain FAILED. */
object OfficialLoadFailurePolicy {
    /**
     * Reviews per day, each freeing one replacement attempt (so at most 25+[MAX_REVIEWS] starts). 11/19: three daily ads
     * stalled (#3, #11, #17); the third was proven frozen and the counter was unchanged, but the old limit of 2 kept the
     * remaining 11 ads blocked all day. Every review still needs the unchanged official counter; nothing is replayed.
     */
    const val MAX_REVIEWS=4
    fun key(a:AdAttempt)=a.runId+":"+a.index+":"+a.startedAt
    fun failedLoad(a:AdAttempt)=a.terminal&&a.state==AdState.FAILED&&!a.completed&&!a.rewardConfirmed&&
        a.failureReason=="official_error_dialog"&&a.officialBefore in 0..24
    /**
     * A timed-out daily ad with no reward observed. The original row stays UNCONFIRMED; review only frees a new attempt.
     * 11/19 (Gemini review E): a multi-part ad stuck in a later part, or an ad that hit the 300 s absolute cap, is the same
     * kind of timeout; before this only the 95 s whole-ad reason was reviewable and the other two kept ADS blocked all day.
     */
    val BLANK_TIMEOUTS=setOf("ad_timeout_95s","ad_part_timeout_95s","ad_timeout_300s")
    fun blankStall(a:AdAttempt)=a.terminal&&a.state==AdState.UNCONFIRMED&&!a.completed&&!a.rewardConfirmed&&
        a.failureReason in BLANK_TIMEOUTS&&a.dispatchPhase=="DISPATCHED"&&a.adDepartureObserved&&a.officialBefore in 0..24
    /**
     * 11/16 #15 (user-approved): the ad went out, came back to ANA by itself, and no reward was seen. Never replayed and the
     * row stays UNCONFIRMED; only after [QUIET_RETURN_MS] with a closed ad window and an unchanged counter is a new attempt freed.
     */
    fun quietReturn(a:AdAttempt)=a.terminal&&a.state==AdState.UNCONFIRMED&&!a.completed&&!a.rewardConfirmed&&
        a.failureReason=="completion_not_confirmed"&&a.dispatchPhase=="DISPATCHED"&&a.adDepartureObserved&&a.officialBefore in 0..24
    const val QUIET_RETURN_MS=30*60_000L
    /**
     * 11/19 09:57: attempt #28 was reserved and the run then failed before the ARMED fence was written, so no tap was ever
     * sent (the tap only follows a durable ARMED). On restart it is marked process_interrupted and nothing could free it.
     * Same review as the others: closed window, no receipt, and the fresh counter unchanged from its baseline.
     */
    fun undispatched(a:AdAttempt)=a.terminal&&a.state==AdState.UNCONFIRMED&&!a.completed&&!a.rewardConfirmed&&
        a.failureReason=="process_interrupted"&&a.dispatchPhase=="RESERVED"&&a.dispatchArmedAt==0L&&a.dispatchCompletedAt==0L&&
        !a.adDepartureObserved&&a.officialBefore in 0..24
    /**
     * 11/24 #9 and 11/25 #8: ANA's 「報酬を受け取りました」 receipt was seen, but 「今日の視聴済み回数」 never moved
     * (8/25 for 17 hours on 11/24), so one uncounted viewing stopped the remaining 17-18 ads all day. User 11/25 02:3x
     * ("大概率是网络问题,建议重启后继续按照你的方案打开"): restart ANA, read the fresh counter twice; still unchanged, the
     * viewing is recorded as not counted (the row stays UNCONFIRMED, never GAIN) and the next official slot is watched.
     */
    fun receiptUncounted(a:AdAttempt)=a.terminal&&a.state==AdState.UNCONFIRMED&&!a.completed&&a.rewardConfirmed&&
        a.failureReason=="completion_not_confirmed"&&a.dispatchPhase=="DISPATCHED"&&a.adDepartureObserved&&a.officialBefore in 0..24
    /** At most this many uncounted receipts are let through a day; the next one stops the ads as before. */
    const val MAX_UNCOUNTED=2
    const val UNCOUNTED_MIN_AGE_MS=3*60_000L
    fun reviewable(a:AdAttempt)=failedLoad(a)||blankStall(a)||quietReturn(a)||undispatched(a)||receiptUncounted(a)
    fun resolved(a:AdAttempt,reviewed:Set<String>)=
        a.terminal&&a.state==AdState.REWARD_CONFIRMED&&a.completed&&a.rewardConfirmed||reviewable(a)&&key(a) in reviewed
    const val SOURCE_LOAD_FAILURE="native_load_failure_and_fresh_unchanged_counter"
    const val SOURCE_BLANK="timed_out_ad_closed_and_fresh_unchanged_counter"
    const val SOURCE_BLANK_UNPROVEN="timed_out_no_frozen_proof_closed_30min_fresh_unchanged_counter"
    const val SOURCE_QUIET_RETURN="returned_without_receipt_30min_fresh_unchanged_counter"
    const val SOURCE_UNDISPATCHED="reserved_never_armed_fresh_unchanged_counter"
    const val SOURCE_RECEIPT_UNCOUNTED="receipt_seen_ana_restarted_two_fresh_unchanged_counters"
    /**
     * Every written review is re-validated on each read. 11/22 09:21: the 30-minute source added on 11/21 was written but
     * not accepted here, so the first read after the review threw load_review_invalid and stopped the run.
     */
    fun reviewSourceMatches(source:String,row:AdAttempt)=when(source){
        SOURCE_LOAD_FAILURE->failedLoad(row)
        SOURCE_BLANK,SOURCE_BLANK_UNPROVEN->blankStall(row)
        SOURCE_QUIET_RETURN->quietReturn(row)
        SOURCE_UNDISPATCHED->undispatched(row)
        SOURCE_RECEIPT_UNCOUNTED->receiptUncounted(row)
        else->false
    }
    fun mayReview(rows:List<AdAttempt>,date:String,today:String,counter:Int?,nativeProof:Boolean,elapsed:Long,reviewed:Set<String>):Boolean {
        val a=rows.lastOrNull()?:return false
        return date==today&&a.date==date&&nativeProof&&elapsed>=30_000&&reviewed.size<MAX_REVIEWS&&key(a) !in reviewed&&
            failedLoad(a)&&counter==a.officialBefore&&rows.dropLast(1).all{it.date==date&&resolved(it,reviewed)}
    }
}
