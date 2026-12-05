package com.anapocket.auto

/** What the 「再開する」 loop needs from the device; the acceptance tests replace it (user acceptance 12/06 02:58 item 2). */
interface ResumeTapPort {
    /** Taps already counted for this interrupted attempt, read from the ledger: it survives ANA restarts and routine retries. */
    fun used():Int
    /** ANA's own interrupted-Boost prompt is on screen (waits a bounded time). */
    suspend fun promptShown():Boolean
    /** Counts tap [used]+1 on the ledger BEFORE the tap is sent; false if the ledger row moved. */
    fun consume(used:Int):Boolean
    /** Re-finds 「再開する」 and taps it; false if it was not tapped (the counted tap stays counted). */
    suspend fun tapResume():Boolean
    /** ANA's own panel settled this attempt, or the attempt was resolved otherwise: nothing more to tap. */
    suspend fun resolved():Boolean
    suspend fun restart():Boolean
    /** Sets this card aside for today (ledger), after one more restart and ANA's own close when [restart]. */
    suspend fun setAside(restart:Boolean,why:String)
    fun note(tag:String,detail:String="")
}
enum class ResumeEnd { RESOLVED, SET_ASIDE }
enum class JoinedPromptAction { CLOSE_FOR_SET_ASIDE, RESUME_BOUND, SET_ASIDE }
/**
 * 12/06 02:30 user rule: tap ANA's own 「再開する」 directly, at most [ChallengeRecoveryPolicy.RESUME_TAP_LIMIT] times for one
 * interrupted attempt, restarting ANA between taps; a resolved resume ends at once; at the limit, or whenever the loop
 * cannot go on (prompt gone, count not recorded, restart failed), only this card is set aside and the run continues.
 * The count is persisted before each tap, so a kill between the count and the tap can never yield a sixth tap.
 */
object ResumeTapLoop {
    suspend fun run(p:ResumeTapPort,limit:Int=ChallengeRecoveryPolicy.RESUME_TAP_LIMIT):ResumeEnd {
        while(true){
            val used=p.used()
            if(used>=limit){p.setAside(true,"tap_limit_reached");return ResumeEnd.SET_ASIDE}
            if(!p.promptShown()){p.setAside(false,"prompt_absent");return ResumeEnd.SET_ASIDE}
            if(!p.consume(used)){
                val now=p.used()
                if(now<=used){p.setAside(false,"count_not_recorded");return ResumeEnd.SET_ASIDE}
                p.note("count_moved","used=$used now=$now");continue // another writer counted: re-read, the limit still holds
            }
            if(p.tapResume()&&p.resolved())return ResumeEnd.RESOLVED
            if(used+1>=limit){p.setAside(true,"tap_limit_reached");return ResumeEnd.SET_ASIDE}
            if(!p.restart()){p.setAside(false,"restart_failed");return ResumeEnd.SET_ASIDE}
        }
    }
}

