package com.anapocket.auto

/** What the 「再開する」 loop needs from the device; the acceptance tests replace it (user acceptance 12/06 02:58 item 2). */
interface ResumeTapPort {
    /** Taps already counted for this interrupted attempt, read from the ledger: it survives ANA restarts and routine retries. */
    fun used():Int
    /**
     * Codex review rounds 3–4: another card of today has an interruption that took 「再開する」 taps and is still open (set
     * aside or not), so an anonymous prompt may be that card's: a tap here would be spent on its count, not this one's.
     */
    fun otherOpen():Boolean=false
    /** A stop, a lock or a date change: the loop ends by throwing, never as a set-aside (Codex review round 3). */
    fun stopped():Boolean=false
    /**
     * Codex review A5 (02:30 rule): a tap of this interruption was counted and no ANA restart was recorded after it (a
     * previous entry or run ended between the tap and the restart): ANA is restarted before the next tap.
     */
    fun needsRestart():Boolean=false
    /** ANA's own interrupted-Boost prompt is on screen (waits a bounded time). */
    suspend fun promptShown():Boolean
    /** Counts tap [used]+1 on the ledger BEFORE the tap is sent; false if the ledger row moved. */
    fun consume(used:Int):Boolean
    /** Re-finds 「再開する」 and attempts dispatch. A refused tap stays counted. */
    suspend fun tapResume():ResumeTapResult
    /** ANA's own panel settled this attempt, or the attempt was resolved otherwise: nothing more to tap. */
    suspend fun resolved():Boolean
    /** Restarts ANA; true only when the restart is also recorded on this interruption's account. */
    suspend fun restart():Boolean
    /**
     * Sets this card aside for today (ledger). Only at this interruption's own tap limit ([restart]) is ANA reopened once
     * more and its own close tapped. True when the ledger now records the set-aside.
     */
    suspend fun setAside(restart:Boolean,why:String):Boolean
    fun note(tag:String,detail:String="")
}
/** [SET_ASIDE_NOT_RECORDED]: the set-aside could not be written; the caller reports it by name (Codex review round 3). */
enum class ResumeEnd { RESOLVED, SET_ASIDE, SET_ASIDE_NOT_RECORDED }
enum class ResumeTapResult { SENT, NOT_SENT, REFUSED_FOR_TODAY }
enum class JoinedPromptAction { RESUME_BOUND, SET_ASIDE }
/**
 * 12/06 02:30 user rule: tap ANA's own 「再開する」 directly, at most [ChallengeRecoveryPolicy.RESUME_TAP_LIMIT] times for one
 * interrupted attempt, restarting ANA between taps; a resolved resume ends at once; at the limit, or whenever the loop
 * cannot go on (prompt gone, count not recorded, restart failed, another card's open interruption may own the prompt), only
 * this card is set aside and the run continues. The count is persisted before each tap, so a kill between the count and
 * the tap can never yield a sixth tap. A stop is never recorded as a set-aside.
 */
