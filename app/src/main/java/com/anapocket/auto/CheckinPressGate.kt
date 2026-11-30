package com.anapocket.auto

/** Why a check-in press was or was not sent. Only [DISPATCH] is followed by a tap. */
enum class CheckinPressGate { DISPATCH, STALE_FRAME, ALREADY_RESERVED, SUBMIT_MARK_FAILED }

/** Review R3: what one wired press did. [sent] is true only when the tap went out after the gate said DISPATCH. */
data class CheckinPressResult(val sent:Boolean,val gate:CheckinPressGate?){
    /** The reason the caller stops on, or null when the tap was sent. */
    fun stop(changed:String,already:String="already_reserved"):String?=when{
        sent->null
        gate==CheckinPressGate.ALREADY_RESERVED->already
        gate==CheckinPressGate.SUBMIT_MARK_FAILED->"submitted_mark_failed_not_sent"
        else->changed
    }
}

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
    /**
     * Review R3 (runtime wiring): the whole press exactly as CheckinController wires it, behind ports, so the JVM tests run
     * the same code the device runs. [click] is CheckinUi.click: foreground and pixel check, then its pre-dispatch step,
     * then the tap only when that step returned true. The frame age is read inside the pre-dispatch step (after the
     * click's own 350 ms wait and fresh screenshot), not when the target was found.
     *
     * Exceptions from [reserve] or [markSubmitted] (a failed commit) propagate before any tap. A click port that reports a
     * tap without this gate having said DISPATCH is a wiring fault: it is raised, never recorded as a normal press.
     */
    suspend fun press(task:String,click:suspend(suspend()->Boolean)->Boolean,frameAgeMs:()->Long,
                      reserve:suspend()->Boolean,markSubmitted:suspend()->Boolean,reservedAfter:()->Boolean,log:(String)->Unit):CheckinPressResult {
        var gate:CheckinPressGate?=null
        val clicked=click{beforeTap(frameAgeMs(),reserve,markSubmitted).also{gate=it}==CheckinPressGate.DISPATCH}
        check(!clicked||gate==CheckinPressGate.DISPATCH){"press_sent_without_gate"}
        if(!clicked)log(skipped(task,gate!=null,gate,reservedAfter()))
        return CheckinPressResult(clicked,gate)
    }
}

/** Review R3 (consistency): every field a check-in reservation writes, applied to the row before its ONE commit. */
object CheckinReservation {
    fun entryFields(run:String)=linkedMapOf<String,Any>("reserved" to true,"phase" to "ENTRY_RESERVED","entryRunId" to run)
}

/**
 * Review R3 (ambiguous targets): what may be pressed is named only when it is exactly one thing. Two candidates name no
 * target at all; reading (presence, done states) keeps its own finders.
 */
object CheckinTargetPolicy {
    /** Exactly one candidate line, otherwise none. */
    fun line(lines:List<CheckinLine>,match:(CheckinLine)->Boolean)=lines.filter(match).singleOrNull()
    /**
     * Accessibility matches for one label or view id. Several nodes at the same place (an image inside its own button,
     * a text and its content description) are one control; two places are two controls and name none.
     */
    fun control(found:List<CheckinLine>,slack:Int=24):CheckinLine?{
        val first=found.firstOrNull()?:return null
        return if(found.all{Math.abs(it.x-first.x)<=slack&&Math.abs(it.y-first.y)<=slack})first else null
    }
}