/** A manual restart can observe the same dispatched ad, never reserve a replacement. */
object ChallengeRecoveryPolicy {
    /** Navigation authority only. It grants neither receipt confirmation nor a replacement ad. */
    fun liveRestartNavigation(sameAttempt:Boolean,sameDate:Boolean,liveOwner:Boolean,pending:Int,
        stage:String,elapsedMs:Long,requests:Int):Boolean =
        sameAttempt&&sameDate&&liveOwner&&pending==1&&stage=="REMOVE_ONLY_OBSERVED_ANA_TASK"&&
            elapsedMs in 0L..60_000L&&requests==0
    fun recordedRestartNavigation(bound:Boolean,sameDate:Boolean,pending:Int,stage:String,sameOriginalRun:Boolean,requests:Int,dispatched:Boolean)=
        bound&&sameDate&&pending==1&&sameOriginalRun&&requests==0&&dispatched&&
            stage in setOf("REMOVE_ONLY_OBSERVED_ANA_TASK","REMOVED_AND_RELAUNCHED_REVIEW_REQUIRED")
    /**
     * 12/06 01:54 CAR 80km Boost 3: ANA's own 「広告表示に失敗しました」 dialog came before any ad window, so the attempt never
     * shows a departure. The designed one-time restart (official_ad_display_failed_restart_requested) then meets ANA's
     * interrupted-Boost prompt for that same attempt. This stands in for the departure proof only; it is never a receipt.
     */
    fun recordedLoadFailure(adState:String,reason:String,trigger:String,dispatchPhase:String,initial:Boolean,confirmed:Boolean)=
        adState=="FAILED"&&reason=="official_error_dialog"&&trigger=="official_ad_display_failed_restart_requested"&&
            dispatchPhase=="DISPATCHED"&&!initial&&!confirmed
    /**
     * The same load-failed attempt after its own confirmed task removal: one official resume request, nothing else.
     * The stage is written before the swipe, so it alone never proves the restart (Codex review 12/06 A2).
     */
    fun loadFailureRestart(recorded:Boolean,stage:String,sameOriginalRun:Boolean,requests:Int,removalProved:Boolean)=
        recorded&&sameOriginalRun&&requests==0&&stage=="REMOVE_ONLY_OBSERVED_ANA_TASK"&&removalProved
    /** A confirmed removal belongs to this recovery only if it came after its start and within its 60 s budget. */
    fun removalWithin(recoveryStartedAt:Long,removedAt:Long)=
        recoveryStartedAt>0&&removedAt>=recoveryStartedAt&&removedAt-recoveryStartedAt<=60_000L
    /**
     * After the single resume request of a load-failed attempt, its outcome may still be read (never clicked) from ANA's
     * own Boost panel on a later pass, so a slow panel does not leave it stuck (Codex review 12/06 D3).
     */
    fun loadFailureAwaitingPanel(recorded:Boolean,sameOriginalRun:Boolean,requests:Int)=recorded&&sameOriginalRun&&requests==1
    /** 12/06 02:30 user rule: ANA's own 「再開する」 may be tapped up to five times for one interrupted attempt. */
    const val RESUME_TAP_LIMIT=5
    fun mayTapResume(used:Int)=used in 0 until RESUME_TAP_LIMIT
    /**
     * The interrupted-Boost prompt over an already joined card. A card set aside at its limit may own it, so it is closed
     * first (a 「再開する」 there could be that card's sixth tap); only a prompt over this card's own detail is resumed; any
     * other prompt sets only this card aside.
     */
    fun joinedPromptAction(abandonedToday:Boolean,identityBound:Boolean)=when{
        abandonedToday->JoinedPromptAction.CLOSE_FOR_SET_ASIDE
        identityBound->JoinedPromptAction.RESUME_BOUND
        else->JoinedPromptAction.SET_ASIDE
    }
    /** ANA's negative button on the interrupted-Boost prompt; 「やめる」 was observed on device, the others are its usual wording. */
    fun resumeCloseLabel(label:String)=label.trim() in setOf("やめる","キャンセル","閉じる")
    /** An attempt that already used resume taps may still be read (never clicked) from ANA's own Boost panel. */
    fun resumedAwaitingPanel(requests:Int,abandoned:Boolean)=!abandoned&&requests in 1..RESUME_TAP_LIMIT
    fun officialNoGainReady(elapsedMs:Long,loading:Boolean)=elapsedMs>=15_000&&!loading
    fun blockingOfficialLoading(id:String?,className:String,containsScreenCenter:Boolean)=
        className=="android.widget.ProgressBar"&&id?.endsWith("/boost_bar")!=true&&containsScreenCenter
    /** The native official resume prompt resumes one bound attempt; it is not a new ad entry. */
    fun officialPromptAllowed(taskState:String,adState:String,reason:String,confirmed:Boolean,initial:Boolean,
        index:Int,attempts:Int,pendingCount:Int,sameDate:Boolean,boost:Int,before:Int,expected:Int,
        steps:List<Int>,requests:Int,officialPrompt:Boolean,loadFailureRestart:Boolean=false):Boolean =
        officialPrompt&&sameDate&&pendingCount==1&&!initial&&requests in 0..1&&boost in 0..4&&
            steps.size==5&&steps.all{it>0}&&before>0&&expected==before+steps[boost]&&
            (canResume(taskState,adState,reason,confirmed,index,attempts,true)||
                loadFailureRestart&&requests==0&&!confirmed&&index==attempts&&attempts in 1..7&&taskState=="UNCONFIRMED"&&adState=="FAILED")
    /** The timed-out ad is gone and ANA's own Boost panel matches this attempt: its outcome can be read there, once per task. */
    fun panelMaySettle(taskState:String,adState:String,reason:String,confirmed:Boolean,initial:Boolean,index:Int,attempts:Int,
        pendingCount:Int,sameDate:Boolean,bound:Boolean,dispatchPhase:String,adSurface:Boolean,priorNoGain:Boolean,outcome:String?,
        loadFailureAwaitingPanel:Boolean=false):Boolean =
        !adSurface&&sameDate&&pendingCount==1&&!initial&&bound&&dispatchPhase=="DISPATCHED"&&!priorNoGain&&outcome!=null&&
            (canResume(taskState,adState,reason,confirmed,index,attempts,true)||
                loadFailureAwaitingPanel&&!confirmed&&index==attempts&&attempts in 1..7&&taskState=="UNCONFIRMED"&&adState=="FAILED"||
                // 11/13 CAR 30km: a Pangle end card went to the Play sheet and back; ANA's panel still offered the same Boost.
                panelOnlyFailure(taskState,adState,reason,confirmed,index,attempts))
    /** A finished ad whose return showed no receipt; it is never watched again, only read from ANA's own panel. */
    fun panelOnlyFailure(taskState:String,adState:String,reason:String,confirmed:Boolean,index:Int,attempts:Int):Boolean =
        !confirmed&&index==attempts&&attempts in 1..7&&taskState=="UNCONFIRMED"&&adState=="UNCONFIRMED"&&reason=="completion_not_confirmed"
    /** Only the authenticated debug operator-review path uses this; it never grants a new ad start. */
    fun reviewableFailure(reason: String, initial: Boolean): Boolean = if (initial) reason == "ad_timeout_95s" else
        reason in setOf("ad_timeout_95s", "ad_part_timeout_95s", "ad_timeout_300s", "completion_not_confirmed")
    fun canResume(taskState: String, adState: String, reason: String, confirmed: Boolean,
        index: Int, attempts: Int, observedAd: Boolean): Boolean =
        observedAd && !confirmed && index == attempts && attempts in 1..7 &&
            taskState in setOf("AD_OPENING", "UNCONFIRMED") &&
            (adState in setOf("AD_OPENING", "AD_PLAYING", "AD_CLOSE_AVAILABLE") ||
                adState == "UNCONFIRMED" && reason in setOf("ad_timeout_95s", "ad_part_timeout_95s", "ad_timeout_300s", "process_or_run_interrupted", "user_stopped"))
}
