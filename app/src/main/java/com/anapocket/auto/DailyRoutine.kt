package com.anapocket.auto

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

object RoutineStore {
    private fun sp(c:Context)=c.getSharedPreferences("ana_daily_routine_v1",Context.MODE_PRIVATE)
    @Synchronized fun read(c:Context,date:String=TokyoDate.of()):JSONObject?=sp(c).getString("day_"+date,null)?.let{JSONObject(it)}
    @Synchronized fun update(c:Context,date:String,runId:String,stage:String,state:String,detail:String,final:Boolean=false){
        val row=merged(read(c,date),date,runId,stage,state,detail,System.currentTimeMillis(),final)
        check(sp(c).edit().putString("day_"+date,row.toString()).commit()){ "routine_state_write_failed" }
    }
    /**
     * The day row after one step update: the same run keeps its earlier steps, a new run starts a fresh row. Pure.
     * Codex review B8: a step's result stays in `steps` (and `stageState`); the day's own `state` is RUNNING until [finish]
     * publishes the final, re-checked outcome, so a step's DONE never reads as a finished day (a crash after it included).
     */
    fun merged(prev:JSONObject?,date:String,runId:String,stage:String,state:String,detail:String,now:Long,final:Boolean=false):JSONObject{
        val row=prev?.takeIf{it.optString("runId")==runId}?:JSONObject().put("date",date).put("runId",runId).put("startedAt",now).put("steps",JSONObject())
        row.put("stage",stage).put("state",if(final)state else "RUNNING").put("stageState",state).put("detail",detail).put("updatedAt",now)
        row.getJSONObject("steps").put(stage,JSONObject().put("state",state).put("detail",detail).put("at",now))
        return row
    }
    @Synchronized fun finish(c:Context,date:String,runId:String,outcome:RoutineOutcome,summary:String,evidenceComplete:Boolean=false){
        val now=System.currentTimeMillis()
        val row=merged(read(c,date),date,runId,outcome.state,outcome.state,outcome.detail,now,final=true)
            .put("summary",summary).put("finishedAt",now).put("evidenceComplete",evidenceComplete)
        val a=JSONArray(sp(c).getString("history","[]"));a.put(row)
        val keep=JSONArray();for(i in (a.length()-20).coerceAtLeast(0) until a.length())keep.put(a.getJSONObject(i))
        check(sp(c).edit().putString("day_"+date,row.toString()).putString("history",keep.toString()).commit())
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
    private var pendingDailyExit:(()->Boolean)?=null
    internal fun adAllowsCleanup()=pendingDailyExit?.invoke()!=true
    /** H14 X5: [date] is the routine's frozen run day (the caller's); `sameDate()` still stops the run at midnight. */
    suspend fun run(run:String,manual:Boolean,challengesOnly:Boolean=false,date:String=TokyoDate.of(),trigger:String=""):Pair<RoutineOutcome,String>{
        val settings=Prefs.loadBlocking(svc)
        val overlay=OverlayKeeper(svc)
        var limitedTried=false
        var limitedPageUnopened=false
        var startupWaitingForAds=false
        // #27 ①: the travel step ran (not only waited for its 再開 owner) in any pass; its open attempts are isolated this pass.
        var travelRan=false;var travelIsolated=false
        var cappedHandoff:(()->Boolean)?=null
        var quotaHeld=false
        val travelController=ChallengeTaskController(svc)
        // Snapshot before this run's STARTUP progress replaces the previous run's steps.
        var previous=RoutineStore.read(svc,date)
        val port=object:RoutinePort{
            override fun connected()=AutoAccessibilityService.isConnected()
            override fun stopped()=AutoAccessibilityService.stopRequested
            override fun sameDate()=TokyoDate.of()==date
            override suspend fun progress(stage:String,result:RoutineStepResult){
                RunForegroundService.start(svc,result.detail)
                RoutineStore.update(svc,date,run,stage,if(result.state=="RUNNING")"RUNNING" else result.state,result.detail)
                AnaProcessRecovery.routineProgress(svc,RoutineStore.read(svc,date))
                Logger.i("ROUTINE","run=$run stage=$stage state="+result.state+" "+result.detail)
            }
            private suspend fun startupWithChallengeResume(allowLogin:Boolean):StartupResult {
                val flow=StartupFlow(svc)
                val result=flow.prepare(run,allowLoginSubmission=allowLogin)
                if(result.ok)return result
                val prompt=result.reason==StartupAdSequence.CHALLENGE_RESUME
                if(prompt)Logger.i("ROUTINE","run=$run startup_challenge_resume_pending")
                val resumed=try {
                    // 12/29: what no travel card owns may be a limited card's Boost left unfinished.
                    LimitedBoostStep.resumeLeftover(svc,run,date)||prompt&&ChallengeTaskController(svc).resumeAtRoutineStartup(run,date)
                } catch(t:kotlinx.coroutines.CancellationException){throw t}
                catch(t:IllegalStateException){
                    Logger.w("ROUTINE","run=$run startup_challenge_resume_guard_stopped");false
                }
                if(!resumed)return if(prompt)result.copy(reason="startup_challenge_resume_unconfirmed") else result
                // Once per routine. The login row (if an ad was already sent) is retained and never replayed.
                return flow.prepare(run+"_after_challenge_resume",launch=false,allowLoginSubmission=allowLogin)
            }
            override suspend fun startup():RoutineStepResult{
                cappedHandoff=null;quotaHeld=false
                // 12/29: also after a deferred startup: the travel recovery that follows refuses to act under a hold.
                return startupStep().also{releaseEarlierLimited()}
            }
            private suspend fun releaseEarlierLimited()=try{LimitedBoostStep.releaseEarlier(svc,run,date)}
                catch(t:kotlinx.coroutines.CancellationException){throw t}
                catch(t:Exception){Logger.w("ROUTINE","run=$run limited_hold_release_failed "+t.javaClass.simpleName)}
            private suspend fun startupStep():RoutineStepResult{
                if(!challengesOnly)try{
                    TomorrowReserveStep.resumeBeforeDaily(svc,settings,date,run)
                }catch(t:kotlinx.coroutines.CancellationException){throw t}
                catch(t:Exception){Logger.w("ROUTINE","run=$run visible_reservation_resume_stopped "+t.javaClass.simpleName)}
                // 12/29: a limited card's Boost or maximum dialog still open is finished before the travel journal looks at it.
                if(!challengesOnly)try{LimitedBoostStep.resumeLeftover(svc,run,date)}
                catch(t:kotlinx.coroutines.CancellationException){throw t}
                catch(t:Exception){Logger.w("ROUTINE","run=$run limited_boost_leftover_stopped "+t.javaClass.simpleName)}
                // R5b review 7: closing last evening's reservation dialog can leave ANA's check-in offer in front while today's
                // max journal waits (its dialog no longer on screen): the check-in goes first, the journal continues after it.
                val checkinFirst=!MaxBoostCoordinator.visible(svc)&&ReserveHandover.hasHandover(svc,date)&&!ReserveHandover.dialogVisible(svc)&&
                    ReserveHandover.checkinInFront(svc)
                if(!checkinFirst&&(MaxBoostCoordinator.visible(svc)||MaxBoostCoordinator.hasPending(svc,date)))return RoutineStepResult("DEFERRED","先完成已升满挑战的确认和分类恢复，不重新观看广告")
                val existingChallenge=TravelSelection.hasSelectedPending(svc,date)||TravelSelection.hasUnresolvedAd(svc,date)
                if(existingChallenge){
                    val recovery=travelController.recoverParkedAtStartup(run,date)
                    ParkedResumeStartup.waitStep(recovery)?.let{return it}
                    if(travelController.parkedTravelPending())return RoutineStepResult("DEFERRED","verified_resume_handed_to_travel")
                }
                if(RoutineRecoveryNavigation.reviewChallengeFirst(challengesOnly,existingChallenge))return RoutineStepResult("DEFERRED","先核对原出行观看及官方续接入口，未启动新的签到广告")
                if(challengesOnly){val r=startupWithChallengeResume(false);return RoutineStepResult(if(r.ok)"REVIEW_ONLY" else "BLOCKED",if(r.ok)"仅重新核对出行任务；签到记录保留" else r.reason,r.ok)}
                if(TravelSelection.hasSelectedPending(svc,date)||TravelSelection.hasUnresolvedAd(svc,date))return RoutineStepResult("DEFERRED","先恢复已记录的出行任务，未启动新的签到广告")
                startupWaitingForAds=AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity)&&DailyViewingStore.couldBeInFlight(svc,date)
                if(startupWaitingForAds)
                    return RoutineStepResult("DEFERRED","先核对已预留的每日广告，未重新打开观看")
                val checked=startupWithChallengeResume(true)
                val result=if(checked.ok&&checked.loginState=="UNCONFIRMED"&&StartupFlow(svc).reconcileLoginHistory(run,date))
                    checked.copy(loginState="REWARD_CONFIRMED") else checked
                // Monthly badge video: once a day, bounded, never fails the startup step. R5b review 8: not ahead of a pending
                // max journal (check-in-first path); the end-of-run chance below takes it.
                if(result.ok&&!checkinFirst)MedalVideoTask(svc).runOnce(run)
                return RoutineStepResult(if(result.ok)result.loginState else "BLOCKED",if(result.ok)LoginBonusStore.label(svc,date) else result.reason,result.ok)
            }
            override suspend fun challenges():RoutineStepResult{
                travelIsolated=false
                val latest=Prefs.loadBlocking(svc)
                fun openHandover(): List<JSONObject> {
                    val rows = ChallengeStore.rows(svc, date)
                    return HomeStatusPolicy.handoverOpen((0 until rows.length()).map { rows.getJSONObject(it) }, date)
                }
                val handover = openHandover()
                val routineRows = ChallengeStore.rows(svc,date)
                val ownerReview = (0 until routineRows.length()).map{routineRows.getJSONObject(it)}.filter {
                    ReserveHandoverMax.needsOwnerRoute(it,date,MaxBoostCompletionStore.phase(svc,date,it.optString("key")))
                }
                val handoverReview=(handover+ownerReview).distinctBy{it.optString("key")}
                if (Cat.values().any{latest.catOn(it)}&&!travelController.parkedTravelPending()&&handoverReview.isNotEmpty() && CardIdentityAccess.missing(svc).isEmpty() && !ChallengeStore.blocksIndependentNavigation(svc, date)) {
                    try {
                        ChallengeTaskController(svc).reviewHandoverMax(run, date, handoverReview)
                        ChallengeTaskController(svc).auditUnconfirmedReservations(run, date)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Logger.w("ROUTINE","run=$run handover_detail_review_incomplete "+e.message.orEmpty().take(120))
                    }
                }
                fun includeHandover(result: RoutineStepResult, handoverLeft: List<JSONObject> = openHandover()): RoutineStepResult =
                    if(handoverLeft.isEmpty() || result.state !in setOf("DONE","ALREADY_DONE","PARTIALLY_COMPLETED")) result
                    else result.copy(state="PARTIALLY_COMPLETED",detail=result.detail+"；预约交接待核对 "+handoverLeft.size+" 张")
                val completionPending=MaxBoostCoordinator.hasPending(svc,date)||MaxBoostCoordinator.visible(svc)
                val configured=TravelSelectionPolicy.queue(TravelSelectionPolicy.categoryOrder,latest)
                val pending=travelController.parkedTravelPending()||completionPending||ChallengeStore.blocksIndependentNavigation(svc,date)
                val proofs=configured.associateWith{ChallengeScanStore.resumeState(svc,date,it,latest.kmOf(it))}
                val reused=configured.filter{cat->
                    RoutinePolicy.reuseChallenges(TokyoDate.of()==date,!challengesOnly&&latest.dayToday&&!latest.dayTomorrow,
                        proofs[cat]!=null,pending)
                }.toSet()
                val partialReuse=reused.any{proofs[it]=="PARTIALLY_COMPLETED"}
                val selected=configured.filterNot{it in reused}
                if(reused.isNotEmpty())Logger.i("ROUTINERESUME","run=$run same_day_reused_categories="+reused.joinToString(","){it.name+":"+proofs[it]}+" skip_reused_category_ui=true remaining="+selected.joinToString(","){it.name})
                Cat.values().filter{!latest.catOn(it)}.forEach{TravelSelection.audit(svc,date,run,it)}
                if(RoutinePolicy.travelYieldsToAds(Cat.values().any{latest.catOn(it)},completionPending))
                    return RoutineStepResult("DISABLED_BY_USER","出行分类全部取消；签到与每日广告按原设置继续"+if(TravelSelection.hasUnresolvedAd(svc,date))"；原出行观看保持待核对，未重播" else "")
                if(selected.isEmpty()&&!pending){
                    if(partialReuse&&!ChallengeTaskController(svc).isolateForIndependentDaily(run+"_reuse_isolated",date))
                        return RoutineStepResult("BLOCKED","已隔离的出行观看仍需安全原生页面；未重播广告",false)
                    return includeHandover(RoutineStepResult(if(partialReuse)"PARTIALLY_COMPLETED" else "ALREADY_DONE",
                        if(partialReuse)"完整扫描已保存；隔离项仍UNKNOWN，未重复扫描或观看" else "已开启的交通任务范围已处理，未重复观看"))
                }
                var result=travelController.run("CH"+java.util.UUID.randomUUID().toString(),selected,allCards=true,reuseCompleted=!challengesOnly,allowLogin=!challengesOnly,ordinaryDaily=!challengesOnly)
                // 11/24 00:03: ANA stayed open across midnight, STARTUP saw no login offer for 23 s, then the offer appeared and
                // blocked the travel scan. The ADS gate later handled the same offer; do that here once and scan again.
                if(LateLoginPolicy.retry(result.detail,LoginBonusStore.read(svc,date)?.optString("state"),
                        OfficialAdStore.attempts(svc,date).any{!it.terminal},challengesOnly)){
                    val gate=StartupFlow(svc).prepare(run+"_late_login",launch=false)
                    Logger.i("ROUTINE","run=$run late_login_offer ok="+gate.ok+" login="+gate.loginState+" "+gate.reason)
                    if(gate.ok)result=ChallengeTaskController(svc).run("CH"+java.util.UUID.randomUUID().toString(),selected,allCards=true,reuseCompleted=true,allowLogin=!challengesOnly,ordinaryDaily=!challengesOnly)
                }
                if(result.detail.contains(ParkedResumeStartup.WAIT_REASON))
                    return RoutineStepResult("BLOCKED",ParkedResumeStartup.WAIT_REASON,false)
                travelRan=true
                val maxBoost=MaxBoostDialogPolicy.blocksRoutine(result.detail,MaxBoostCoordinator.hasPending(svc,date)||MaxBoostCoordinator.visible(svc))
                val independent=ChallengeStore.blocksIndependentNavigation(svc,date)
                if(!result.continueRun||independent||maxBoost){
                    val open=TravelSelection.hasUnresolvedAd(svc,date)
                    val others=RoutinePolicy.adsAfterBlockedTravel(open,independent,maxBoost,latest.adEnabled)
                    // #27 ① (user 12/19): an open travel attempt holds only its own card when ANA's own 参加中 list, read on a
                    // clean native page, can isolate it; the travel step stays BLOCKED and the other tasks of this run go on.
                    val isolated=HeldTravelAdPolicy.tryIsolation(maxBoost,challengesOnly,independent,others)&&
                        try{ChallengeTaskController(svc).isolateForIndependentDaily(run+"_travel_blocked",date)&&
                            !ChallengeStore.blocksIndependentNavigation(svc,date)}
                        catch(e:kotlinx.coroutines.CancellationException){throw e}
                        catch(e:Exception){Logger.w("ROUTINE","run=$run travel_blocked_isolation_failed "+e.javaClass.simpleName);false}
                    travelIsolated=isolated
                    if(isolated)Logger.i("ROUTINE","run=$run travel_blocked_isolated other_tasks_continue")
                    return RoutineStepResult("BLOCKED",result.detail,others||isolated)
                }
                return includeHandover(if(partialReuse&&result.state in setOf("DONE","ALREADY_DONE"))
                    result.copy(state="PARTIALLY_COMPLETED") else result)

            }
            // H14 R4e 接限定任务, R4h order (user 12/03): sign-in → regular travel → limited → 25 ads → rewards. Only when ticked,
            // once per run (retried passes do not rescan), only after a settled travel step, bounded, never changes the day's state.
            override suspend fun limited(travel:RoutineStepResult?):RoutineStepResult?{
                if(limitedTried)return null
                val ticked=Prefs.loadBlocking(svc).limitedEnabled
                if(!ticked)return null
                if(challengesOnly)return LimitedStepReport.deferredRescan()
                // 12/03 review: ticked but not started is recorded (a later pass of this run may still start it), never left absent.
                if(!LimitedStepGate.mayRun(travel?.state.orEmpty(),AutoAccessibilityService.stopRequested,TokyoDate.of()==date,true,travelIsolated||CardIdentityAccess.onlyReason(travel)))
                    return LimitedStepReport.notStarted(travel?.state.orEmpty())
                // 12/17: one full check a day, as on a day without retries; a run the user starts always checks.
                if(!manual&&LimitedStepReport.checkedToday(LimitedStepReport.rowsNewestFirst(previous,RoutineStore.history(svc)),date)){
                    limitedTried=true
                    Logger.i("LIMITED","run=$run checked_today no_rescan")
                    return LimitedStepReport.alreadyChecked()
                }
                limitedTried=true
                progress("LIMITED",RoutineStepResult("RUNNING",RoutinePolicy.stageLabel("LIMITED")))
                return try{
                    // No new card after LimitedPort.expired; a card being boosted is finished, never cut off mid-ad.
                    val s=kotlinx.coroutines.withTimeoutOrNull(45*60_000L){LimitedTaskStep.run(svc,run,date)}
                    if(s==null){Logger.w("LIMITED","run=$run time_budget_reached");LimitedBoostStep.putDown(svc,run,date);RoutineStepResult("LIMIT_REACHED","限定任务 45 分钟上限已到，剩余下次再接")}
                    else {
                        limitedPageUnopened=s.noPageOpened
                        LimitedStepReport.step(s)
                    }
                }catch(e:kotlinx.coroutines.CancellationException){throw e}
                catch(e:Exception){Logger.w("LIMITED","run=$run step_failed "+e.javaClass.simpleName+" "+e.message.orEmpty().take(120));RoutineStepResult("UNCONFIRMED","限定任务未完成："+e.javaClass.simpleName)}
            }
            override suspend fun ads():RoutineStepResult{
                if(challengesOnly)return RoutineStepResult("UNCHANGED","本次仅补扫出行；每日广告未执行，原记录保留")
                if(!settings.adEnabled)return RoutineStepResult("DISABLED","每日广告已在设置中关闭")
                // Codex B18 gate (1): this run left a limited video join unproven: no daily ad may take over what it left.
                if(LimitedVideoHold.byRun(svc,date,run))return RoutineStepResult("BLOCKED","限定任务的广告参加未确认收尾，本轮不进每日广告；未重播",false)
                // A later run of the same day: a leftover ad window is never taken as a daily ad.
                if(LimitedVideoHold.active(svc,date)&&AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity))
                    return RoutineStepResult("BLOCKED","限定任务留下的广告界面仍在前台，本轮不进每日广告；未重播",false)
                if(DailyViewingStore.read(svc,date).done)
                    return RoutineStepResult("ALREADY_DONE","ANA 官方已提示今日达到观看上限")
                if(!manual&&DailyViewingStore.read(svc,date).stopped)
                    return RoutineStepResult("BLOCKED","每日广告暂停中，稍后单独再试")
                if(!DailyViewingStore.couldBeInFlight(svc,date)){
                    val gate=StartupFlow(svc).prepare(run+"_before_ads",launch=false)
                    if(!gate.ok)return RoutineStepResult("BLOCKED",gate.reason,false)
                }
                releaseEarlierLimited()
                val child="AD"+java.util.UUID.randomUUID().toString()
                val controller=DailyAdTaskController(svc)
                val r=controller.run(child,resume=manual)
                DailyAdStore.saveResult(svc,r)
                if(r.limitReached){
                    cappedHandoff={controller.mayLeaveQuota(child)}
                    pendingDailyExit={controller.viewingLimitStillVisible()&&!controller.mayLeaveQuota(child)}
                }
                val safe=if(!r.limitReached)false else controller.mayLeaveQuota(child)
                quotaHeld=r.limitReached&&!safe&&(startupWaitingForAds||limitedPageUnopened||controller.viewingLimitStillVisible())
                val status=if(r.limitReached)"LIMIT_REACHED" else if(r.stopped)"STOPPED" else "BLOCKED"
                val message=if(r.limitReached)"已完成（ANA官方上限）" else "未完成"+r.detail.takeIf{it.isNotBlank()}?.let{"；"+TelegramText.reason(it)}.orEmpty()
                return RoutineStepResult(status,message,!quotaHeld&&(safe||!DailyViewingStore.couldBeInFlight(svc,date)))
            }
            override suspend fun afterAds(travel:RoutineStepResult?):Map<String,RoutineStepResult>{
                if(challengesOnly||!settings.adEnabled||(!startupWaitingForAds&&!limitedPageUnopened))return emptyMap()
                fun live()=connected()&&!stopped()&&sameDate()&&!LimitedVideoHold.active(svc,date)
                val settled=linkedMapOf<String,RoutineStepResult>()
                if(!DailyViewingStore.read(svc,date).done)return emptyMap()
                if(!live()||cappedHandoff?.invoke()!=true){
                    quotaHeld=true
                    val stage=if(startupWaitingForAds)"STARTUP" else "LIMITED"
                    val held=RoutineStepResult("BLOCKED","official_limit_handoff_unverified",false)
                    progress(stage,held)
                    return mapOf(stage to held)
                }
                if(startupWaitingForAds&&live()){
                    // The original daily receipt is safe to leave. Re-enter startup once so a retained
                    // review row cannot postpone this day's sign-in until the next scheduled run.
                    progress("STARTUP",RoutineStepResult("RUNNING",RoutinePolicy.stageLabel("STARTUP")))
                    val step=startupStep()
                    val result=if(step.state=="DEFERRED")step.copy(state="BLOCKED",continueRun=false) else step
                    if(!result.continueRun)quotaHeld=true
                    settled["STARTUP"]=result
                    progress("STARTUP",result)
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
            override suspend fun rewards(blockedBefore:Boolean):RoutineStepResult{
                val latest=Prefs.loadBlocking(svc)
                if(latest.rewardEnabled&&quotaHeld)return RoutineStepResult("DEFERRED","official_limit_handoff_unverified")
                if(!latest.rewardEnabled)return RoutineStepResult("DISABLED","领取报酬未开启")
                if(challengesOnly)return RoutineStepResult("UNCHANGED","本次仅处理出行；领取报酬留到下次")
                if(LimitedVideoHold.byRun(svc,date,run))return RoutineStepResult("DEFERRED","限定任务的广告参加未确认收尾，领取报酬留到之后继续")
                // An open ad, a viewing still in flight or a safety check is never walked away from. A settled stop (11/24: a daily
                // UNKNOWN kept without replay) no longer defers the rewards: they expire, and that stop lasts the whole day.
                if(!RewardClaimPolicy.mayRun(MaxBoostCoordinator.visible(svc),AccountSafetyStore.pending(svc)!=null,
                        // #27 ①: attempts isolated on ANA's clean native page this run hold only their own card.
                        DailyViewingStore.couldBeInFlight(svc,date),TravelSelection.hasUnresolvedAd(svc,date)&&!travelIsolated,
                        AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity)))
                    return RoutineStepResult("DEFERRED","前面的任务还没处理完，领取报酬留到之后继续")
                if(blockedBefore)Logger.i("ROUTINE","run=$run rewards after a settled stop; no open ad or viewing")
                return RewardClaimTask(svc).run(run,date,RewardRange.of(latest.rewardRange))
            }
        }
        val result:RoutineOutcome
        try{
            overlay.show()
            val safety=AccountSafetyStore.pending(svc)
            val readiness=if(safety==null)DeviceReady.ensure(svc,run) else DeviceReadyResult(false,"account_safety_human_required")
            if(!readiness.ready)result=RoutineOutcome("BLOCKED",if(safety!=null)AccountSafety.message(svc) else readiness.reason,emptyMap())
            else {
                // #27 ② then ① (user 12/19): an automatic retry starts from a closed ANA; a Boost attempt open through two
                // unfinished runs is set aside as result unknown before any step reads the ledger.
                try{RetryCleanStart.run(svc,trigger,run,date)}catch(e:kotlinx.coroutines.CancellationException){throw e}
                catch(e:Exception){Logger.w("RETRY","run=$run clean_start_failed "+e.javaClass.simpleName)}
                try{HeldTravelAds.release(svc,date,run)}catch(e:Exception){Logger.w("HELD","run=$run release_failed "+e.javaClass.simpleName)}
                /* No multi-hour wake hold: native readiness and active UI ownership remain bounded. */
                var outcome=RoutineSequence(port).run();var restarts=0
                // 11/19 (Gemini review H): each pass needs its own reserved restart of a distinct attempt (daily cap 12),
                // so the in-run budget follows that cap instead of stopping at 3 and waiting 10-120 min for an alarm.
                while(outcome.state=="BLOCKED"&&!AutoAccessibilityService.stopRequested&&restarts<StalledAdRestartPolicy.OPEN_AD_RESTART_LIMIT){
                    // The stage that stopped, not the last one run: travel can stop while ads still ran after it.
                    // Codex B18 gate (1): no restart loop over a limited video this run left unproven.
                    if(LimitedVideoHold.byRun(svc,date,run)||outcome.detail==ParkedResumeStartup.WAIT_REASON)break
                    val stage=if(outcome.detail.contains("MAX_BOOST_"))"MAX_BOOST" else outcome.steps.entries.firstOrNull{it.value.state=="BLOCKED"}?.key?:outcome.steps.keys.lastOrNull()?:break
                    if(stage=="ADS"||!StalledAdRestart.recover(svc,date,run,stage))break
                    restarts++
                    // Re-evaluate persisted tasks. Unknown rows and official resume proofs retain their original identity.
                    previous=RoutineStore.read(svc,date)
                    outcome=RoutineSequence(port).run()
                }
                // A day resumed by retries defers the startup step, so the badge video gets its one chance here, after everything else.
                if(outcome.state!="BLOCKED"&&!AutoAccessibilityService.stopRequested&&TokyoDate.of()==date)MedalVideoTask(svc).runOnce(run)
                // User 12/24: cards set aside today are read once on ANA's own list, after everything else; it never fails the run.
                if(SetAsideReviewPolicy.mayRun(outcome.steps["CHALLENGES"]?.state,challengesOnly)&&!quotaHeld&&adAllowsCleanup())try{
                    kotlinx.coroutines.withTimeoutOrNull(SetAsideReviewPolicy.BUDGET_MS){ChallengeTaskController(svc).reviewSetAside(run,date);true}
                        ?:Logger.w("ASIDE","run=$run time_budget_reached")
                }catch(e:kotlinx.coroutines.CancellationException){throw e}
                catch(e:Exception){Logger.w("ASIDE","run=$run review_failed "+e.javaClass.simpleName+" "+e.message.orEmpty().take(120))}
                // Codex review B7: a stop or a date change during the badge video never leaves a saved DONE.
                result=RoutineFinalPolicy.settle(outcome,AutoAccessibilityService.stopRequested,TokyoDate.of()==date)
            }
        }catch(e:kotlinx.coroutines.CancellationException){
            // Persist the stop (original attempts were already finished by their own finally blocks), then propagate.
            runCatching{
                val stopped=RoutineOutcome("STOPPED","执行已取消："+AutoAccessibilityService.stopReason.ifBlank{"lifecycle"}+"；原观看记录保留，未重播",emptyMap())
                RoutineStore.finish(svc,date,run,stopped,RoutineSummary.build(svc,date,stopped,run))
            }
            throw e
        }catch(e:Exception){
            val failed=RoutineOutcome(if(AutoAccessibilityService.stopRequested)"STOPPED" else "BLOCKED","执行中止："+(e.message?:e.javaClass.simpleName).take(140),emptyMap())
            val summary=RoutineSummary.build(svc,date,failed,run)
            RoutineStore.finish(svc,date,run,failed,summary)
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
        synchronized(ReliableLedger){
            saved=RoutineFinalPolicy.settle(settled,AutoAccessibilityService.stopRequested,TokyoDate.of()==date)
            summary=if(saved.state==settled.state)built else RoutineFinalPolicy.changedSummary(saved)
            RoutineStore.finish(svc,date,run,saved,summary,evidenceComplete=!challengesOnly&&verdict.complete)
        }
        try{HeldTravelAds.afterRun(svc,date,run,saved.state,travelRan)}catch(e:Exception){Logger.w("HELD","run=$run count_failed "+e.javaClass.simpleName)}
        Evidence.write(svc,"routine_"+run+"_result.json",RoutineStore.read(svc,date).toString())
        return saved to summary
    }
}
