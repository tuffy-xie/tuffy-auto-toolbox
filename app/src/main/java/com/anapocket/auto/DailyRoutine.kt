package com.anapocket.auto

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

object RoutineStore {
    private fun sp(c:Context)=c.getSharedPreferences("ana_daily_routine_v1",Context.MODE_PRIVATE)
    @Synchronized fun read(c:Context,date:String=TokyoDate.of()):JSONObject?=sp(c).getString("day_"+date,null)?.let{JSONObject(it)}
    @Synchronized internal fun update(c:Context,date:String,runId:String,stage:String,state:String,detail:String,final:Boolean=false,explicitNativeHandoff:Boolean=false):UnifiedSweepFacts.Hint{
        val row=merged(read(c,date),date,runId,stage,state,detail,System.currentTimeMillis(),final)
        if(explicitNativeHandoff)row.put("explicitNativeHandoff",true)
        check(sp(c).edit().putString("day_"+date,row.toString()).commit()){ "routine_state_write_failed" }
        return UnifiedSweepFacts.hint(row,false)
    }
    /**
     * The day row after one step update: the same run keeps its earlier steps, a new run starts a fresh row. Pure.
     * Codex review B8: a step's result stays in `steps` (and `stageState`); the day's own `state` is RUNNING until [finish]
     * publishes the final, re-checked outcome, so a step's DONE never reads as a finished day (a crash after it included).
     */
    fun merged(prev:JSONObject?,date:String,runId:String,stage:String,state:String,detail:String,now:Long,final:Boolean=false):JSONObject{
        val row=prev?.takeIf{it.optString("runId")==runId}?:JSONObject().put("date",date).put("runId",runId).put("startedAt",now).put("steps",JSONObject())
        row.put("stage",stage).put("state",if(final)state else "RUNNING").put("stageState",state).put("detail",detail).put("updatedAt",now)
        row.getJSONObject("steps").put(stage,JSONObject().put("state",state).put("detail",detail))
        return row
    }
    @Synchronized internal fun finish(c:Context,date:String,runId:String,outcome:RoutineOutcome,summary:String,evidenceComplete:Boolean=false):UnifiedSweepFacts.Hint{
        val now=System.currentTimeMillis()
        val row=merged(read(c,date),date,runId,outcome.state,outcome.state,outcome.detail,now,final=true)
            .put("summary",summary).put("finishedAt",now).put("evidenceComplete",evidenceComplete)
        val a=JSONArray(sp(c).getString("history","[]"));a.put(row)
        val keep=JSONArray();for(i in (a.length()-20).coerceAtLeast(0) until a.length())keep.put(a.getJSONObject(i))
        check(sp(c).edit().putString("day_"+date,row.toString()).putString("history",keep.toString()).commit())
        return UnifiedSweepFacts.hint(row,true)
    }
    fun history(c:Context)=JSONArray(sp(c).getString("history","[]"))
    fun reconcile(c:Context,d:String=TokyoDate.of()){val row=read(c,d)
        if(row?.optString("state")=="RUNNING")update(c,d,row.getString("runId"),"BLOCKED","BLOCKED","上次执行已中断，原观看记录保留",final=true)
        val login=LoginBonusStore.read(c,d)
        if(login?.optString("state") in setOf("AD_OPENING","AD_PLAYING")){
            login!!.put("state","UNCONFIRMED").put("reason","process_interrupted").put("finishedAt",System.currentTimeMillis());LoginBonusStore.save(c,d,login)
        }
    }
}

