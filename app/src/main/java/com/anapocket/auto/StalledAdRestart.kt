package com.anapocket.auto

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** Normal, observed HyperOS app-info controls. No shell, clearing data, or ledger rewriting. */
object StalledAdRestart {
    private const val PKG=StartupPolicy.ANA
    private data class Bound(val key:String,val date:String,val stage:String,val state:String,val reason:String,val startedAt:Long,
        val confirmed:Boolean,val reviewed:Boolean=false,val incident:String?=null)
    private fun prefs(c:Context)=c.getSharedPreferences("ana_stalled_restart_v1",Context.MODE_PRIVATE)
    private const val REVIEW_AREA="adStallReview"
    private fun challengeKey(date:String,key:String,ad:JSONObject)="CHALLENGE|"+date+"|"+key+"|"+ResumeQuota.attemptOf(ad)
    /** Ephemeral, never reconstructed from a terminal row after the owning watch has exited. */
    internal data class WatchSdk(val window:Int,val activity:String,val generation:Long,val safety:Long) {
        fun current(svc:AutoAccessibilityService)=AdSdkWindows.contains(activity)&&
            AutoAccessibilityService.foregroundStamp==Triple(activity,PKG,window)&&
            AutoAccessibilityService.foregroundActivity==activity&&generation==DetailEvents.generation()&&
            safety==AccountSafetyStore.changeSerial&&GridOriginalFront.clear(svc,window)
        fun digest(progress:String)="$window:$activity:$generation:$safety:$progress"
    }
    internal data class RewardStall(val sdk:WatchSdk,val control:AdCloseControl,val attemptedAt:Long)
    internal data class WatchEvidence(val sdk:WatchSdk,val tree:String) {
        private fun prefix()=sdk.digest("$tree:")
        fun digest(progress:String)=prefix()+progress
        fun ownsDigest(digest:String)=digest.startsWith(prefix())&&digest.length>prefix().length
    }
    internal fun watchSdk(svc:AutoAccessibilityService):WatchSdk? {
        val (activity,pkg,window)=AutoAccessibilityService.foregroundStamp
        if(pkg!=PKG||window<0)return null
        return WatchSdk(window,activity,DetailEvents.generation(),AccountSafetyStore.changeSerial).takeIf{it.current(svc)}
    }
    fun dailyKey(date:String,a:AdAttempt)="DAILY|"+date+"|"+a.runId+"|"+a.index+"|"+a.startedAt
    private fun reviewed(c:Context,date:String,key:String)=ReliableLedger.read(c,REVIEW_AREA,date,key){null}!=null
    /** A verified no-progress review exists for this daily attempt (used by the blank-ad review, R4). */
    fun dailyStallReviewed(c:Context,date:String,a:AdAttempt)=reviewed(c,date,dailyKey(date,a))
    /**
     * One read-only no-progress review for every destructive ad restart (R3). Segment timeouts need it; a review
     * already recorded for this attempt is reused. Canvas sample first, node-tree digest otherwise. Progress or no
     * evidence within the window refuses the restart; the original UNKNOWN stays and the bounded retry decides later.
     */
    private suspend fun stallVerified(svc:AutoAccessibilityService,date:String,run:String,b:Bound,live:()->Boolean,
        forceQuietReview:Boolean=false,ownedProbe:(suspend (Boolean)->String?)?=null,rememberQuiet:((String)->Unit)?=null):Boolean {
        if(!forceQuietReview&&!StalledAdRestartPolicy.needsStallReview(b.reason))return true
        if(b.reviewed){Logger.i("ADSTALL","run=$run bound="+b.key+" existing_review_reused");return true}
        val now0=System.currentTimeMillis()
        if(!forceQuietReview&&live()&&StalledAdRestartPolicy.pastAbsoluteCap(b.startedAt,now0,AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity))){
            ReliableLedger.put(svc,REVIEW_AREA,date,b.key,JSONObject().put("identity",b.key).put("stage",b.stage).put("controllerRun",run)
                .put("quietMs",0).put("openMs",now0-b.startedAt).put("kind","absolute_cap_open_window")
                .put("deviceTime",TokyoDate.time()).put("noRewardInferred",true).toString())
            Logger.w("ADSTALL","run=$run bound="+b.key+" absolute_cap_exceeded openMs="+(now0-b.startedAt)+"; no frozen proof needed")
            return true
        }
        val driver=AdUiClose(svc);val tracker=StallQuietTracker()
        val end=SystemClock.elapsedRealtime()+StalledAdRestartPolicy.REVIEW_WINDOW_MS
        while(SystemClock.elapsedRealtime()<end){
            if(!live())return false
            if(!AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity)){Logger.i("ADSTALL","run=$run bound="+b.key+" ad_window_left_during_review; no restart");return false}
            val key=if(ownedProbe!=null)ownedProbe(false)
                else (if(driver.isStallReviewSurface())driver.stallProgressKey() else null)?:driver.stallTreeKey()
            val now=SystemClock.elapsedRealtime()
            if(tracker.observe(now,key)&&live()){
                rememberQuiet?.invoke(checkNotNull(key))
                ReliableLedger.put(svc,REVIEW_AREA,date,b.key,JSONObject().put("identity",b.key).put("stage",b.stage).put("controllerRun",run)
                    .put("quietMs",tracker.quiet(now)).put("kind",if(key!!.startsWith("tree:"))"node_tree" else "canvas_sample")
                    .put("deviceTime",TokyoDate.time()).put("noRewardInferred",true).toString())
                Logger.w("ADSTALL","run=$run bound="+b.key+" verified_no_progress quietMs="+tracker.quiet(now))
                return true
            }
            delay(1500L)
        }
        Logger.w("ADSTALL","run=$run bound="+b.key+" restart_refused review="+tracker.outcome()+"; original UNKNOWN kept")
        return false
    }
    private fun bound(c:Context,date:String,stage:String):Bound? = when(stage){
        "HOME" -> Bound("HOME|"+date+"|"+AutoAccessibilityService.currentRunId,date,stage,"NAVIGATION_STALLED","home_navigation_stalled",System.currentTimeMillis(),false)
        "STARTUP" -> LoginBonusStore.read(c,date)?.takeIf{it.optBoolean("adDepartureObserved")}?.let{
            val original=FaultStore.recoveryId(it.optString("runId"),"login",it.optString("startedAt"))
            Bound("LOGIN|"+date+"|"+it.optString("runId")+"|"+it.optLong("startedAt"),it.optString("date"),stage,it.optString("state"),it.optString("reason"),it.optLong("startedAt"),it.optBoolean("rewardConfirmed")||it.optBoolean("completed"),incident=original)
        }
        "ADS" -> OfficialAdStore.attempts(c,date).lastOrNull()?.takeIf{it.terminal}?.let{
            val key=dailyKey(date,it)
            Bound(key,it.date,stage,it.state.name,it.failureReason,it.startedAt,it.rewardConfirmed||it.completed,reviewed(c,date,key),
                FaultStore.recoveryId(it.runId,"daily_ads",it.index.toString()))
        }
        "MAX_BOOST" -> MaxBoostCompletionStore.pending(c,date)?.takeIf{MaxBoostCompletionStore.valid(c,it)}?.let{v->
            Bound("MAX_BOOST|"+date+"|"+v.key+"|"+v.adRun+"|"+v.adIndex+"|"+v.adStarted,date,stage,"BOOST_MAX_CONFIRMED",
                MaxBoostCompletionStore.read(c,v)?.optString("failure").orEmpty(),v.adStarted,true,
                incident=FaultStore.recoveryId(v.adRun,"challenge",v.key.substringBefore('|')+"_"+v.adIndex))
        }
        "CHALLENGES" -> {
            val a=ChallengeStore.rows(c,date)
            // R5b review: an evening reservation (handed over or still in its pass) is never a today restart candidate.
            val pending=(0 until a.length()).map{a.getJSONObject(it)}.filter{it.optString("state")=="UNCONFIRMED"&&!PendingInitialJoinStore.isolated(it,date)&&
                it.optString("reserveSource")!=ReserveDay.SOURCE}
            pending.singleOrNull()?.let{row->val ads=row.optJSONArray("ads");val ad=ads?.takeIf{it.length()>0}?.optJSONObject(ads.length()-1)
                ad?.takeIf{StalledAdRestartPolicy.genericMayUse(it.optBoolean(StalledAdRestartPolicy.OWNED_WATCH_REVIEW))}
                    ?.let{val key=challengeKey(date,row.optString("key"),it)
                    // The in-flight canvas review (AdInteraction) or an earlier restart review of this same attempt.
                    Bound(key,row.optString("date"),stage,it.optString("state"),it.optString("reason"),it.optLong("startedAt"),it.optBoolean("confirmed"),
                        it.optJSONObject("stallReview")!=null||reviewed(c,date,key),
                        FaultStore.recoveryId(it.optString("runId"),"challenge",row.optString("cat")+"_"+it.optInt("index")))}
            }
        }
        else -> null
    }
    @Synchronized private fun reserve(c:Context,date:String,b:Bound,run:String,removalTry:Int=1):Boolean {
        val p=prefs(c)
        val marker=JSONObject().put("date",date).put("identity",b.key).put("controllerRun",run).put("requestedAt",System.currentTimeMillis()).put("state","REQUESTED").put("reason",b.reason).put("noRewardInferred",true).put("removalTries",removalTry)
        // H14 R4: the supervisor is asked only once the restart's own budget passed, right before its reservation commit.
        return StalledAdRestartPolicy.reserve(p.contains(b.key),p.getInt("count_"+date,0),StalledAdRestartPolicy.OPEN_AD_RESTART_LIMIT){
            AnaRestartSupervision.gate(c,date,TaskSupervisor.ANA_RESTART,run,AnaRestartSupervision.routineProgress(c,date))&&
                p.edit().putString(b.key,marker.toString()).putInt("count_"+date,p.getInt("count_"+date,0)+1).commit()
        }
    }
    // The primary reservation already allows one recovery per attempt. Keep that rail independent of the Today counter.
    @Synchronized private fun reserveOwnedReservation(c:Context,pass:ReserveDay.Pass,b:Bound):Boolean{
        val p=prefs(c)
        return StalledAdRestartPolicy.reserve(p.contains(b.key),0,1){
            p.edit().putString(b.key,JSONObject().put("date",pass.target).put("sourceDay",pass.runDay).put("identity",b.key)
                .put("controllerRun",pass.run).put("requestedAt",System.currentTimeMillis()).put("state","REQUESTED")
                .put("reason",b.reason).put("noRewardInferred",true).put("removalTries",1).toString()).commit()
        }
    }
    /** The second try after a removal that left the ANA task in place; it still counts toward the daily restart limit. */
    @Synchronized private fun reserveAgain(c:Context,date:String,b:Bound,run:String,removalTry:Int):Boolean {
        val p=prefs(c);val prior=p.getString(b.key,null)?.let{JSONObject(it)}?:return false
        if(!StalledAdRestartPolicy.mayRetryDailyRemoval(prior.optString("state"),prior.optInt("removalTries",1)))return false
        val marker=prior.put("controllerRun",run).put("requestedAt",System.currentTimeMillis()).put("state","REQUESTED").put("removalTries",removalTry)
        return StalledAdRestartPolicy.reserve(false,p.getInt("count_"+date,0),StalledAdRestartPolicy.OPEN_AD_RESTART_LIMIT){
            AnaRestartSupervision.gate(c,date,TaskSupervisor.ANA_RESTART,run,AnaRestartSupervision.routineProgress(c,date))&&
                p.edit().putString(b.key,marker.toString()).putInt("count_"+date,p.getInt("count_"+date,0)+1).commit()
        }
    }
    /** A previous claim survives process/update interruptions; it never grants another stop attempt. */
    private fun mark(c:Context,b:Bound,state:String){val p=prefs(c);val o=JSONObject(p.getString(b.key,"{}")!!).put("state",state).put("updatedAt",System.currentTimeMillis());check(p.edit().putString(b.key,o.toString()).commit())}
    fun mayRelaunchLogin(c:Context,date:String):Boolean {
        val b=bound(c,date,"STARTUP")?:return false
        val marker=prefs(c).getString(b.key,null)?.let{JSONObject(it)}?:return false
        return StalledAdRestartPolicy.mayRelaunch(date,b.date,b.state,marker.optString("state"))
    }
    /** The open-ad restart already ran for this exact travel attempt, so ANA's unnamed resume prompt refers to it. */
    fun relaunchedChallenge(c:Context,date:String):Boolean {
        val b=bound(c,date,"CHALLENGES")?:return false
        val marker=prefs(c).getString(b.key,null)?.let{JSONObject(it)}?:return false
        return StalledAdRestartPolicy.mayRelaunch(date,b.date,b.state,marker.optString("state"))
    }
    /**
     * 11/26 02:37 (user rule: a screen that does not go away, restart ANA): a reward ad still open after the 300 s cap.
     * Only over that ad, its own small daily budget; the card is not claimed, viewed again or inferred, it waits for a later run.
     */
    internal suspend fun restartForRewardStuck(svc:AutoAccessibilityService,date:String,run:String,cardKey:String,
        original:RewardStall?,mayNavigate:()->Boolean={true}):Boolean {
        if(!mayNavigate()||original?.sdk?.current(svc)!=true||
            SystemClock.elapsedRealtime()-original.attemptedAt<OpaqueRecoveryPolicy.STALL_QUIET_MS)return false
        val p=prefs(svc);val count="reward_stuck_count_"+date
        val key="REWARD_STUCK|$date|$cardKey|$run|"+original.attemptedAt
        val ui=Ui(svc);ui.refreshCache()
        val overAd=original.sdk.current(svc)
        val login=LoginBonusStore.read(svc,date)?.optString("state")
        if(!overAd||p.contains(key)||!RewardClaimPolicy.stuckRestartAllowed(p.getInt(count,0),RewardClaimPolicy.loginHoldsRestart(login,mayRelaunchLogin(svc,date)))){
            Logger.i("REWARD","run=$run stuck_restart_not_allowed overAd=$overAd today="+p.getInt(count,0)+" login="+login);return false}
        val owner=CheckinRuntime.ownership.owner()
        fun live()=!AutoAccessibilityService.stopRequested&&AutoAccessibilityService.isConnected()&&AutoAccessibilityService.currentRunId==run&&TokyoDate.of()==date&&
            owner!=null&&owner.app=="ANA"&&owner.run==run&&CheckinRuntime.ownership.valid(owner,SystemClock.elapsedRealtime())&&!(svc.getSystemService(Context.KEYGUARD_SERVICE) as android.app.KeyguardManager).isKeyguardLocked&&AccountSafety.authorize(svc,"reward_stuck_restart")&&mayNavigate()
        if(!live()){Logger.w("REWARD","run=$run stuck_restart not_live");return false}
        val driver=AdUiClose(svc)
        fun originalEndCard():Boolean {
            if(!live()||!original.sdk.current(svc))return false
            val x=driver.observeProtectedClose(allowMBridgeWebEndCard=true)?:return false
            val box=driver.controlBounds(x)?:return false
            return x.viewIdResourceName==MBridgePlaybackPolicy.WEB_CLOSE_ID&&
                original.control==AdCloseControl(x.windowId,box.left,box.top,box.right,box.bottom)&&original.sdk.current(svc)&&live()
        }
        val originalTree=driver.stallTreeKey()?:return false
        suspend fun visual(force:Boolean):String? {
            if(!originalEndCard()||driver.stallTreeKey()!=originalTree)return null
            val key=driver.stallProgressKey(forceFresh=force,exactMBridgeEndCard=true)?:return null
            return key.takeIf{originalEndCard()&&driver.stallTreeKey()==originalTree}
        }
        val bound=Bound(key,date,"REWARD","UNCONFIRMED","ad_timeout_300s",System.currentTimeMillis()-300_000L,false)
        var quiet:String?=null
        if(!stallVerified(svc,date,run,bound,::originalEndCard,forceQuietReview=true,ownedProbe=::visual,rememberQuiet={quiet=it}))
            return false
        if(!AnaRestartSupervision.gate(svc,date,TaskSupervisor.REWARD_RESTART,run,AnaRestartSupervision.rewardProgress(svc,date)))return false
        val stamp=System.currentTimeMillis()
        Evidence.write(svc,"reward_stuck_restart_"+run+"_before_"+stamp+".txt","card="+cardKey+";activity="+AutoAccessibilityService.foregroundActivity.take(120)+";JST="+TokyoDate.time()+";ad_open_300s;nothing_claimed\n"+ui.dump())
        // The picture of the end card that was not recognized, for the close recognizer.
        runCatching{Evidence.capture(svc,ui,"reward_stuck_restart_"+run+"_before_"+stamp+".png")}
        val ready=StalledAdRestartPolicy.decideAfterClaim(::originalEndCard,{
            if(p.contains(key)||!RewardClaimPolicy.stuckRestartAllowed(p.getInt(count,0),
                    RewardClaimPolicy.loginHoldsRestart(login,mayRelaunchLogin(svc,date))))false
            else p.edit().putInt(count,p.getInt(count,0)+1).putString(key,"REQUESTED_NO_REPEAT").commit()
        }){
            val at=SystemClock.elapsedRealtime()
            at.takeIf{StalledAdRestartPolicy.sameMeasuredQuiet(quiet,visual(true))&&originalEndCard()}
        }?:return false
        Logger.w("REWARD","run=$run verified owned end-card restart requested; reward unconfirmed")
        return relaunchForReward(svc,run,ui,owner,::live){
            StalledAdRestartPolicy.recentOwnedProbe(ready,SystemClock.elapsedRealtime())&&originalEndCard()
        }
    }
    private suspend fun relaunchForReward(svc:AutoAccessibilityService,run:String,ui:Ui,owner:UiOwnership.Token?,live:()->Boolean,
        originalSdk:()->Boolean):Boolean {
        var removed: (()->Boolean)?=null
        val cleanup=ManagedAppCleanup.run(svc,PKG,{live()},{block->live()&&owner!=null&&CheckinRuntime.ownership.action(owner,SystemClock.elapsedRealtime(),false){if(live())block()}},
            foregroundOnly=true,originalBeforeRecents=originalSdk,strictAdRecovery=true,rememberRemoval={removed=it})
        if(!cleanup.optBoolean("recentTaskRemoved")||removed==null){Logger.w("REWARD","run=$run ana_task_removal_not_confirmed");return false}
        delay(1500L)
        var launched=false
        if(owner!=null&&live())CheckinRuntime.ownership.action(owner,SystemClock.elapsedRealtime(),false){
            if(live()&&removed?.invoke()==true&&live())launched=ui.launchApp(PKG)
        }
        if(!launched)return false
        for(i in 0 until 50){delay(400);ui.refreshCache();if(ui.currentPackage()==PKG&&!AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity)){Logger.i("REWARD","run=$run ana_relaunched");return true}}
        Logger.w("REWARD","run=$run ana_relaunch_not_observed");return false
    }
    private fun uncountedKey(date:String,a:AdAttempt)="UNCOUNTED|"+dailyKey(date,a)
    /** The reservation path checks for competing dispatches without importing or updating today's journals. */
    fun reservationCanOwnForegroundAd(c:Context,day:String,started:Long,inLedger:Boolean=false):Boolean {
        val history=if(inLedger)OfficialAdStore.attemptsInLedger(c,day,readOnly=true) else OfficialAdStore.attempts(c,day,readOnly=true)
        val daily=history.lastOrNull()?.startedAt ?: 0L
        val login=LoginBonusStore.readForDisplay(c,day)?.optLong("startedAt") ?: 0L
        val rows=ReliableLedger.challengesForDisplay(c,day)
        val travel=(0 until rows.length()).any { i ->
            val row=rows.getJSONObject(i)
            if(ReserveDay.handedOver(row,day))false
            else row.optJSONArray("ads")?.let{ it.optJSONObject(it.length()-1) }?.let{
                it.optLong("startedAt")>=started||TravelSelection.unresolvedTravelAd(it)
            }==true
        }
        return started>maxOf(daily,login)&&!travel&&!LimitedVideoHold.active(c,day)
    }

    /** ANA was removed from Recents and reopened for this very uncounted receipt. */
    fun uncountedRelaunched(c:Context,date:String,a:AdAttempt)=
        prefs(c).getString(uncountedKey(date,a),null)?.let{JSONObject(it).optString("state")}=="RELAUNCHED"
    /**
     * 11/25 (user): a daily receipt the official counter never took. ANA is removed from Recents and reopened once for that
     * viewing before its counter is read again. Never over an ad window, an open login or travel ad; no ledger change here.
     */
    internal suspend fun restartForUncountedDaily(svc:AutoAccessibilityService,date:String,run:String,a:AdAttempt,
        copyVeto:DailyNativePosition.CopyVeto=DailyNativePosition.CopyVeto{NativeDailySurface.unverifiedReceiptCopy(svc,Ui(svc))},
        sameDailyPage:()->Boolean):Boolean {
        if(!copyVeto.clear())return false
        val p=prefs(svc);val key=uncountedKey(date,a)
        if(uncountedRelaunched(svc,date,a))return true
        fun loginBlocks():Boolean {
            val login=LoginBonusStore.read(svc,date)
            return RewardClaimPolicy.loginHoldsRestart(login?.optString("state"),mayRelaunchLogin(svc,date))&&
                !OfficialLoadFailurePolicy.loginEndedBeforeReceipt(login,date,a,OfficialAdStore.hasRecordedReceipt(svc,date,a))
        }
        fun mayRemove() = !AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity)&&
            !LimitedVideoHold.active(svc,date)&&!TravelSelection.hasUnresolvedAd(svc,date)&&!loginBlocks()&&sameDailyPage()
        if(p.contains(key)||!mayRemove()){
            Logger.i("ADUNCOUNTED","run=$run restart_not_allowed used="+p.contains(key)+" login="+LoginBonusStore.read(svc,date)?.optString("state"));return false}
        val ui=Ui(svc);val owner=CheckinRuntime.ownership.owner()
        fun live()=!AutoAccessibilityService.stopRequested&&AutoAccessibilityService.isConnected()&&AutoAccessibilityService.currentRunId==run&&TokyoDate.of()==date&&
            owner!=null&&owner.app=="ANA"&&owner.run==run&&CheckinRuntime.ownership.valid(owner,SystemClock.elapsedRealtime())&&!(svc.getSystemService(Context.KEYGUARD_SERVICE) as android.app.KeyguardManager).isKeyguardLocked&&AccountSafety.authorize(svc,"uncounted_daily_restart")&&copyVeto.clear()&&!RewardClaimPolicy.nativeRetained(svc,date)
        if(!live()){Logger.w("ADUNCOUNTED","run=$run not_live");return false}
        if(!AnaRestartSupervision.gate(svc,date,TaskSupervisor.ANA_RESTART,run,AnaRestartSupervision.routineProgress(svc,date)))return false
        ui.refreshCache()
        Evidence.write(svc,"uncounted_restart_"+run+"_before_"+System.currentTimeMillis()+".txt","identity="+dailyKey(date,a)+";before="+a.officialBefore+";JST="+TokyoDate.time()+";receipt_seen_counter_unchanged;no_new_viewing\n"+ui.dump())
        val incident=FaultStore.recoveryId(a.runId,"daily_ads",a.index.toString())
        FaultStore.beforeRecovery(svc,run,"daily_ads",a.index.toString(),incident,"restart")
        if(!live()||!mayRemove())return false
        check(p.edit().putString(key,JSONObject().put("date",date).put("identity",dailyKey(date,a)).put("controllerRun",run).put("state","REQUESTED").put("requestedAt",System.currentTimeMillis()).toString()).commit())
        Logger.w("ADUNCOUNTED","run=$run removing_ana_task for uncounted receipt index="+a.index+" before="+a.officialBefore)
        var openingRecents=true
        val cleanup=ManagedAppCleanup.run(svc,PKG,{live()},{block->
            if(!live()||owner==null||openingRecents&&!mayRemove())false
            else CheckinRuntime.ownership.action(owner,SystemClock.elapsedRealtime(),false){
                if(live()){
                    openingRecents=false
                    block()
                }
            }
        }, foregroundOnly=true)
        val removed=cleanup.optBoolean("recentTaskRemoved")
        FaultStore.recoveryEvent(run,incident,"restart",if(removed)"task_removed" else if(openingRecents)"not_sent" else "recents_sent_removal_unverified")
        if(!removed){Logger.w("ADUNCOUNTED","run=$run task_removal_not_confirmed");return false}
        delay(1500L)
        if(!live()||!ui.launchApp(PKG))return false
        for(i in 0 until 50){delay(400);ui.refreshCache();if(ui.currentPackage()==PKG&&!AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity)){
            check(p.edit().putString(key,JSONObject(p.getString(key,"{}")!!).put("state","RELAUNCHED").put("relaunchedAt",System.currentTimeMillis()).toString()).commit())
            FaultStore.recoveryEvent(run,incident,"relaunch","foreground_observed")
            Logger.i("ADUNCOUNTED","run=$run ana_relaunched");return true}}
        FaultStore.recoveryEvent(run,incident,"relaunch","foreground_not_observed")
        if(live())Notifier.recoveryNeedsReview(svc,incident,"ADS")
        Logger.w("ADUNCOUNTED","run=$run relaunch_not_observed");return false
    }
    /** User-directed for a timed-out daily ad: remove the observed ANA task and reopen. No ledger write, no new viewing. */
    internal suspend fun recoverBlankDaily(svc:AutoAccessibilityService,date:String,run:String,
                                 nativeProof:StalledAdRestartPolicy.NativeLoadingProof?=null,
        copyVeto:DailyNativePosition.CopyVeto=DailyNativePosition.CopyVeto{NativeDailySurface.unverifiedReceiptCopy(svc,Ui(svc))}):Boolean {
        if(!copyVeto.clear())return false
        // Codex B18b gate (1): an unproven limited video join may own the window; it is never removed as a daily ad's.
        if(LimitedVideoHold.active(svc,date)){Logger.i("ADBLANK","run=$run limited_video_hold; daily restart held");return false}
        val rows=OfficialAdStore.attempts(svc,date);val a=rows.lastOrNull()?:return false
        val nativeLoading=StalledAdRestartPolicy.nativeLoadingCandidate(a,System.currentTimeMillis())
        if((!OfficialLoadFailurePolicy.blankStall(a)&&!nativeLoading)||OfficialLoadFailurePolicy.key(a) in OfficialAdStore.reviewedKeys(svc,date)||
            OfficialAdStore.hasRecordedReceipt(svc,date,a))return false
        if(StalledAdRestartPolicy.travelHoldsDailyRestart(a.startedAt,TravelSelection.unresolvedAdTimes(svc,date))){
            Logger.i("ADBLANK","run=$run travel_ad_may_own_window; daily restart held");return false}
        val b=bound(svc,date,"ADS")?:return false
        val prior=prefs(svc).getString(b.key,null)?.let{JSONObject(it)}
        val tries=prior?.optInt("removalTries",1)?:0
        if(prior!=null&&!StalledAdRestartPolicy.mayRetryDailyRemoval(prior.optString("state"),tries))return false
        if(System.currentTimeMillis()-a.startedAt<95_000L)return false
        val ui=Ui(svc);val owner=CheckinRuntime.ownership.owner()
        fun live()=!AutoAccessibilityService.stopRequested&&AutoAccessibilityService.isConnected()&&AutoAccessibilityService.currentRunId==run&&TokyoDate.of()==date&&
            owner!=null&&owner.app=="ANA"&&owner.run==run&&CheckinRuntime.ownership.valid(owner,SystemClock.elapsedRealtime())&&!(svc.getSystemService(Context.KEYGUARD_SERVICE) as android.app.KeyguardManager).isKeyguardLocked&&AccountSafety.authorize(svc,"blank_ad_restart")&&copyVeto.clear()&&!RewardClaimPolicy.nativeRetained(svc,date)
        if(!live()){Logger.w("ADBLANK","run=$run not_live");return false}
        ui.refreshCache()
        fun sdkWindow()=AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity)
        fun originalSurface()=if(!nativeLoading)sdkWindow() else
            b.key==dailyKey(date,a)&&StalledAdRestartPolicy.nativeLoadingCandidate(a,System.currentTimeMillis())&&
                nativeProof?.matches(run,b.key,AdNativeLoadingWindow.find(ui,PKG)?.windowId,SystemClock.elapsedRealtime())==true
        if(nativeLoading&&!originalSurface())return false
        if(!nativeLoading&&!sdkWindow()){
            if(!live()||!copyVeto.action{ui.launchApp(PKG)})return false
            for(i in 0 until 20){delay(400);if(!live())return false;if(sdkWindow())break}
        }
        delay(2500L)
        ui.refreshCache()
        if(!live()||!originalSurface()){Logger.i("ADBLANK","run=$run no_ad_window_to_close activity="+AutoAccessibilityService.foregroundActivity);return false}
        if(!nativeLoading&&!stallVerified(svc,date,run,b,live=::live))return false
        Evidence.write(svc,"blank_restart_"+run+"_before.txt","identity="+b.key+";JST="+TokyoDate.time()+";timed_out_ad_still_open;no_new_viewing;no_reward_inferred\n"+ui.dump())
        val incident=FaultStore.recoveryId(a.runId,"daily_ads",a.index.toString())
        FaultStore.beforeRecovery(svc,run,"daily_ads",a.index.toString(),incident,"restart")
        ui.refreshCache()
        if(!live()||!originalSurface())return false
        val launchStamp=if(nativeLoading)NativeDailyLaunchRecovery.stamp(svc)?:return false else null
        if(!(if(prior==null)reserve(svc,date,b,run,tries+1) else reserveAgain(svc,date,b,run,tries+1)))return false
        Logger.w("ADBLANK","run=$run bound="+b.key+" removing_timed_out_ana_task try="+(tries+1)+"; unknown preserved")
        val cleanup=ManagedAppCleanup.run(svc,PKG,{live()},{block->live()&&owner!=null&&CheckinRuntime.ownership.action(owner,SystemClock.elapsedRealtime(),false){if(live())block()}},
            foregroundOnly=nativeLoading,originalBeforeRecents=if(nativeLoading) ({ui.refreshCache();live()&&originalSurface()}) else null)
        val refusedBeforeCleanup=nativeLoading&&cleanup.optString("removalStage")=="ORIGINAL_SURFACE_OR_RECENTS_NOT_CONFIRMED"
        FaultStore.recoveryEvent(run,incident,"restart",if(cleanup.optBoolean("recentTaskRemoved"))"task_removed"
            else if(refusedBeforeCleanup)"original_or_recents_dispatch_not_confirmed_no_swipe" else "removal_unverified")
        if(!cleanup.optBoolean("recentTaskRemoved")){
            mark(svc,b,if(tries+1<StalledAdRestartPolicy.DAILY_REMOVAL_TRIES)StalledAdRestartPolicy.REMOVAL_NOT_CONFIRMED else "BLOCKED_NO_REPEAT")
            Logger.w("ADBLANK","run=$run task_removal_not_confirmed try="+(tries+1)+" cleanup="+cleanup);return false}
        if(nativeLoading){
            // Only an affirmative, owned removal creates the launch-only ticket. Never upgrade older markers.
            if(launchStamp==null||!NativeDailyLaunchRecovery.recordRemoval(svc,date,a,run,incident,launchStamp))return false
            delay(1500L)
            return NativeDailyLaunchRecovery.resume(svc,date,run,copyVeto=copyVeto)==NativeDailyLaunch.Result.VERIFIED
        }
        mark(svc,b,"BLANK_TASK_REMOVED")
        delay(1500L)
        if(!live()||!copyVeto.action{ui.launchApp(PKG)})return false
        for(i in 0 until 50){delay(400);ui.refreshCache();if(ui.currentPackage()==PKG&&!sdkWindow()&&(!nativeLoading||AdNativeLoadingWindow.find(ui,PKG)==null)){
            mark(svc,b,"BLANK_RELAUNCHED")
            FaultStore.recoveryEvent(run,incident,"relaunch","foreground_observed")
            Logger.i("ADBLANK","run=$run relaunched; official review still required");return true
        }}
        FaultStore.recoveryEvent(run,incident,"relaunch","foreground_not_observed")
        if(live())Notifier.recoveryNeedsReview(svc,incident,"ADS")
        Logger.w("ADBLANK","run=$run relaunch_not_observed");return false
    }
    /** Same already-admitted watch executor; reservation has its own owner/date/cutoff and once accounting. */
    internal suspend fun recoverOwnedChallengeWatch(svc:AutoAccessibilityService,date:String,run:String,key:String,ad:JSONObject,
        owner:UiOwnership.Token,scene:WatchEvidence,quietInWatch:String?,watchLive:()->Boolean,boundStillUnknown:()->Boolean,
        enteredExactCloseStillStuck:()->Boolean,progressProbe:suspend (Boolean)->String?,reservation:ReserveDay.Pass?=null):Boolean {
        val ui=Ui(svc)
        fun sameBusinessDay()=if(reservation==null)ReserveDay.active==null&&AutoAccessibilityService.activeRoutineDay()==date&&TokyoDate.of()==date
            else ReserveDay.active===reservation&&StalledAdRestartPolicy.primaryReservationWatch(reservation,date,TokyoDate.of(),
                TomorrowClock.nowMinute(),AutoAccessibilityService.currentRunId)
        fun live()=watchLive()&&AutoAccessibilityService.instance===svc&&sameBusinessDay()&&
            AutoAccessibilityService.currentRunId==run&&owner.app=="ANA"&&owner.run==run&&
            CheckinRuntime.ownership.valid(owner,SystemClock.elapsedRealtime())&&NativeDailyLaunchRecovery.awakeUnlocked(svc)&&
            !AutoAccessibilityService.stopRequested&&AccountSafetyStore.changeSerial==scene.sdk.safety&&AccountSafetyStore.pending(svc)==null&&
            !RewardClaimPolicy.nativeRetained(svc,reservation?.runDay?:date)
        fun sdk():Boolean {
            if(!live()||!scene.sdk.current(svc))return false
            ui.refreshCache()
            val labels=ui.activeNodes(pkg=PKG,foregroundOnly=true).filter{it.windowId==scene.sdk.window&&it.isVisibleToUser}.map{ui.label(it)}
            return labels.isNotEmpty()&&!AdSignals.limit(labels)&&!AdSignals.error(labels)&&!AdSignals.receipt(labels)&&
                !MBridgePlaybackPolicy.mustWait(labels)&&enteredExactCloseStillStuck()&&scene.sdk.current(svc)&&live()
        }
        val identity=challengeKey(date,key,ad)
        val p=prefs(svc)
        val reason=ad.optString("reason")
        if(!StalledAdRestartPolicy.ownedWatchTimeout(reason,live(),ad.optString("dispatchPhase")=="DISPATCHED"&&
                ad.optLong("dispatchCompletedAt")>0L,ad.optBoolean("adDepartureObserved"),
                ad.optString("state")=="UNCONFIRMED"&&!ad.optBoolean("confirmed")&&ad.optLong("finishedAt")>0L,
                ad.has("nativeRecoveryStartedAt")||ad.has("nativeRecoveryStage")||ad.optInt("nativeRecoveryAttempts")>0)||
            !AccountSafety.authorize(svc,"owned_challenge_stall_restart")||!boundStillUnknown())return false
        val b=Bound(identity,date,"CHALLENGES","UNCONFIRMED",reason,ad.optLong("startedAt"),false,quietInWatch!=null,
            FaultStore.recoveryId(ad.optString("runId"),"challenge",key.substringBefore('|')+"_"+ad.optInt("index")))
        val usedCount=if(reservation==null)p.getInt("count_"+date,0) else 0
        val limit=if(reservation==null)StalledAdRestartPolicy.OPEN_AD_RESTART_LIMIT else 1
        if(!StalledAdRestartPolicy.eligible(date,date,b.stage,b.state,b.reason,b.startedAt,System.currentTimeMillis(),false,
                p.contains(identity),usedCount,live(),sdk(),limit))return false
        var measured=quietInWatch
        if(!stallVerified(svc,date,run,b,::sdk,forceQuietReview=true,ownedProbe=progressProbe,rememberQuiet={measured=it})||
            !boundStillUnknown()||!sdk())return false
        return removeTaskAndRelaunch(svc,date,run,b,ui,owner,live=::live,originalSdk=::sdk,beforeClaim=boundStillUnknown,
            beforeRecovery={
                StalledAdRestartPolicy.sameMeasuredQuiet(measured,progressProbe(true))&&sdk()
            },reservation=reservation)
    }
    /** One attempt per bound ad: remove the ANA task and reopen it. No ledger change, no new viewing, no reward inferred. */
    private suspend fun removeTaskAndRelaunch(svc:AutoAccessibilityService,date:String,run:String,b:Bound,ui:Ui,owner:UiOwnership.Token?,
        live:()->Boolean,originalSdk:(()->Boolean)?=null,beforeClaim:()->Boolean={true},beforeRecovery:suspend ()->Boolean={true},
        reservation:ReserveDay.Pass?=null):Boolean {
        Evidence.write(svc,"open_ad_restart_"+run+"_before.txt","identity="+b.key+";stage="+b.stage+";JST="+TokyoDate.time()+";timed_out_ad_still_open;no_new_viewing;no_reward_inferred\n"+ui.dump())
        val incident=b.incident ?: FaultStore.recoveryId(run,b.stage.lowercase(),"restart")
        FaultStore.beforeRecovery(svc,run,b.stage.lowercase(),"restart",incident,"restart")
        var claimed=false
        val finalProbeAt=StalledAdRestartPolicy.decideAfterClaim({live()&&(originalSdk?.invoke()!=false)},
            {beforeClaim()&&(if(reservation==null)reserve(svc,date,b,run) else reserveOwnedReservation(svc,reservation,b)).also{claimed=it}}){
            Logger.w("ADRESTART","run=$run stage="+b.stage+" bound="+b.key+
                (if(originalSdk==null)" removing_ana_task" else " restart_claimed_pending_final_probe")+"; unknown preserved")
            val started=SystemClock.elapsedRealtime()
            started.takeIf{beforeRecovery()}
        }
        if(finalProbeAt==null){
            if(claimed&&originalSdk!=null)mark(svc,b,"BLOCKED_NO_REPEAT")
            return false
        }
        // A re-render during reservation can't borrow earlier quiet; no write/diagnostic remains before the action.
        fun originalEdge()=originalSdk?.invoke()==true&&
            StalledAdRestartPolicy.recentOwnedProbe(finalProbeAt,SystemClock.elapsedRealtime())
        var opening=originalSdk!=null
        fun action(block:()->Unit):Boolean {
            fun dispatch()=live()&&owner!=null&&CheckinRuntime.ownership.action(owner,SystemClock.elapsedRealtime(),false){if(live())block()}
            if(!opening)return dispatch()
            // Do not take ledger/store locks while holding the UI owner; check the exact saved tail before entering it.
            var accepted=false
            return ChallengeStore.scopedCommit({live()&&beforeClaim()&&originalEdge()}){
                opening=false
                accepted=dispatch()
            }&&accepted
        }
        var verifiedRemoval: (()->Boolean)?=null
        val cleanup=ManagedAppCleanup.run(svc,PKG,live,::action,foregroundOnly=originalSdk!=null,
            originalBeforeRecents=if(originalSdk==null)null else ::originalEdge,strictAdRecovery=originalSdk!=null,
            rememberRemoval={verifiedRemoval=it})
        FaultStore.recoveryEvent(run,incident,"restart",if(cleanup.optBoolean("recentTaskRemoved"))"task_removed" else "removal_unverified")
        if(!cleanup.optBoolean("recentTaskRemoved")){mark(svc,b,"BLOCKED_NO_REPEAT");Logger.w("ADRESTART","run=$run task_removal_not_confirmed");return false}
        if(originalSdk!=null)mark(svc,b,"RECENTS_REMOVAL_VERIFIED")
        delay(1500L)
        fun sameRecents():Boolean=verifiedRemoval?.invoke()==true
        var launched=false
        if(originalSdk==null){launched=live()&&ui.launchApp(PKG)}
        else if(StalledAdRestartPolicy.mayLaunchAfterRemoval(cleanup.optBoolean("recentTaskRemoved"),live(),sameRecents())){
            action{if(sameRecents())launched=ui.launchApp(PKG)}
        }
        if(launched)for(i in 0 until 50){
            if(originalSdk!=null&&!live())break
            delay(400);ui.refreshCache()
            if(ui.currentPackage()==PKG&&!AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity)&&
                (originalSdk==null||live()&&MaxBoostDialogPolicy.nativeHost(AutoAccessibilityService.foregroundActivity)&&
                    svc.rootInActiveWindow?.let{GridOriginalFront.clear(svc,it.windowId)}==true)){
                mark(svc,b,"RELAUNCHED_REVIEW_REQUIRED")
                FaultStore.recoveryEvent(run,incident,"relaunch","foreground_observed")
                Logger.i("ADRESTART","run=$run relaunched; official review still required");return true
            }
        }
        FaultStore.recoveryEvent(run,incident,"relaunch","foreground_not_observed")
        if(live())Notifier.recoveryNeedsReview(svc,incident,b.stage)
        mark(svc,b,"BLOCKED_NO_REPEAT");Logger.w("ADRESTART","run=$run relaunch_not_observed");return false
    }
    internal suspend fun recover(svc:AutoAccessibilityService,date:String,run:String,stage:String,
        copyVeto:DailyNativePosition.CopyVeto=DailyNativePosition.CopyVeto{NativeDailySurface.unverifiedReceiptCopy(svc,Ui(svc))}):Boolean {
        if(!copyVeto.clear())return false
        if(LimitedVideoHold.active(svc,date)){Logger.i("ADRESTART","run=$run limited_video_hold; restart held");return false}
        val b=bound(svc,date,stage)?:return false
        val daily=OfficialAdStore.attempts(svc,date)
        if(StalledAdRestartPolicy.refused(stage,AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity),TravelSelection.hasUnresolvedAd(svc,date),
            StalledAdRestartPolicy.dailyHolds(stage,daily.any{!it.terminal},daily.any{it.terminal&&it.state==AdState.UNCONFIRMED}))){
            Logger.w("ADRESTART","run=$run restart blocked: unresolved advertisement or SDK; original identity preserved")
            return false
        }
        val ui=Ui(svc);val owner=CheckinRuntime.ownership.owner()
        fun live()=!AutoAccessibilityService.stopRequested&&AutoAccessibilityService.isConnected()&&AutoAccessibilityService.currentRunId==run&&TokyoDate.of()==date&&
            owner!=null&&owner.app=="ANA"&&owner.run==run&&CheckinRuntime.ownership.valid(owner,SystemClock.elapsedRealtime())&&!(svc.getSystemService(Context.KEYGUARD_SERVICE) as android.app.KeyguardManager).isKeyguardLocked&&AccountSafety.authorize(svc,"stalled_ad_restart")&&copyVeto.clear()&&!RewardClaimPolicy.nativeRetained(svc,date)
        ui.refreshCache()
        val homeNodes=if(stage=="HOME")ui.foregroundNodes().filter{it.isVisibleToUser} else emptyList()
        val pureHome=stage=="HOME"&&HomeNavigationPolicy.nativeHome(ui.currentPackage(),homeNodes.map{ui.label(it)})&&
            AutoAccessibilityService.foregroundActivity==MaxBoostDialogPolicy.ACTIVITY&&
            !AdUiClose(svc).isAdSurface()&&homeNodes.none{it.viewIdResourceName in setOf("android:id/message","android:id/button1",PKG+":id/design_bottom_sheet",PKG+":id/title_count")}
        val allowed=if(stage=="HOME")HomeNavigationPolicy.restartAllowed(pureHome,
            TravelSelection.hasUnresolvedAd(svc,date)||OfficialAdStore.attempts(svc,date).any{!it.terminal||it.state==AdState.UNCONFIRMED}||
                LoginBonusStore.read(svc,date)?.optString("state") in setOf("AD_OPENING","AD_PLAYING"),
            AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity),date==b.date,prefs(svc).contains(b.key),prefs(svc).getInt("count_"+date,0),live())
        else if(stage=="MAX_BOOST")MaxBoostDialogPolicy.completedRestartAllowed(date==b.date,b.confirmed&&b.reason.startsWith("MAX_BOOST_"),
            TravelSelection.hasUnresolvedAd(svc,date)||OfficialAdStore.attempts(svc,date).any{!it.terminal||it.state==AdState.UNCONFIRMED},
            AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity),prefs(svc).contains(b.key),prefs(svc).getInt("count_"+date,0),live()&&ui.currentPackage()==PKG&&MaxBoostCoordinator.visible(svc))
        else StalledAdRestartPolicy.eligible(date,b.date,b.stage,b.state,b.reason,b.startedAt,System.currentTimeMillis(),b.confirmed,prefs(svc).contains(b.key),prefs(svc).getInt("count_"+date,0),live(),ui.currentPackage()==PKG&&AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity),StalledAdRestartPolicy.OPEN_AD_RESTART_LIMIT)
        val loginOffer=!allowed&&StalledAdRestartPolicy.loginOfferRestart(date,b.date,stage,b.state,b.reason,b.confirmed,prefs(svc).contains(b.key),
            prefs(svc).getInt("count_"+date,0),live(),ui.currentPackage()==PKG,AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity))
        if(!allowed&&!loginOffer)return false
        // The initial navigation stage may not interrupt a separately reserved challenge or daily viewing.
        if(stage=="STARTUP"&&(TravelSelection.hasUnresolvedAd(svc,date)||OfficialAdStore.attempts(svc,date).any{!it.terminal||it.state==AdState.UNCONFIRMED}))return false
        // The same Recents removal used for an open ad; the app-info stop below never worked on this phone.
        if(loginOffer){Logger.w("ADRESTART","run=$run login_offer_still_shown_after_ad; restarting ANA once");return removeTaskAndRelaunch(svc,date,run,b,ui,owner,live=::live)}
        // Same no-progress evidence as every other ad restart entry; HOME and completed MAX_BOOST are not open ads.
        if(stage !in setOf("HOME","MAX_BOOST")&&!stallVerified(svc,date,run,b,live=::live))return false
        // The app-info stop below failed every time it ran on this phone (Nov 1-3); an open ad is closed from Recents instead.
        if(stage in setOf("STARTUP","CHALLENGES")&&AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity))
            return removeTaskAndRelaunch(svc,date,run,b,ui,owner,live=::live)
        fun act(block:()->Unit):Boolean = live()&&owner!=null&&CheckinRuntime.ownership.action(owner,SystemClock.elapsedRealtime(),false){if(live())block()}
        fun nodes()=ui.foregroundNodes().filter{it.isVisibleToUser}
        fun labels()=nodes().map{ui.label(it)}
        fun exact(text:String)=nodes().filter{ui.label(it)==text}.singleOrNull()
        fun usable(n:AccessibilityNodeInfo?):Boolean {var p=n;repeat(8){val node=p?:return false;if(!node.isEnabled)return false;if(node.isClickable)return true;p=node.parent};return false}
        suspend fun proof(tag:String){Evidence.write(svc,"stalled_restart_"+run+"_"+tag+".txt","identity="+b.key+";stage="+stage+";JST="+TokyoDate.time()+";no_new_viewing;no_reward_inferred\n"+ui.dump());Evidence.capture(svc,ui,"stalled_restart_"+run+"_"+tag+".png")}
        FaultStore.capture(svc,run,"stalled_restart","user_authorized_timeout_restart",b.startedAt.toString())
        if(!live()||!reserve(svc,date,b,run))return false
        Logger.w("ADRESTART","run="+run+" stage="+stage+" bound="+b.key+" one system restart requested; unknown preserved")
        val ok=withTimeoutOrNull(55_000L){
            if(!act{svc.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+PKG)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))})return@withTimeoutOrNull false
            var info=false
            for(i in 0 until 25){if(!live())return@withTimeoutOrNull false;delay(300);ui.refreshCache();if(StalledAdRestartPolicy.appInfo(ui.currentPackage().orEmpty(),AutoAccessibilityService.foregroundActivity,labels())){info=true;break}}
            if(!info||!live()||!StalledAdRestartPolicy.appInfo(ui.currentPackage().orEmpty(),AutoAccessibilityService.foregroundActivity,labels()))return@withTimeoutOrNull false
            val stop=exact("结束运行")?:return@withTimeoutOrNull false
            if(!usable(stop))return@withTimeoutOrNull false
            proof("observed_ana_app_info")
            var clicked=false;if(!act{clicked=ui.clickSemantic(stop)}||!clicked)return@withTimeoutOrNull false
            var dialog=false
            for(i in 0 until 15){if(!live())return@withTimeoutOrNull false;delay(300);ui.refreshCache();if(StalledAdRestartPolicy.confirmation(ui.currentPackage().orEmpty(),labels(),info)){dialog=true;break}}
            if(!dialog||!live()||!StalledAdRestartPolicy.confirmation(ui.currentPackage().orEmpty(),labels(),info))return@withTimeoutOrNull false
            val confirm=exact("确定")?:return@withTimeoutOrNull false
            if(!usable(confirm))return@withTimeoutOrNull false
            proof("observed_stop_confirmation")
            clicked=false;if(!act{clicked=ui.clickSemantic(confirm)}||!clicked)return@withTimeoutOrNull false
            delay(1400);ui.refreshCache()
            val stopped=runCatching{svc.packageManager.getApplicationInfo(PKG,0).flags and ApplicationInfo.FLAG_STOPPED!=0}.getOrDefault(false)
            val disabled=ui.currentPackage()=="com.miui.securitycenter"&&exact("结束运行")?.let{!usable(it)}==true
            if(!live()||(!stopped&&!disabled))return@withTimeoutOrNull false
            mark(svc,b,"SYSTEM_STOP_CONFIRMED");proof("system_stop_confirmed")
            if(!act{ui.home()})return@withTimeoutOrNull false
            delay(650)
            var launched=false;if(!act{launched=ui.launchApp(PKG)}||!launched)return@withTimeoutOrNull false
            var foreground=false
            for(i in 0 until 50){if(!live())return@withTimeoutOrNull false;delay(400);ui.refreshCache();if(ui.currentPackage()==PKG){foreground=true;break}}
            if(!foreground||!live())return@withTimeoutOrNull false
            proof("normal_relaunch_observed");true
        }?:false
        mark(svc,b,if(ok)"RELAUNCHED_REVIEW_REQUIRED" else "BLOCKED_NO_REPEAT")
        Logger.w("ADRESTART","run="+run+" success="+ok+"; ledger unchanged; official review still required")
        return ok
    }
}