object ResumeTapLoop {
    suspend fun run(p:ResumeTapPort,limit:Int=ChallengeRecoveryPolicy.RESUME_TAP_LIMIT):ResumeEnd {
        suspend fun aside(restart:Boolean,why:String):ResumeEnd{
            check(!p.stopped()){"official_resume_stopped"}
            return if(p.setAside(restart,why))ResumeEnd.SET_ASIDE else ResumeEnd.SET_ASIDE_NOT_RECORDED
        }
        while(true){
            val used=p.used()
            if(used>=limit)return aside(true,"tap_limit_reached")
            if(p.otherOpen())return aside(false,"prompt_may_belong_to_another_open_interruption")
            // Codex review A5: the restart between two taps is proved on the account, across entries and runs.
            if(p.needsRestart()){
                check(!p.stopped()){"official_resume_stopped"}
                if(!p.restart())return aside(false,"restart_failed")
                p.note("restart_before_next_tap","used=$used")
                continue
            }
            if(!p.promptShown())return aside(false,"prompt_absent")
            if(!p.consume(used)){
                val now=p.used()
                if(now<=used)return aside(false,"count_not_recorded")
                p.note("count_moved","used=$used now=$now");continue // another writer counted: re-read, the limit still holds
            }
            when(p.tapResume()){
                ResumeTapResult.SENT->if(p.resolved())return ResumeEnd.RESOLVED
                ResumeTapResult.REFUSED_FOR_TODAY->return aside(false,"prompt_may_belong_to_another_open_interruption")
                ResumeTapResult.NOT_SENT->Unit
            }
            if(used+1>=limit)return aside(true,"tap_limit_reached")
            if(!p.restart())return aside(false,"restart_failed")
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
     * Codex review rounds 3–4: the interrupted-Boost prompt over an already joined card is a 「再開する」 entry like any other,
     * counted on the row ([used], a conservative per-row-per-day count) and held to the same five. Another card's open
     * interruption may own an anonymous prompt, so then only this card is set aside. The joined row's count is never proof
     * that a prompt is one particular interruption, so it never authorises a close: at the limit it is only set aside.
     */
    /** Codex review A4 (02:30 rule): a second or later joined-detail tap waits for an ANA restart after the previous one. */
    fun joinedNeedsRestart(used:Int,restartedAfter:Int)=used>=1&&restartedAfter<used
    fun joinedPromptAction(otherOpen:Boolean,identityBound:Boolean,used:Int)=
        if(otherOpen||!identityBound||used>=RESUME_TAP_LIMIT)JoinedPromptAction.SET_ASIDE else JoinedPromptAction.RESUME_BOUND
    /**
     * Codex review rounds 4–A5: an interruption that may own ANA's anonymous prompt, so another card never spends taps on it
     * (no split count, never its sixth tap):
     * - its account counted a tap and was not settled or closed at its limit;
     * - its last attempt is unresolved and may have been dispatched (Codex A5: a reservation proved never dispatched, or a
     *   row set aside by the read-only isolation, owns no prompt);
     * - a handed-over reservation or a today 5/5 whose final max dialog was never verified closed ([maxPhase] not ROUTED).
     */
    fun openInterruption(row:org.json.JSONObject,date:String?=null,maxPhase:(org.json.JSONObject)->String? ={null}):Boolean {
        val journalPhase by lazy { maxPhase(row) }
        if(date!=null&&ReserveDay.handedOver(row,date)&&ReserveHandoverMax.oldPromptRuledOut(row,date,journalPhase))return false
        // An account that counted a tap and was neither settled nor closed at its limit (any entry, the Max one included).
        // Codex review B8/A8 (3): a closed account no longer returns early; a today 5/5 whose max is not routed still owns.
        if(ResumeQuota.stored(row)&&ResumeQuota.counted(row)>0&&!ResumeQuota.closedAtLimit(row))return true
        // Codex review A6 (6): this attempt's own account, settled or closed, ends it; older fields never reopen it.
        val ownEnded=ResumeQuota.ended(row)
        // Older builds: a joined card is open from its first counted tap until its own bound panel was seen settled.
        if(!ownEnded&&row.optString("state")=="JOINED"&&row.optInt("joinedPromptResumeRequests")>row.optInt("joinedPromptResumeSettled"))return true
        if(date!=null){
            // Reuse the MAX phase read for this ownership classification.
            if(ReserveDay.handedOver(row,date)&&ReserveDay.mayOwnAnonymousResume(row,date,journalPhase=="ROUTED"))return true
            // Codex review A6 (6): a today 5/5 whose final max dialog was never verified closed, its journal possibly not
            // created yet (a crash before it): open until ROUTED, unless the row itself already records the max as settled.
            if(!ReserveDay.handedOver(row,date)&&row.optBoolean("joined")&&row.optInt("boost")>=5&&!MaxBoostDialogPolicy.closedToday(journalPhase)&&
                (journalPhase!=null||row.optBoolean("maxFinalPending")||row.optString("state") !in setOf("BOOST_MAX_CONFIRMED","BOOST_MAX_OBSERVED")))return true
        }
        // Codex review B8/A8 (2): the attempt that may own the prompt is the account's anchor (a newer attempt only reserved,
        // never dispatched, hides nothing behind it), the same one every entry counts, sends and settles on.
        val last=ResumeQuota.anchor(row)?:return false
        if(last.optBoolean("confirmed")||last.optBoolean("officialNoGain")||InitialRejoinPolicy.resolved(last))return false
        if(last.optBoolean("resumeCloseTapped"))return false
        if(ownEnded)return false
        // Codex review A6 (6): only RESERVED (written before the dispatch was armed) with no departure proves that nothing was
        // dispatched; ARMED is written before the gesture and may have gone out.
        val phase=last.optString("dispatchPhase")
        if(phase=="RESERVED"&&!last.optBoolean("adDepartureObserved"))return false
        // Codex B16 install gate (3): the read-only isolation of a submitted-unknown Boost only lifts the navigation gate; its
        // receipt is still UNKNOWN, so the anonymous prompt may be its own and it stays a possible owner (another card never
        // spends a tap on it). An isolated pending initial join is not a Boost interruption and owns no such prompt.
        if(date!=null&&last.optBoolean("initialJoin")&&PendingInitialJoinStore.isolated(row,date))return false
        return true
    }
    /** The actual old terminal shape is allowed to ask for the same native session, not to start a new ad. */
    fun untappedParked(row:org.json.JSONObject,date:String):Boolean {
        val ads=row.optJSONArray("ads")?:return false
        val ad=ads.optJSONObject(ads.length()-1)?:return false
        return row.optString("date")==date&&!ReserveDay.handedOver(row,date)&&row.optBoolean("joined")&&
            row.optString("state")=="AD_BUDGET_REACHED"&&ad.optInt("index")==ads.length()&&row.optInt("boost") in 0..4&&
            ad.optBoolean("resumeAbandoned")&&ad.optString("resumeAbandonReason")=="prompt_may_belong_to_another_open_interruption"&&
            ad.optString("previousFailure")=="ad_timeout_95s"&&
            ad.optString("state")=="UNCONFIRMED"&&!ad.optBoolean("initialJoin")&&!ad.optBoolean("confirmed")&&
            ad.optString("dispatchPhase")=="DISPATCHED"&&ad.optBoolean("adDepartureObserved")&&
            !ad.optBoolean("officialNoGain")&&!ad.optBoolean("resumeCloseTapped")&&!ad.optBoolean("resumeCloseIntent")&&
            !ResumeQuota.closeIntent(row)&&!ResumeQuota.ownershipUnclear(row)&&
            ResumeQuota.counted(row)==0&&ResumeQuota.sent(row)==0&&ad.optInt("officialPromptResumeRequests")==0&&
            ResumeQuota.attempt(row)==ResumeQuota.attemptOf(ad)
    }

    fun parkedOwnersAllowProbe(owners:List<org.json.JSONObject>,parked:org.json.JSONObject,date:String,
        unassigned:(org.json.JSONObject)->Int):Boolean {
        fun key(row:org.json.JSONObject)=row.optString("key") to ResumeQuota.attempt(row)
        val attempt=ResumeQuota.anchor(parked)?:return false
        val removed=attempt.optString("nativeRecoveryStage") in setOf("REMOVE_ONLY_OBSERVED_ANA_TASK","REMOVED_AND_RELAUNCHED_REVIEW_REQUIRED")&&
            attempt.optString("nativeRecoveryRunId")==attempt.optString("runId")&&
            removalWithin(attempt.optLong("nativeRecoveryStartedAt"),attempt.optLong("nativeRecoveryRemovedAt"))
        return removed&&untappedParked(parked,date)&&unassigned(parked)==0&&
            owners.count{key(it)==key(parked)}==1&&owners.map(::key).distinct().size==owners.size&&
            owners.all{ row ->
                val anchor=ResumeQuota.anchor(row)?:return@all false
                // As in B196, account for every possible original attempt now; read the native participant after reopening.
                row.optString("date")==date&&row.optString("key").isNotBlank()&&anchor.optString("runId").isNotBlank()&&
                    anchor.optInt("index")>0&&anchor.optLong("startedAt")>0&&
                    mayTapResume(ResumeQuota.counted(row)+unassigned(row))&&
                    visibleResumeHasRestartProof(ResumeQuota.counted(row),unassigned(row),ResumeQuota.needsRestart(row),
                        ResumeQuota.view(row).optLong("countedAt"),attempt.optLong("nativeRecoveryRemovedAt"))
            }
    }

    /** No Recents fallback for a visible dialog. An earlier unassigned count has no time proof. */
    fun visibleResumeHasRestartProof(counted:Int,unassigned:Int,restartStillNeeded:Boolean,
        countedAt:Long,removedAt:Long):Boolean =
        unassigned==0&&(counted==0||!restartStillNeeded||countedAt>0&&removedAt>countedAt)

    fun deferredAdvancedOwner(rows:List<org.json.JSONObject>,date:String,
        shown:OfficialChallengeIdentity?)=deferredPanelOwner(rows,date,shown,afterOfficialResume=false)

    /** Let the existing Boost engine run only the next independently offered action after proved NO_GAIN. */
    fun nextAfterOfficialNoGain(row:org.json.JSONObject,date:String,shown:OfficialChallengeIdentity?,labels:List<String>):Boolean {
        val ad=ResumeQuota.anchor(row)?:return false
        val ads=row.optJSONArray("ads")?:return false
        val table=ad.optJSONArray("boostSteps")?.takeIf{it.length()==5}?:return false
        val steps=(0 until table.length()).map{table.optInt(it)}
        return row.optString("date")==date&&row.optString("state")=="JOINED"&&
            ad.optBoolean("officialNoGain")&&ad.optString("state")=="FAILED"&&
            ad.optString("resumeDeferredOutcomeObserved")=="NO_GAIN"&&
            shown?.boostCount==row.optInt("boost")&&OfficialChallengeBinding.matches(row,ad,shown)&&
            JoinedChallengeResumePolicy.matches(true,ad.optInt("index"),ads.length(),row.optInt("boost"),
                row.optInt("offeredReward"),steps,labels)
    }

    enum class ParkedTravelRoute { NEXT_BOOST, FINAL_MAX }
    fun parkedTravelRoute(row:org.json.JSONObject,date:String,shown:OfficialChallengeIdentity?,
        labels:List<String>):ParkedTravelRoute? {
        if(nextAfterOfficialNoGain(row,date,shown,labels))return ParkedTravelRoute.NEXT_BOOST
        val ad=ResumeQuota.anchor(row)?:return null
        val ads=row.optJSONArray("ads")?:return null
        val boost=row.optInt("boost")
        if(row.optString("date")!=date||!row.optBoolean("joined")||ad.optString("resumeDeferredOutcomeObserved")!="ADVANCED"||
            ad.optString("state")!="REWARD_CONFIRMED"||!ad.optBoolean("confirmed")||ad.optInt("index")!=ads.length()||
            shown?.boostCount!=boost||!OfficialChallengeBinding.matches(row,ad,shown))return null
        if(boost==5&&row.optString("state")=="BOOST_MAX_CONFIRMED"&&row.optBoolean("maxFinalPending")&&
            MaxBoostDialogPolicy.hasCopy(labels)&&row.optInt("offeredReward")>0)
            return ParkedTravelRoute.FINAL_MAX
        val table=ad.optJSONArray("boostSteps")?.takeIf{it.length()==5}?:return null
        return if(row.optString("state")=="JOINED"&&JoinedChallengeResumePolicy.matches(true,ad.optInt("index"),
            ads.length(),boost,row.optInt("offeredReward"),(0 until table.length()).map{table.optInt(it)},labels))
            ParkedTravelRoute.NEXT_BOOST else null
    }

    /** An unchanged ordinal is a candidate for stable NO_GAIN review only after an actual official resume. */
    fun deferredPanelOwner(rows:List<org.json.JSONObject>,date:String,shown:OfficialChallengeIdentity?,
        afterOfficialResume:Boolean):org.json.JSONObject? {
        if(shown?.boostCount==null)return null
        return rows.singleOrNull{row->
            val ad=ResumeQuota.anchor(row)?:return@singleOrNull false
            val n=row.optInt("boost")
            untappedParked(row,date)&&(shown.boostCount==n+1||afterOfficialResume&&shown.boostCount==n)&&
                OfficialChallengeBinding.matches(row,ad,shown)
        }
    }


    /** Only a proved dated completion AND return retires the redundant legacy row-state blocker. */
    fun closedListBlockedByRow(row:org.json.JSONObject,date:String,phase:String?):Boolean =
        (ChallengeStore.navigationBlockingAd(row)||row.optString("state") in setOf("UNCONFIRMED","AD_OPENING"))&&
            !ReserveHandoverMax.oldPromptRuledOut(row,date,phase)

    /** Reviewed after a verified clean LIST, never in place of an unknown current interruption. */
    fun legacyOwnerReviewAfterClosedMax(rows:List<org.json.JSONObject>,closed:String,date:String,
        phase:(org.json.JSONObject)->String?):List<org.json.JSONObject> {
        val possible=rows.filter { it.optString("key")!=closed &&
            (openInterruption(it,date,phase)||closedListBlockedByRow(it,date,phase(it))) }
        return possible.takeIf { it.isNotEmpty()&&it.all{row->
            ReserveHandoverMax.needsOwnerRoute(row,date,phase(row))
        }}.orEmpty()
    }

    enum class PostOwnerAuditPage { READY, PARTICIPATING, JOINABLE_OTHER_DAY, UNKNOWN }
    /** Only neutral ANA tabs/date controls: neither a category choice nor a business action. */
    suspend fun returnFromOwnerAudit(page:()->PostOwnerAuditPage,joinable:suspend ()->Boolean,
        today:suspend ()->Boolean):Boolean {
        var current=page()
        if(current==PostOwnerAuditPage.PARTICIPATING){
            if(!joinable())return false
            current=page()
        }
        if(current==PostOwnerAuditPage.JOINABLE_OTHER_DAY){
            if(!today())return false
            current=page()
        }
        return current==PostOwnerAuditPage.READY
    }

    suspend fun persistClosedListWithReview(initialClean:()->Boolean,commit:()->Boolean,
        review:(suspend ()->Boolean)?,reprovedClean:()->Boolean):Boolean {
        if(!initialClean())return false
        if(commit())return true
        if(review==null||!initialClean()||!review()||!reprovedClean())return false
        return commit()
    }

    fun otherOpen(rows:List<org.json.JSONObject>,key:String,date:String?=null,maxPhase:(org.json.JSONObject)->String? ={null})=
        rows.any{it.optString("key")!=key&&openInterruption(it,date,maxPhase)}
    /**
     * Codex review A5: the one card whose open interruption may own ANA's anonymous prompt, or null when none or several.
     * A Max final dialog held by quota hands the prompt to the official recovery only for that sole owner.
     */
    fun soleOpenOwner(rows:List<org.json.JSONObject>,date:String,maxPhase:(org.json.JSONObject)->String? ={null}):String?=
        rows.filter{openInterruption(it,date,maxPhase)}.singleOrNull()?.optString("key")?.takeIf{it.isNotBlank()}
    /** Codex review A5: every 「再開する」 of the row's current interruption, whichever entry sent it (one account). */
    fun rowTaps(row:org.json.JSONObject):Int=ResumeQuota.counted(row)
    /** A card whose interruption used all five taps (its own entries are set aside before any prompt search). */
    fun atResumeLimit(row:org.json.JSONObject):Boolean=ResumeQuota.counted(row)>=RESUME_TAP_LIMIT
    /**
     * Codex review A4: taps that actually went out are recorded one ordinal at a time (a counted tap whose button was gone
     * is not sent); the close needs five distinct sent ordinals. Returns the number of sent taps after adding [ordinal].
     */
    fun addSentOrdinal(ad:org.json.JSONObject,ordinal:Int):Int {
        val a=ad.optJSONArray("officialPromptResumeSentOrdinals")?:org.json.JSONArray().also{ad.put("officialPromptResumeSentOrdinals",it)}
        if(ordinal>0&&(0 until a.length()).none{a.optInt(it)==ordinal})a.put(ordinal)
        ad.put("officialPromptResumeTapsSent",a.length())
        return a.length()
    }
    fun sentTaps(ad:org.json.JSONObject)=ad.optJSONArray("officialPromptResumeSentOrdinals")?.length()?:0
    /**
     * Codex review round 4 (02:30 rule): the last restart and ANA's close belong to this interruption only when its five taps
     * were actually sent (counted is not sent), no other open interruption could own the prompt, and no close was already
     * attempted for it (a crash between the close and its record never closes twice).
     */
    fun mayCloseAtLimit(sent:Int,otherOpen:Boolean,closeIntent:Boolean)=sent>=RESUME_TAP_LIMIT&&!otherOpen&&!closeIntent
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

/**
 * Codex review A5 (02:30 rule): one account per interruption, kept on the challenge row next to (never inside) its `ads`,
 * so the Max binding digest of `ads` is unchanged. The interruption is the row's last attempt and the generation after a
 * settled resume (a resolved resume ends that interruption; a later prompt is a new one). Every entry (official loop,
 * joined detail, Max final dialog) counts, sends, restarts and closes on this same account, inside the ledger's own
 * transaction (the lock [AutoAccessibilityService.requestStop] also takes). A missing account is seeded from the older
 * per-entry fields, so counts written by earlier builds still hold.
 */
object ResumeQuota {
    const val FIELD="resumeQuota"
    /**
     * Codex review A7 (1): the interruption's attempt is the last one that may have gone out. A newer attempt only reserved
     * (RESERVED, no departure: proved never dispatched) owns no prompt and never opens a fresh account, so an old prompt
     * still on screen after it keeps counting on the old account (never a sixth tap, never a tap without the restart).
     */
    fun anchor(row:org.json.JSONObject)=last(row)
    /** Codex review A8 (2): the identity of one attempt, the same string [attempt] gives for the account's anchor. */
    fun attemptOf(ad:org.json.JSONObject)=ad.optString("runId")+"|"+ad.optInt("index")+"|"+ad.optLong("startedAt")
    private fun last(row:org.json.JSONObject):org.json.JSONObject?{
        val ads=row.optJSONArray("ads")?:return null
        for(i in ads.length()-1 downTo 0){val a=ads.optJSONObject(i)?:continue
            if(a.optString("dispatchPhase")=="RESERVED"&&!a.optBoolean("adDepartureObserved"))continue
            return a}
        return null
    }
    fun attempt(row:org.json.JSONObject):String=last(row)?.let{attemptOf(it)}?:"row"
    /**
     * Codex review B10–B14 (P0, ARMED new anchor): the newest attempt is ARMED (its gesture may or may not have gone out) and
     * its ad never left the page, while an older attempt of this row already used resume taps. A prompt on screen may then
     * still be the older one: whose it is cannot be told, so no tap is counted and no close is made on either account
     * (the callers hold the card for review). A newest attempt that was dispatched, or whose ad was seen, owns the prompt.
     */
    fun ownershipUnclear(row:org.json.JSONObject):Boolean{
        val ads=row.optJSONArray("ads")?:return false
        val a=last(row)?:return false
        // Codex B15 install gate (1): DISPATCHED only says the gesture completed, not that ANA opened B's ad; without the ad
        // seen leave, ARMED and DISPATCHED are alike (a phase missing from an older row is treated the same: only RESERVED,
        // skipped by [last], proves nothing went out).
        if(a.optBoolean("adDepartureObserved")||a.optBoolean("confirmed"))return false
        // Only one attempt on the row: nothing older could own the prompt.
        val idx=a.optInt("index")
        if((0 until ads.length()).mapNotNull{ads.optJSONObject(it)}.none{it.optInt("index")<idx})return false
        val acc=row.optJSONObject(FIELD)
        if(acc!=null&&acc.optString("attempt")!=attemptOf(a)&&acc.optInt("counted")>=1&&!acc.optBoolean("closeConfirmed"))return true
        // Accounts written by earlier builds: any older attempt with a counted official tap, or unsettled joined taps.
        val olderTapped=(0 until ads.length()).mapNotNull{ads.optJSONObject(it)}.any{it.optInt("index")<idx&&it.optInt("officialPromptResumeRequests")>=1}
        return olderTapped||row.optInt("joinedPromptResumeRequests")>row.optInt("joinedPromptResumeSettled")
    }
    private fun fresh(row:org.json.JSONObject,gen:Int,seed:Boolean):org.json.JSONObject {
        val a=last(row)
        val legacyJoined=if(seed)(row.optInt("joinedPromptResumeRequests")-row.optInt("joinedPromptResumeSettled")).coerceAtLeast(0) else 0
        val counted=(if(seed)a?.optInt("officialPromptResumeRequests")?:0 else 0)+legacyJoined
        val sent=org.json.JSONArray()
        if(seed)a?.optJSONArray("officialPromptResumeSentOrdinals")?.let{s->for(i in 0 until s.length())if(s.optInt(i) in 1..counted)sent.put(s.optInt(i))}
        return org.json.JSONObject().put("attempt",attempt(row)).put("gen",gen).put("counted",counted).put("sent",sent)
            .put("restartedAfter",0).put("closeIntent",seed&&a?.optBoolean("resumeCloseIntent")==true)
    }
    /** The current interruption's account (a new one is not stored until a mutation below writes it). */
    fun view(row:org.json.JSONObject):org.json.JSONObject {
        val acc=row.optJSONObject(FIELD)
        if(acc==null)return fresh(row,0,true)
        if(acc.optString("attempt")!=attempt(row))return fresh(row,acc.optInt("gen")+1,true)
        // Codex review B8/A8 (P0): settling an attempt's result never reopens its quota. A prompt seen again for the same
        // attempt (the old one re-shown after a read-only settle) keeps counting on the same account: never a sixth tap,
        // never a tap without the restart. Only a new attempt that may have gone out starts a new account.
        return acc
    }
    /** This interruption's own account is on the row (written by this build, same attempt, not settled). */
    fun stored(row:org.json.JSONObject)=row.optJSONObject(FIELD)?.let{it.optString("attempt")==attempt(row)&&!it.optBoolean("settled")}==true
    /** Codex review A6 (6): this attempt's account was settled (its resume verified) or closed at its limit. */
    fun ended(row:org.json.JSONObject)=row.optJSONObject(FIELD)?.let{it.optString("attempt")==attempt(row)&&
        (it.optBoolean("settled")||it.optBoolean("closeConfirmed"))}==true
    fun counted(row:org.json.JSONObject)=view(row).optInt("counted")
    fun sent(row:org.json.JSONObject)=view(row).optJSONArray("sent")?.length()?:0
    fun needsRestart(row:org.json.JSONObject)=view(row).let{it.optInt("counted")>=1&&it.optInt("restartedAfter")<it.optInt("counted")}
    fun closeIntent(row:org.json.JSONObject)=view(row).optBoolean("closeIntent")
    /** Its five sent taps were followed by its own verified close: the prompt is gone, it owns nothing any more. */
    fun closedAtLimit(row:org.json.JSONObject)=view(row).optBoolean("closeConfirmed")
    /**
     * Counts tap [expected]+1 (call inside the ledger transaction, before the tap). Refused when stopped, when the count
     * moved, at the limit, or when a previous tap of this interruption was not followed by a recorded ANA restart.
     */
    fun consume(row:org.json.JSONObject,expected:Int,stopped:Boolean,now:Long=System.currentTimeMillis()):Int? {
        if(ownershipUnclear(row))return null
        val v=view(row)
        val counted=v.optInt("counted")
        if(stopped||counted!=expected||counted>=ChallengeRecoveryPolicy.RESUME_TAP_LIMIT)return null
        if(counted>=1&&v.optInt("restartedAfter")<counted)return null
        // A tap on a settled account reopens it (the interruption is live again), on the same count.
        v.remove("settled")
        v.put("counted",counted+1).put("countedAt",now);row.put(FIELD,v)
        return counted+1
    }
    /** Records that the tap with [ordinal] actually went out; returns the number of distinct sent taps. */
    fun markSent(row:org.json.JSONObject,ordinal:Int):Int {
        // Codex B15 install gate (1): while ownership is unclear nothing is written (writing would replace the older
        // attempt's account with the new attempt's zero one and so end the ambiguity by itself).
        if(ownershipUnclear(row))return view(row).optJSONArray("sent")?.length()?:0
        val v=view(row);val s=v.optJSONArray("sent")?:org.json.JSONArray().also{v.put("sent",it)}
        if(ordinal in 1..v.optInt("counted")&&(0 until s.length()).none{s.optInt(it)==ordinal})s.put(ordinal)
        row.put(FIELD,v);return s.length()
    }
    /** An ANA restart after the last counted tap (inside the ledger transaction). */
    fun markRestarted(row:org.json.JSONObject,stopped:Boolean,covers:Int=view(row).optInt("counted")):Boolean {
        if(stopped||ownershipUnclear(row))return false
        // Codex review A6 (2): the restart covers the taps counted before it began ([covers]), never one counted meanwhile.
        val v=view(row);v.put("restartedAfter",maxOf(v.optInt("restartedAfter"),minOf(covers,v.optInt("counted"))));row.put(FIELD,v);return true
    }
    /** The single close of this interruption: only after five sent taps, never twice, never after a stop. */
    fun markCloseIntent(row:org.json.JSONObject,stopped:Boolean,otherOpen:Boolean):Boolean {
        if(ownershipUnclear(row))return false
        val v=view(row)
        if(!ChallengeRecoveryPolicy.mayCloseAtLimit(v.optJSONArray("sent")?.length()?:0,otherOpen,v.optBoolean("closeIntent"))||stopped)return false
        v.put("closeIntent",true).put("closeIntentAt",System.currentTimeMillis());row.put(FIELD,v);return true
    }
    fun markClosed(row:org.json.JSONObject){if(ownershipUnclear(row))return;val v=view(row);v.put("closeConfirmed",true);row.put(FIELD,v)}
    /** A resolved resume ends this interruption; a later prompt on the same attempt starts a new account. */
    fun settle(row:org.json.JSONObject){if(ownershipUnclear(row))return;val v=view(row);if(v.optInt("counted")>0){v.put("settled",true).put("settledAt",System.currentTimeMillis());row.put(FIELD,v)}}
}

/**
 * Codex review A4: cards set aside at the 再開 limit (or for a lost prompt) whose set-aside could not be written. Held for
 * the life of this process and day by every caller (recovery branches, Boost, navigation gates), so one card's write
 * failure never stops independent work; after a process restart the unresolved ledger row is the conservative fallback.
 */
object ResumeSetAsideMemory {
    private val keys=java.util.concurrent.ConcurrentHashMap<String,MutableSet<String>>()
    fun add(date:String,key:String){keys.getOrPut(date){java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap())}.add(key)}
    fun has(date:String,key:String)=keys[date]?.contains(key)==true
    fun clear(){keys.clear()}
}
