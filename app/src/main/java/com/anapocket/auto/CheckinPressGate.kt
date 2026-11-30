package com.anapocket.auto

/** Why a check-in press was or was not sent. Only [DISPATCH] is followed by a tap. */
enum class CheckinPressGate { DISPATCH, STALE_FRAME, ALREADY_RESERVED, SUBMIT_MARK_FAILED }

/**
 * Review R2 (H14 round 2): the last step of a check-in press, after the click's own foreground and pixel-stability check
 * and right before the tap. Pure, so the order of the persistent writes can be tested with synthetic state.
 *
 * - A frame older than [MAX_FRAME_AGE_MS] names a stale target: nothing is reserved and nothing is sent.
 * - The reservation is the persistent per-day guard (CheckinStore): once it exists, every later run, retry or restart
 *   finds it and never presses this task again (the callers record UNCONFIRMED / prior_*_submission_no_replay).
 * - When the reservation was written but marking it submitted failed, the tap is not sent and the reservation stays:
 *   the outcome is unknown-but-unsent, which is kept as UNCONFIRMED and never cleared automatically.
 */
object CheckinPressPolicy {
    const val MAX_FRAME_AGE_MS=10_000L
    suspend fun beforeTap(frameAgeMs:Long,reserve:suspend()->Boolean,markSubmitted:suspend()->Boolean):CheckinPressGate {
        if(frameAgeMs<0||frameAgeMs>MAX_FRAME_AGE_MS)return CheckinPressGate.STALE_FRAME
        if(!reserve())return CheckinPressGate.ALREADY_RESERVED
        return if(markSubmitted())CheckinPressGate.DISPATCH else CheckinPressGate.SUBMIT_MARK_FAILED
    }
    /** The run log line for a press that was not sent; [reachedGate] false means the click refused before this gate. */
    fun skipped(task:String,reachedGate:Boolean,gate:CheckinPressGate?,reservedAfter:Boolean)=
        "CHECKIN_DISPATCH_SKIPPED task=$task reason="+(if(!reachedGate)"foreground_or_pixels_changed_before_gate" else gate?.name?.lowercase()?:"unknown")+
            " reserved=$reservedAfter"
}