class DailyRoutineController(private val svc:AutoAccessibilityService){
    /** H14 X5: [date] is the routine's frozen run day (the caller's); `sameDate()` still stops the run at midnight. */
    internal suspend fun run(run:String,manual:Boolean,challengesOnly:Boolean=false,date:String=TokyoDate.of(),
                    exitFence:RoutineExitFence=RoutineExitFence(),
                    legacyApproval:NativeResumeEpisode.Ticket?=null):Pair<RoutineOutcome,String>{
        val settings=Prefs.loadBlocking(svc)
        val overlay=OverlayKeeper(svc)
        val sweepLinks=UnifiedSweepFacts.Lineage()
        val dailyUi=Ui(svc)
        fun currentAggregatePending()=DailyAggregatePass.pending(svc,date)!=null
        fun currentDailyMayOwn()=currentAggregatePending()||runCatching{
            DailyNativePosition.unresolvedMayOwnCopy(OfficialAdStore.attempts(svc,date,readOnly=true).lastOrNull())
        }.getOrDefault(false)
        var dailyMayOwn=currentDailyMayOwn()
        val copyVeto=DailyNativePosition.CopyVeto{dailyMayOwn&&NativeDailySurface.unverifiedReceiptCopy(svc,dailyUi)}
        fun passedDailyAtCap():Boolean {
            val token=CheckinRuntime.ownership.owner()?:return false
            fun live()=copyVeto.clear()&&!AutoAccessibilityService.stopRequested&&TokyoDate.of()==date&&
                AutoAccessibilityService.currentRunId==run&&token.run==run&&token.app=="ANA"&&
                CheckinRuntime.ownership.valid(token,android.os.SystemClock.elapsedRealtime())&&
                AccountSafetyStore.pending(svc)==null&&!LimitedVideoHold.active(svc,date)&&
                !NativeDailySurface.unverifiedReceiptCopy(svc,dailyUi)
            val proof=NativeDailySurface.read(svc,dailyUi,::live)?:return false
            return proof.value==DAILY_AD_LIMIT&&DayReceiptFacts.counter(svc,date).complete&&live()
        }
        var clearedCurrentAdsFirst=false
        fun adsHandback()=clearedCurrentAdsFirst&&!currentAggregatePending()&&passedDailyAtCap()
        var limitedTried=false
        var limitedPageUnopened=false
        var startupWaitingForAds=false
        var nativeLoadingProof:StalledAdRestartPolicy.NativeLoadingProof?=null
        var adsRewardDeferralCause:String?=null
        var aggregateBlockedThisRound=false
        var nativeReviewOnly=false
        var realTravelHandback:CurrentOfficialResume.ListReturn?=null
        // Snapshot before this run's STARTUP progress replaces the previous run's steps.
        var previous=RoutineStore.read(svc,date)
        val port=object:RoutinePort{
            override fun connected()=AutoAccessibilityService.isConnected()
            override fun stopped()=AutoAccessibilityService.stopRequested
            override fun sameDate()=TokyoDate.of()==date
            override suspend fun progress(stage:String,result:RoutineStepResult){
                RunForegroundService.start(svc,result.detail)
                val committed=RoutineStore.update(svc,date,run,stage,if(result.state=="RUNNING")"RUNNING" else result.state,
                     result.detail,explicitNativeHandoff=legacyApproval!=null)
                UnifiedSweepJournal.progress(svc,committed)
                if(legacyApproval==null)AnaProcessRecovery.routineProgress(svc,RoutineStore.read(svc,date))
                Logger.i("ROUTINE","run=$run stage=$stage state="+result.state+" "+result.detail)
            }
            private suspend fun startupWithChallengeResume(allowLogin:Boolean, gateRun:String=run, launch:Boolean=true,checkLegacyHandover:Boolean=true,retry:Boolean=false):StartupResult {
                val flow=StartupFlow(svc,copyVeto::clear)
                if(retry)flow.scheduledLoginRetry()
                val result=flow.prepare(gateRun,launch=launch,allowLoginSubmission=allowLogin,checkLegacyHandover=checkLegacyHandover)
                if(result.reason==DailyNativePosition.COPY_HOLD)copyVeto.hold()
                if(result.reason!=StartupAdSequence.CHALLENGE_RESUME)return result
                Logger.i("ROUTINE","run=$run startup_challenge_resume_pending")
                val resumed=try {
                    ChallengeTaskController(svc).resumeAtRoutineStartup(run,date)
                } catch(t:kotlinx.coroutines.CancellationException){throw t}
                catch(t:IllegalStateException){
                    Logger.w("ROUTINE","run=$run startup_challenge_resume_guard_stopped");false
                }
                if(!resumed)return result.copy(reason=NativeResumeEpisode.HOLD)
                realTravelHandback=CurrentOfficialResumeStore.lastMeasuredList(svc,run,date,date)
                    ?:return result.copy(reason=NativeResumeEpisode.HOLD)
                return StartupResult(true,"DEFERRED",0,"current_official_list_verified_travel_first")
            }
            override suspend fun startup():RoutineStepResult{
                if(currentAggregatePending()){
                    startupWaitingForAds=true
                    return RoutineStepResult("DEFERRED","current_daily_watch_outcome_unverified")
                }
                if(!copyVeto.clear())return DailyNativePosition.heldStep()
                if(realTravelHandback!=null)return RoutineStepResult("DEFERRED","current_official_list_verified_travel_first")
                if(!challengesOnly)try{
                    TomorrowReserveStep.resumeBeforeDaily(svc,settings,date,run)
                }catch(t:kotlinx.coroutines.CancellationException){throw t}
                catch(t:Exception){Logger.w("ROUTINE","run=$run visible_reservation_resume_stopped "+t.javaClass.simpleName)}
                // R5b review 7: closing last evening's reservation dialog can leave ANA's check-in offer in front while today's
                // max journal waits (its dialog no longer on screen): the check-in goes first, the journal continues after it.
                val clearToday=CurrentResumeUiConflict.stableTodayTravelAnchor(svc,date,::adsHandback)
                val checkinFirst=!clearToday&&!MaxBoostCoordinator.visible(svc)&&ReserveHandover.hasHandover(svc,date)&&!ReserveHandover.dialogVisible(svc)&&
                    ReserveHandover.checkinInFront(svc)
                if(!checkinFirst&&(MaxBoostCoordinator.visible(svc)||!clearToday&&MaxBoostCoordinator.hasPending(svc,date)))return RoutineStepResult("DEFERRED","先完成已升满挑战的确认和分类恢复，不重新观看广告")
                val existingChallenge=!clearToday&&(TravelSelection.hasSelectedPending(svc,date)||TravelSelection.hasUnresolvedAd(svc,date))
                if(RoutineRecoveryNavigation.reviewChallengeFirst(challengesOnly,existingChallenge))return RoutineStepResult("DEFERRED","先核对原出行观看及官方续接入口，未启动新的签到广告")
                if(challengesOnly){val r=startupWithChallengeResume(false,checkLegacyHandover=!clearToday);return RoutineStepResult(if(r.ok)"REVIEW_ONLY" else "BLOCKED",if(r.ok)"仅重新核对出行任务；签到记录保留" else r.reason,r.ok)}
                if(existingChallenge)return RoutineStepResult("DEFERRED","先恢复已记录的出行任务，未启动新的签到广告")
                startupWaitingForAds=currentAggregatePending()&&!passedDailyAtCap()
                if(startupWaitingForAds)
                    return RoutineStepResult("DEFERRED","先核对已预留的每日广告，未重新打开观看")
                val checked=startupWithChallengeResume(true,checkLegacyHandover=!clearToday,retry=svc.loginFyberRetry.takeAdmission(run))
                if(realTravelHandback!=null)return RoutineStepResult("DEFERRED","current_official_list_verified_travel_first")
                val result=if(checked.ok&&checked.loginState=="UNCONFIRMED"&&StartupFlow(svc).reconcileLoginHistory(run,date))
                    checked.copy(loginState="REWARD_CONFIRMED") else checked
                // Monthly badge video: once a day, bounded, never fails the startup step. R5b review 8: not ahead of a pending
                // max journal (check-in-first path); the end-of-run chance below takes it.
                if(result.ok&&!checkinFirst&&copyVeto.clear())MedalVideoTask(svc).runOnce(run){
                    copyVeto.clear()&&!RewardClaimPolicy.nativeRetained(svc,date)
                }
                if(!copyVeto.clear())return DailyNativePosition.heldStep()
                if(RewardClaimPolicy.nativeRetained(svc,date))return RewardClaimPolicy.heldStep()
                return RoutineStepResult(if(result.ok)result.loginState else "BLOCKED",if(result.ok)LoginBonusStore.label(svc,date) else result.reason,result.ok)
            }
            override suspend fun challenges():RoutineStepResult{
                if(currentAggregatePending())return RoutineStepResult("DEFERRED","current_daily_watch_outcome_unverified")
                val menuRevision=Prefs.fixedRevision.get()
                val menuOwner=CheckinRuntime.ownership.owner()
                val latest=Prefs.loadBlocking(svc)
                val menuMode=AutoAccessibilityService.nativeTodayScopeDay()==date
                var witnessedEmpty=false
                fun witnessedMenuEmpty(){witnessedEmpty=true}
                suspend fun verifiedMenuExit(result:RoutineStepResult):RoutineStepResult =
                    TodayMenuProof.guardVerifiedEmptyExit(result){
                        val exitOwner=CheckinRuntime.ownership.owner()
                        fun live()=exitOwner!=null&&exitOwner.run==run&&exitOwner.app=="ANA"&&
                            CheckinRuntime.ownership.valid(exitOwner,android.os.SystemClock.elapsedRealtime())&&
                            Prefs.fixedLive(menuRevision)&&copyVeto.clear()&&!currentAggregatePending()
                        result.continueRun&&live()&&CurrentResumeUiConflict.stableTodayTravelAnchor(svc,date,::adsHandback)&&live()
                    }
                val current=realTravelHandback
                if(current!=null){
                    val choices=TravelSelectionPolicy.queue(TravelSelectionPolicy.categoryOrder,latest)
                    if(current.cat !in choices||!copyVeto.clear())return NativeResumeEpisode.hold()
                    val first=listOf(current.cat)+choices.filter{it!=current.cat}
                    val observed=ChallengeTaskController(svc).run(sweepLinks.ch("CH"+java.util.UUID.randomUUID().toString(),
                        first.associateWith{latest.kmOf(it)}),first,allCards=true,allowLogin=false,currentHandoff=current,
                        witnessedMenuEmpty=::witnessedMenuEmpty)
                    if(menuMode&&(SharedChallengeContinuation.held(observed)||NativeResumeEpisode.held(observed)))return observed
                    if(menuMode&&witnessedEmpty&&observed.state=="DONE"){
                        val exit=verifiedMenuExit(observed)
                        if(!NativeResumeEpisode.held(exit))realTravelHandback=null
                        return exit
                    }
                    val next=CurrentOfficialResumeStore.queueDone(svc,run,date,date)
                    if(!next&&observed.state!="DONE")return NativeResumeEpisode.hold().copy(detail="Current selected list verified; next authorized work not yet verified")
                    realTravelHandback=null
                    return observed
                }
                fun openHandover(): List<JSONObject> {
                    if(menuMode)return emptyList() // prior-day receipts belong to reservation diagnostics, not Today participation
                    val rows = ChallengeStore.rows(svc, date)
                    return HomeStatusPolicy.handoverOpen((0 until rows.length()).map { rows.getJSONObject(it) }, date)
                }
                val handover = openHandover()
                if (handover.isNotEmpty() && !ChallengeStore.blocksIndependentNavigation(svc, date)) {
                    try {
                        ChallengeTaskController(svc).reviewHandoverMax(run, date, handover)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Logger.w("ROUTINE","run=$run handover_detail_review_incomplete "+e.message.orEmpty().take(120))
                    }
                }
                val handoverLeft = openHandover()
                fun includeHandover(result: RoutineStepResult): RoutineStepResult =
                    if(handoverLeft.isEmpty() || result.state !in setOf("DONE","ALREADY_DONE","PARTIALLY_COMPLETED")) result
                    else result.copy(state="PARTIALLY_COMPLETED",detail=result.detail+"；预约交接待核对 "+handoverLeft.size+" 张")
                val cleanNative=menuMode&&CurrentResumeUiConflict.stableTodayTravelAnchor(svc,date,::adsHandback)
                val completionPending=MaxBoostCoordinator.visible(svc)||!cleanNative&&MaxBoostCoordinator.hasPending(svc,date)
                val configured=TravelSelectionPolicy.queue(TravelSelectionPolicy.categoryOrder,latest)
                val pending=completionPending||!cleanNative&&ChallengeStore.blocksIndependentNavigation(svc,date)
                val proofs=if(menuMode)emptyMap() else configured.associateWith{ChallengeScanStore.resumeState(svc,date,it,latest.kmOf(it))}
                val reused=configured.filter{cat->
                    RoutinePolicy.reuseChallenges(TokyoDate.of()==date,!challengesOnly&&latest.dayToday&&!latest.dayTomorrow,
                        proofs[cat]!=null,pending)
                }.toSet()
                val partialReuse=reused.any{proofs[it]=="PARTIALLY_COMPLETED"}
                val selected=configured.filterNot{it in reused}
                if(reused.isNotEmpty())Logger.i("ROUTINERESUME","run=$run same_day_reused_categories="+reused.joinToString(","){it.name+":"+proofs[it]}+" skip_reused_category_ui=true remaining="+selected.joinToString(","){it.name})
                Cat.values().filter{!latest.catOn(it)}.forEach{TravelSelection.audit(svc,date,run,it)}
                if(RoutinePolicy.travelYieldsToAds(Cat.values().any{latest.catOn(it)},completionPending))
                    return RoutineStepResult("DISABLED_BY_USER","出行分类全部取消；签到与每日广告按原设置继续")
                if(selected.isEmpty()&&!pending){
                    if(partialReuse&&!ChallengeTaskController(svc).isolateForIndependentDaily(run+"_reuse_isolated",date))
                        return RoutineStepResult("BLOCKED","已隔离的出行观看仍需安全原生页面；未重播广告",false)
                    return includeHandover(RoutineStepResult(if(partialReuse)"PARTIALLY_COMPLETED" else "ALREADY_DONE",
                        if(partialReuse)"完整扫描已保存；隔离项仍UNKNOWN，未重复扫描或观看" else "已开启的交通任务范围已处理，未重复观看"))
                }
                var result=ChallengeTaskController(svc).run(sweepLinks.ch("CH"+java.util.UUID.randomUUID().toString(),selected.associateWith{latest.kmOf(it)}),selected,allCards=true,reuseCompleted=!challengesOnly,allowLogin=!challengesOnly,verifiedAdsHandback=::adsHandback,
                    witnessedMenuEmpty=::witnessedMenuEmpty)
                // This specific in-progress original may not fall through to late login, daily ads or rewards.
                if(OrdinaryCardOpen.stoppedAtList(result)||SharedChallengeContinuation.held(result)||NativeResumeEpisode.held(result))return result
                if(menuMode&&witnessedEmpty&&result.state=="DONE")return verifiedMenuExit(result)
                // 11/24 00:03: ANA stayed open across midnight, STARTUP saw no login offer for 23 s, then the offer appeared and
                // blocked the travel scan. The ADS gate later handled the same offer; do that here once and scan again.
                if(LateLoginPolicy.candidate(result.detail,challengesOnly)&&copyVeto.clear()&&
                    StartupPolicy.loginContext(dailyUi.currentPackage(),dailyUi.activeLabels(pkg=StartupPolicy.ANA))&&
                    LateLoginPolicy.retry(result.detail,runCatching{LoginBonusStore.readForDisplay(svc,date)?.optString("state")}
                        .getOrElse{"UNCONFIRMED"},currentAggregatePending()||
                            AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity),challengesOnly)){
                    val gate=StartupFlow(svc,copyVeto::clear).prepare(run+"_late_login",launch=false)
                    if(gate.reason==DailyNativePosition.COPY_HOLD){copyVeto.hold();return DailyNativePosition.heldStep()}
                    Logger.i("ROUTINE","run=$run late_login_offer ok="+gate.ok+" login="+gate.loginState+" "+gate.reason)
                    if(gate.ok){
                        witnessedEmpty=false
                        result=ChallengeTaskController(svc).run(sweepLinks.ch("CH"+java.util.UUID.randomUUID().toString(),selected.associateWith{latest.kmOf(it)}),selected,allCards=true,reuseCompleted=true,allowLogin=!challengesOnly,witnessedMenuEmpty=::witnessedMenuEmpty)
                    }
                }
                if(OrdinaryCardOpen.stoppedAtList(result)||SharedChallengeContinuation.held(result)||NativeResumeEpisode.held(result))return result // a second CH entry after late login is equally scoped
                if(menuMode&&witnessedEmpty&&result.state=="DONE")return verifiedMenuExit(result)
                if(OrdinaryCardOpen.isolated(result)){
                    // The column was abandoned, not completed. Check the current surface again
                    // after the remaining columns and the challenge controller's finally block.
                    fun current()=menuMode&&menuOwner!=null&&menuOwner.app=="ANA"&&menuOwner.run==run&&
                        CheckinRuntime.ownership.valid(menuOwner,android.os.SystemClock.elapsedRealtime())&&
                        Prefs.fixedLive(menuRevision)&&copyVeto.clear()&&!currentAggregatePending()&&
                        AutoAccessibilityService.currentRunId==run&&sameDate()&&!stopped()
                    return OrdinaryCardOpen.validateExit(result,::current){CurrentResumeUiConflict.stableTodayTravelAnchor(svc,date)}
                }
                val verifiedExit=menuMode&&result.continueRun&&CurrentResumeUiConflict.stableTodayTravelAnchor(svc,date,::adsHandback)
                val maxBoost=MaxBoostDialogPolicy.blocksRoutine(result.detail,MaxBoostCoordinator.visible(svc)||
                    !verifiedExit&&MaxBoostCoordinator.hasPending(svc,date))
                val independent=!verifiedExit&&ChallengeStore.blocksIndependentNavigation(svc,date)
                if(!result.continueRun||independent||maxBoost)
                    return RoutineStepResult("BLOCKED",result.detail,
                        RoutinePolicy.adsAfterBlockedTravel(TravelSelection.hasUnresolvedAd(svc,date),independent,maxBoost,latest.adEnabled))
                return includeHandover(if(partialReuse&&result.state in setOf("DONE","ALREADY_DONE"))
                    result.copy(state="PARTIALLY_COMPLETED") else result)

            }
            // H14 R4e 接限定任务, R4h order (user 12/03): sign-in → regular travel → limited → 25 ads → rewards. Only when ticked,
            // once per run (retried passes do not rescan), only after a settled travel step, bounded, never changes the day's state.
            override suspend fun limited(travel:RoutineStepResult?):RoutineStepResult?{
                if(currentAggregatePending())return RoutineStepResult("DEFERRED","current_daily_watch_outcome_unverified")
                if(legacyApproval!=null)return null
                if(!copyVeto.clear())return DailyNativePosition.heldStep()
                if(limitedTried)return null
                val ticked=Prefs.loadBlocking(svc).limitedEnabled
                if(!ticked)return null
                if(challengesOnly)return LimitedStepReport.deferredRescan()
                // 12/03 review: ticked but not started is recorded (a later pass of this run may still start it), never left absent.
                if(!LimitedStepGate.mayRun(travel,AutoAccessibilityService.stopRequested,TokyoDate.of()==date,true))
                    return LimitedStepReport.notStarted(travel?.state.orEmpty())
                limitedTried=true
                progress("LIMITED",RoutineStepResult("RUNNING",RoutinePolicy.stageLabel("LIMITED")))
                return try{
                    val s=kotlinx.coroutines.withTimeoutOrNull(8*60_000L){LimitedTaskStep.run(svc,run,date,copyVeto::clear)}
                    if(!copyVeto.clear())return DailyNativePosition.heldStep()
                    if(s==null){Logger.w("LIMITED","run=$run time_budget_reached");RoutineStepResult("LIMIT_REACHED","限定任务 8 分钟上限已到，剩余下次再接")}
                    else {
                        limitedPageUnopened=s.noPageOpened
                        LimitedStepReport.step(s)
                    }
                }catch(e:kotlinx.coroutines.CancellationException){throw e}
                catch(e:Exception){Logger.w("LIMITED","run=$run step_failed "+e.javaClass.simpleName+" "+e.message.orEmpty().take(120));RoutineStepResult("UNCONFIRMED","限定任务未完成："+e.javaClass.simpleName)}
            }
            override suspend fun ads():RoutineStepResult{
                if(legacyApproval!=null)return RoutineStepResult("UNCHANGED","native_only_handoff_no_daily_ad")
                nativeLoadingProof=null
                adsRewardDeferralCause=null
                if(nativeReviewOnly)return RoutineStepResult("DEFERRED","native_daily_observed_only_original_unconfirmed_no_new_ad")
                if(challengesOnly)return RoutineStepResult("UNCHANGED","本次仅处理出行；每日广告记录保持，"+
                    (DayReceiptFacts.counter(svc,date).official?.let{"官方 $it/25"}?:"官方次数未核对"))
                if(!settings.adEnabled)return RoutineStepResult("DISABLED","每日广告已在设置中关闭")
                // Codex B18 gate (1): this run left a limited video join unproven: no daily ad may take over what it left.
                if(LimitedVideoHold.byRun(svc,date,run))return RoutineStepResult("BLOCKED","限定任务的广告参加未确认收尾，本轮不进每日广告；未重播",false)
                // A later run of the same day: a leftover ad window is never taken as a daily ad.
                if(LimitedVideoHold.active(svc,date)&&AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity))
                    return RoutineStepResult("BLOCKED","限定任务留下的广告界面仍在前台，本轮不进每日广告；未重播",false)
                if(!copyVeto.clear())return DailyNativePosition.heldStep()
                if(RewardClaimPolicy.nativeRetained(svc,date))return RewardClaimPolicy.heldStep()
                val child=sweepLinks.ad("AD"+java.util.UUID.randomUUID().toString())
                val r=DailyAdTaskController(svc).runDailyAggregate(child,date)
                runCatching{DailyAdStore.saveResult(svc,r)} // optional display projection
                dailyMayOwn=currentDailyMayOwn()
                if(r.blockedReason==DailyNativePosition.COPY_HOLD)copyVeto.hold()
                if(!copyVeto.clear())return DailyNativePosition.heldStep()
                if(r.blockedReason==RewardClaimPolicy.RETAINED_NATIVE||RewardClaimPolicy.nativeRetained(svc,date))
                    return RewardClaimPolicy.heldStep()
                if(r.limitReached&&runCatching{DayReceiptFacts.counter(svc,date).complete}.getOrDefault(false))return RoutineStepResult("LIMIT_REACHED","Official daily ads: 25/25")
                aggregateBlockedThisRound=true
                val why=r.blockedReason.ifBlank{"official_day_quota_unverified"}
                return RoutineStepResult("BLOCKED",why+"; "+r.detail,false,blockedReason=why)
            }
            override suspend fun afterAds(travel:RoutineStepResult?):Map<String,RoutineStepResult>{
                if(challengesOnly||!settings.adEnabled||(!startupWaitingForAds&&!limitedPageUnopened)||
                    !DayReceiptFacts.counter(svc,date).complete||currentAggregatePending())return emptyMap()
                val settled=linkedMapOf<String,RoutineStepResult>()
                fun live()=copyVeto.clear()&&connected()&&!stopped()&&sameDate()&&!LimitedVideoHold.active(svc,date)
                if(!copyVeto.clear())return mapOf((if(startupWaitingForAds)"STARTUP" else "LIMITED") to DailyNativePosition.heldStep())
                if(startupWaitingForAds&&live()){
                    // The original daily receipt is safe to leave. Re-enter startup once so a retained
                    // review row cannot postpone this day's sign-in until the next scheduled run.
                    progress("STARTUP",RoutineStepResult("RUNNING",RoutinePolicy.stageLabel("STARTUP")))
                    val result=startup()
                    settled["STARTUP"]=result
                    progress("STARTUP",result)
                    if(NativeResumeEpisode.held(result)||DailyNativePosition.waiting(result))return settled
                }
                if(limitedPageUnopened&&live()&&settled["STARTUP"]?.continueRun!=false){
                    // No category opened on the first pass, so no card was submitted by that pass.
                    limitedTried=false
                    limited(travel)?.let{
                        settled["LIMITED"]=it
                        progress("LIMITED",it)
                    }
                    limitedPageUnopened=false
                }
                return settled
            }
            override fun nativeDailyRewardDeferral():RoutineStepResult?{
                if(aggregateBlockedThisRound)return RoutineStepResult("DEFERRED","daily_aggregate_stopped_until_scheduled_retry")
                val cause=adsRewardDeferralCause
                if(cause==NativeDailyRewardHandoff.ADS_RESUME_UNCONFIRMED&&!challengesOnly&&Prefs.loadBlocking(svc).rewardEnabled)
                    NativeDailyRewardHandoff.decideResume(cause){NativeDailyRewardHandoff.readResume(svc,run,date)}?.let{return it}
                val proof=nativeLoadingProof?:return null // ordinary, historical and SDK stops retain existing reward admission
                if(challengesOnly)return null
                return NativeDailyRewardHandoff.probe {
                    if(!Prefs.loadBlocking(svc).rewardEnabled)null else NativeDailyRewardHandoff.observe(svc,run,date,proof)
                }
            }
            override suspend fun rewards(blockedBefore:Boolean):RoutineStepResult{
                if(legacyApproval!=null)return RoutineStepResult("UNCHANGED","native_only_handoff_no_reward_action")
                val latest=Prefs.loadBlocking(svc)
                dailyMayOwn=currentDailyMayOwn()
                if(!copyVeto.clear())return DailyNativePosition.heldStep()
                if(!latest.rewardEnabled)return RoutineStepResult("DISABLED","领取报酬未开启")
                if(challengesOnly)return RoutineStepResult("UNCHANGED","本次仅处理出行；领取报酬留到下次")
                if(currentAggregatePending())return RoutineStepResult("DEFERRED","current_daily_watch_outcome_unverified")
                if(LimitedVideoHold.byRun(svc,date,run))return RoutineStepResult("DEFERRED","限定任务的广告参加未确认收尾，领取报酬留到之后继续")
                // An open ad, a viewing still in flight or a safety check is never walked away from. A settled stop (11/24: a daily
                // UNKNOWN kept without replay) no longer defers the rewards: they expire, and that stop lasts the whole day.
                if(!RewardClaimPolicy.mayRun(MaxBoostCoordinator.visible(svc),AccountSafetyStore.pending(svc)!=null,
                        currentAggregatePending(),TravelSelection.hasUnresolvedAd(svc,date),
                        AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity)))
                    return RoutineStepResult("DEFERRED","前面的任务还没处理完，领取报酬留到之后继续")
                if(blockedBefore)Logger.i("ROUTINE","run=$run rewards after a settled stop; no open ad or viewing")
                return RewardClaimTask(svc).withDailyCopyFence(run,date,RewardRange.of(latest.rewardRange),copyVeto::clear)
            }
        }
        val result:RoutineOutcome
        try{
            val copyAlreadyHeld=!copyVeto.clear()
            val rewardHeld=RewardClaimPolicy.nativeRetained(svc,date)
            val actualDailyOverlap=currentAggregatePending()
            val aggregateEntry=DailyAggregatePass.entry(!challengesOnly&&settings.adEnabled&&legacyApproval==null,
                actualDailyOverlap,!copyAlreadyHeld&&!rewardHeld&&legacyApproval==null&&!challengesOnly&&settings.adEnabled&&
                    DailyAdTaskController(svc).onCurrentAggregatePane(date))
            val takesAggregateFirst=aggregateEntry!=DailyAggregatePass.Entry.ORDINARY
            val handoff=legacyApproval?.takeUnless{copyAlreadyHeld||rewardHeld||takesAggregateFirst}?.let{ChallengeTaskController(svc).resumeHistoricalNative(date,it)}
            val preflight=if(copyAlreadyHeld||rewardHeld||takesAggregateFirst||legacyApproval!=null)CurrentOfficialResume.Outcome.NOT_SENT else
                ChallengeTaskController(svc).resumeCurrentOfficial(date,AutomationEngine(svc,settings),
                    NativeResumeHandler.Entry.ORDINARY_ROUTINE,mayProceed=copyVeto::clear)
            var lateProgress=NativeResumeEpisode.LateProgress.NONE
            if(preflight==CurrentOfficialResume.Outcome.ROUTED||handoff==NativeResumeEpisode.LegacyHandoff.RESOLVED)
                realTravelHandback=CurrentOfficialResumeStore.lastMeasuredList(svc,run,date,date)
            val genuineNoPopup=!takesAggregateFirst&&legacyApproval==null&&!copyAlreadyHeld&&!rewardHeld&&
                preflight==CurrentOfficialResume.Outcome.NOT_SENT&&CurrentResumeUiConflict.stableTodayTravelAnchor(svc,date)
            if(realTravelHandback==null&&!genuineNoPopup&&!takesAggregateFirst&&legacyApproval==null&&!copyAlreadyHeld&&!rewardHeld){
                val allowed=TravelSelectionPolicy.queue(TravelSelectionPolicy.categoryOrder,settings)
                    .associateWith{settings.kmOf(it)*1000}
                val engine=AutomationEngine(svc,settings)
                fun clear()=copyVeto.clear()&&!RewardClaimPolicy.nativeRetained(svc,date)
                if(preflight==CurrentOfficialResume.Outcome.NOT_SENT&&
                    TaskRecoveryJournal.adoptAfterMeasuredReturn(svc,engine,allowed,::clear))
                    realTravelHandback=CurrentOfficialResumeStore.lastMeasuredList(svc,run,date,date)
                if(realTravelHandback==null)
                    realTravelHandback=TaskRecoveryJournal.navigationOnlyReturn(svc,engine,allowed,live=::clear)
            }
            val independent=takesAggregateFirst||genuineNoPopup||realTravelHandback!=null||preflight==CurrentOfficialResume.Outcome.ROUTED||
                (!copyAlreadyHeld&&!rewardHeld&&legacyApproval==null&&CurrentResumeUiConflict.permitIndependent(svc,date))
            if(copyAlreadyHeld){exitFence.retainedNativePreflight();result=DailyNativePosition.heldOutcome()}
            else if(rewardHeld){exitFence.retainedNativePreflight();result=RewardClaimPolicy.heldOutcome()}
            else if(realTravelHandback==null&&(preflight==CurrentOfficialResume.Outcome.HELD||
                (handoff!=null&&handoff!=NativeResumeEpisode.LegacyHandoff.RESOLVED)||
                legacyApproval==null&&!independent&&(CurrentOfficialResumeStore.pending(svc)!=null||
                    NativeResumeEpisode.activeLegacyInput(svc)&&NativeResumeEpisode.retainsHold(svc,run,date){lateProgress=it}))){

                exitFence.retainedNativePreflight()
                val owner=CheckinRuntime.ownership.owner()
                fun observing()=owner!=null&&owner.app=="ANA"&&owner.run==run&&
                    CheckinRuntime.ownership.valid(owner,android.os.SystemClock.elapsedRealtime())&&
                    AutoAccessibilityService.instance===svc&&AutoAccessibilityService.currentRunId==run&&TokyoDate.of()==date&&
                    !AutoAccessibilityService.stopRequested&&NativeDailyLaunchRecovery.awakeUnlocked(svc)&&AccountSafetyStore.pending(svc)==null
                val inspect=NativeResumeHandler.Scope(NativeResumeHandler.Entry.OBSERVE_ONLY,::observing)
                val native=NativeResumeHandler.read(svc,inspect)
                if(native!=null)kotlinx.coroutines.delay(350)
                val stillNative=native!=null&&NativeResumeHandler.read(svc,inspect)==native
                val base=NativeResumeEpisode.hold()
                val detail=when{
                    preflight==CurrentOfficialResume.Outcome.HELD||CurrentOfficialResumeStore.pending(svc)!=null->
                        CurrentOfficialResumeStore.pending(svc)?.let{p->
                            val own=p.optString("owner")==run&&p.optString("sourceDay")==date
                            when{
                                !own->"Historical ANA result remains unknown; no current dispatch was verified"
                                p.optString("phase")==CurrentOfficialResume.Phase.SENT.name->
                                    "Current ANA native action was dispatched; official MAX and return not yet verified"
                                p.optString("phase")==CurrentOfficialResume.Phase.PREPARED.name->
                                    "Current ANA action was prepared; no native dispatch was observed"
                                else->"Delivery of the current ANA action is unverified; no repeated input"
                            }
                        }?:"Current ANA action and official return not yet verified"
                    lateProgress==NativeResumeEpisode.LateProgress.OWNED_NEXT_CHECK->"已核实同一任务的迟到官方结果并进入下一次核对，尚未证实整张卡收尾"
                    lateProgress==NativeResumeEpisode.LateProgress.OFFICIAL_RECEIPT->"已核实同一任务的迟到官方结果，尚不具备继续条件，未开始下一次"
                    handoff==NativeResumeEpisode.LegacyHandoff.NOT_SENT->"未发送：没有取得当前 ANA 原生操作条件；旧记录保留"
                     handoff==NativeResumeEpisode.LegacyHandoff.PENDING->"本次原生请求尚未证实续接收尾；旧记录保留"
                    stillNative->"ANA 原生再開提示已只读核对；旧会话未自动重发"
                    else->"没有可核对的 ANA 原生再開画面；未打开应用或操作"
                }
                val hold=base.copy(detail=base.detail+"；"+detail)
                result=RoutineOutcome("BLOCKED",hold.detail,mapOf("STARTUP" to hold))
            }else if(takesAggregateFirst){
                // A genuine currently visible daily pane must be read before old launch recovery. On a
                // prior current physical edge this lane is observation-only, and grants no rival stage.
                exitFence.retainedNativePreflight()
                val observed=if(aggregateEntry==DailyAggregatePass.Entry.OBSERVE_NATIVE_FIRST){
                    port.progress("ADS",RoutineStepResult("RUNNING",RoutinePolicy.stageLabel("ADS")))
                    port.ads()
                }else RoutineStepResult("BLOCKED","current_daily_watch_pending_without_ads_authority",false)
                if(observed.state=="LIMIT_REACHED"&&!currentAggregatePending()&&passedDailyAtCap()){
                    clearedCurrentAdsFirst=true
                    exitFence.deviceActionOrSequenceStarted()
                    result=RoutineSequence(port).run(observed)
                }else{
                    val deferred=observed.takeIf{it.state=="BLOCKED"}?:
                        RoutineStepResult("BLOCKED","current_daily_watch_must_settle_before_other_tasks",false)
                    port.progress("ADS",deferred)
                    result=RoutineOutcome(if(port.stopped())"STOPPED" else "BLOCKED",deferred.detail,mapOf("ADS" to deferred))
                }
            }else if(realTravelHandback!=null){
                // The original same-day travel queue owns the verified current list. No prepare/relaunch,
                // old MAX inspection or sign-in/ad is allowed to sneak in ahead of its actual successor.
                exitFence.deviceActionOrSequenceStarted()
                result=RoutineSequence(port).run()
            }else{
            if(!challengesOnly&&settings.adEnabled)VisibleCounterDiagnostic.collect(svc,date,run)
            val passive=NativeDailyLaunch.resolvePassiveProbe(!challengesOnly&&legacyApproval==null,
                {NativeDailyLaunchRecovery.passiveReadiness(svc,date,readOnly=true)},
                {genuineNoPopup&&CurrentResumeUiConflict.stableTodayTravelAnchor(svc,date)&&
                    !currentAggregatePending()&&copyVeto.clear()},
                exitFence::retainedNativePreflight)
            if(passive)exitFence.retainedNativePreflight() else exitFence.ordinaryClassified()
            NativeDailyLaunch.prepareOrdinary(passive,copyVeto::clear){overlay.show()}
            val safety=AccountSafetyStore.pending(svc)
            val readiness=if(!copyVeto.clear())DeviceReadyResult(false,DailyNativePosition.COPY_HOLD)
                else if(safety==null)NativeDailyLaunch.readiness(passive,{NativeDailyLaunchRecovery.awakeUnlocked(svc)}){DeviceReady.ensure(svc,run)}
                else DeviceReadyResult(false,"account_safety_human_required")
            if(!readiness.ready)result=if(copyVeto.held)DailyNativePosition.heldOutcome()
                else RoutineOutcome("BLOCKED",if(safety!=null)AccountSafety.message(svc) else readiness.reason,emptyMap())
            else {
                /* No multi-hour wake hold: native readiness and active UI ownership remain bounded. */
                val nativeEntry=if(!copyVeto.clear())NativeDailyLaunch.Result.HOLD
                    else if(challengesOnly||!passive)NativeDailyLaunch.Result.NONE
                    else NativeDailyLaunchRecovery.resume(svc,date,run,copyVeto=copyVeto){exitFence.nativeLaunchSent()}
                val held=nativeEntry==NativeDailyLaunch.Result.HOLD
                nativeReviewOnly=nativeEntry==NativeDailyLaunch.Result.REVIEW_ONLY
                if(passive&&!held){exitFence.deviceActionOrSequenceStarted();overlay.show()}
                if(passive&&!held&&!currentAggregatePending()&&nativeEntry==NativeDailyLaunch.Result.NONE&&copyVeto.clear())
                    StalledAdRestart.recoverBlankDaily(svc,date,run,copyVeto=copyVeto)
                var outcome=if(!copyVeto.clear())DailyNativePosition.heldOutcome()
                    else if(RewardClaimPolicy.nativeRetained(svc,date))RewardClaimPolicy.heldOutcome()
                    else if(held)RoutineOutcome("BLOCKED","native_daily_launch_waiting_for_safe_home_or_official_foreground",emptyMap())
                    else RoutineSequence(port).run()
                var restarts=0
                // 11/19 (Gemini review H): each pass needs its own reserved restart of a distinct attempt (daily cap 12),
                // so the in-run budget follows that cap instead of stopping at 3 and waiting 10-120 min for an alarm.
                while(legacyApproval==null&&!held&&!nativeReviewOnly&&outcome.state=="BLOCKED"&&!AutoAccessibilityService.stopRequested&&restarts<StalledAdRestartPolicy.OPEN_AD_RESTART_LIMIT){
                    // The stage that stopped, not the last one run: travel can stop while ads still ran after it.
                    // Codex B18 gate (1): no restart loop over a limited video this run left unproven.
                    if(OrdinaryCardOpen.stoppedAtList(outcome.steps["CHALLENGES"])||
                        OrdinaryCardOpen.isolated(outcome.steps["CHALLENGES"])||
                        aggregateBlockedThisRound||currentAggregatePending()||SharedChallengeContinuation.held(outcome)||NativeResumeEpisode.held(outcome)||DailyNativePosition.waiting(outcome)||
                        RewardClaimPolicy.waiting(outcome)||RewardClaimPolicy.nativeRetained(svc,date)||
                        LimitedVideoHold.byRun(svc,date,run))break
                    val stage=if(outcome.detail.contains("MAX_BOOST_"))"MAX_BOOST" else outcome.steps.entries.firstOrNull{it.value.state=="BLOCKED"}?.key?:outcome.steps.keys.lastOrNull()?:break
                    if(!StalledAdRestart.recoverBlankDaily(svc,date,run,nativeLoadingProof,copyVeto)){
                        if(!copyVeto.clear()){outcome=DailyNativePosition.heldOutcome();break}
                        if(RewardClaimPolicy.nativeRetained(svc,date)){outcome=RewardClaimPolicy.heldOutcome();break}
                        val continuation=if(challengesOnly)NativeDailyLaunch.Result.NONE else NativeDailyLaunchRecovery.resume(svc,date,run,copyVeto=copyVeto)
                        if(!copyVeto.clear()){outcome=DailyNativePosition.heldOutcome();break}
                        if(RewardClaimPolicy.nativeRetained(svc,date)){outcome=RewardClaimPolicy.heldOutcome();break}
                        if(continuation==NativeDailyLaunch.Result.HOLD||continuation==NativeDailyLaunch.Result.REVIEW_ONLY||
                            !NativeDailyLaunch.repeatAfter(continuation)&&!StalledAdRestart.recover(svc,date,run,stage,copyVeto))break
                    }
                    restarts++
                    // Re-evaluate persisted tasks. Unknown rows and official resume proofs retain their original identity.
                    previous=RoutineStore.read(svc,date)
                    outcome=RoutineSequence(port).run()
                }
                // A day resumed by retries defers the startup step, so the badge video gets its one chance here, after everything else.
                if(!copyVeto.clear())outcome=DailyNativePosition.heldOutcome()
                else if(RewardClaimPolicy.nativeRetained(svc,date))outcome=RewardClaimPolicy.heldOutcome()
                else if(outcome.state!="BLOCKED"&&!AutoAccessibilityService.stopRequested&&TokyoDate.of()==date){
                    MedalVideoTask(svc).runOnce(run){copyVeto.clear()&&!RewardClaimPolicy.nativeRetained(svc,date)}
                    if(!copyVeto.clear())outcome=DailyNativePosition.heldOutcome()
                    else if(RewardClaimPolicy.nativeRetained(svc,date))outcome=RewardClaimPolicy.heldOutcome()
                }
                // Codex review B7: a stop or a date change during the badge video never leaves a saved DONE.
                result=RoutineFinalPolicy.settle(outcome,AutoAccessibilityService.stopRequested,TokyoDate.of()==date)
            }
            }
        }catch(e:kotlinx.coroutines.CancellationException){
            // Persist the stop (original attempts were already finished by their own finally blocks), then propagate.
            runCatching{
                val stopped=RoutineOutcome("STOPPED","执行已取消："+AutoAccessibilityService.stopReason.ifBlank{"lifecycle"}+"；原观看记录保留，未重播",emptyMap())
                val committed=RoutineStore.finish(svc,date,run,stopped,RoutineSummary.build(svc,date,stopped,run))
                UnifiedSweepJournal.terminal(svc,committed,sweepLinks.snapshot(),"CANCELLED_RETURN")
            }
            throw e
        }catch(e:Exception){
            val failed=RoutineOutcome(if(AutoAccessibilityService.stopRequested)"STOPPED" else "BLOCKED","执行中止："+(e.message?:e.javaClass.simpleName).take(140),emptyMap())
            val summary=RoutineSummary.build(svc,date,failed,run)
            val committed=RoutineStore.finish(svc,date,run,failed,summary)
            UnifiedSweepJournal.terminal(svc,committed,sweepLinks.snapshot(),"EXCEPTION_RETURN")
            Evidence.write(svc,"routine_"+run+"_result.json",RoutineStore.read(svc,date).toString())
            return failed to summary
        }finally{overlay.hide()}
        // Codex review B8 (2): decided once more right before it is saved (the summary build sits in between).
        val verdict=DayCompletion.judge(DayCompletion.facts(svc,date,Prefs.loadBlocking(svc)))
        val checked=if(result.state=="DONE"&&!challengesOnly&&!verdict.complete)
            result.copy(state="PARTIALLY_COMPLETED",detail="今日任务仍有待核对的证据")
            else result
        val settled=RoutineFinalPolicy.settle(checked,AutoAccessibilityService.stopRequested,TokyoDate.of()==date)
        val built=RoutineSummary.build(svc,date,settled,run)
        // Codex review B9: the last stop/date check and the save under the lock requestStop takes, so a stop can no longer land
        // between them. A result changed by that check gets its own short summary (never the finished one built before).
        val saved:RoutineOutcome;val summary:String
        val committed=synchronized(ReliableLedger){
            saved=RoutineFinalPolicy.settle(settled,AutoAccessibilityService.stopRequested,TokyoDate.of()==date)
            summary=if(saved.state==settled.state)built else RoutineFinalPolicy.changedSummary(saved)
            RoutineStore.finish(svc,date,run,saved,summary,evidenceComplete=!challengesOnly&&verdict.complete)
        }
        UnifiedSweepJournal.terminal(svc,committed,sweepLinks.snapshot(),"NORMAL_RETURN")
        Evidence.write(svc,"routine_"+run+"_result.json",RoutineStore.read(svc,date).toString())
        return saved to summary
    }
}
