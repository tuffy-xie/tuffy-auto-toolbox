package com.anapocket.auto

import android.content.Context
import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay
import org.json.JSONObject

object LoginHistoryPolicy {
    const val SOURCE = "native_login_points_history_exact_jst_day"

    fun eligible(row: JSONObject, date: String) =
        row.optString("date") == date && row.optString("state") == "UNCONFIRMED" &&
            row.optString("runId").isNotBlank() && row.optLong("startedAt") > 0 &&
            row.optString("dispatchPhase") == "DISPATCHED" && row.optBoolean("adDepartureObserved") &&
            !row.optBoolean("rewardConfirmed") && !row.optBoolean("completed")

    fun credit(date: String, groupDate: String?, label: String, amount: String?): Int? {
        if (label != "ログインボーナス" || !AnaCalendarDate.same(groupDate, date)) return null
        return amount?.replace(",", "")?.removeSuffix("pt")?.trim()?.toIntOrNull()?.takeIf { it > 0 }
    }
}

object LoginBonusStore {
    private fun sp(c:Context)=c.getSharedPreferences("ana_login_bonus_v1",Context.MODE_PRIVATE)
    @Synchronized fun read(c:Context,date:String):JSONObject?=ReliableLedger.read(c,"login",date,"day"){sp(c).getString("day_"+date,null)}?.let{JSONObject(it)}
    fun readForDisplay(c:Context,date:String):JSONObject?=
        ReliableLedger.readForDisplay(c,"login",date,"day"){sp(c).getString("day_"+date,null)}?.let{JSONObject(it)}
    @Synchronized fun save(c:Context,date:String,row:JSONObject){ReliableLedger.put(c,"login",date,"day",row.toString())}
    @Synchronized fun reserve(c:Context,date:String,run:String):JSONObject? {
        val old=read(c,date)
        if(TokyoDate.of()!=date || !StartupPolicy.canReserveLogin(date,old?.optString("date"),old?.optString("state")))return null
        return JSONObject().put("runId",run).put("date",date).put("state","AD_OPENING").put("startedAt",System.currentTimeMillis())
            .put("completed",false).put("rewardConfirmed",false).put("dispatchPhase","RESERVED").also{save(c,date,it)}
    }
    @Synchronized fun confirmHistory(c:Context,date:String,original:JSONObject,points:Int):Boolean {
        val row = read(c,date) ?: return false
        if (TokyoDate.of()!=date || !LoginHistoryPolicy.eligible(row,date) || points <= 0 ||
            row.optString("runId") != original.optString("runId") || row.optLong("startedAt") != original.optLong("startedAt"))
            return false
        save(c,date,row.put("state","REWARD_CONFIRMED").put("completed",true).put("rewardConfirmed",true)
            .put("previousFailure",row.optString("reason")).put("originalFinishedAt",row.optLong("finishedAt"))
            .put("historyCheckedAt",System.currentTimeMillis()).put("historyPoints",points).put("evidence",LoginHistoryPolicy.SOURCE))
        return true
    }
    fun label(c:Context,date:String):String {
        val row = readForDisplay(c,date)
        return when(row?.optString("state")){
            "REWARD_CONFIRMED"->if(row?.optString("evidence")==LoginHistoryPolicy.SOURCE)"ANA积分履历已确认签到到账" else "领奖广告回执已确认"
            "AD_OPENING","AD_PLAYING"->"领奖广告处理中"
            "UNCONFIRMED","FAILED"->"领奖结果待核对"
            "NOT_PRESENT"->"本次未出现签到弹窗"
            else->"首次打开时自动检查"
        }
    }
}

data class StartupResult(val ok:Boolean,val loginState:String,val closedPopups:Int,val reason:String="")

/** Called only at navigation boundaries, never in the middle of a reserved challenge/daily ad. */
class StartupFlow(private val svc:AutoAccessibilityService) {
    private val ui=Ui(svc)
    private val close=AdUiClose(svc)
    private val pkg=StartupPolicy.ANA
    private fun nodes()=ui.foregroundNodes().filter{it.isVisibleToUser}
    private fun labels()=nodes().map{ui.label(it)}
    private fun challengeResumeVisible(ns:List<AccessibilityNodeInfo> = nodes()):Boolean =
        ui.currentPackage()==pkg && ns.any {
            it.viewIdResourceName=="android:id/message" && ui.label(it)==ReserveHandover.RESUME_MESSAGE
        }
    private fun ids()=nodes().mapNotNull{it.viewIdResourceName?.takeIf{v->v.startsWith(pkg+":id/")}?.substringAfterLast('/')}.toSet()
    private fun blocked()=AutoAccessibilityService.stopRequested || !AutoAccessibilityService.isConnected() ||
        (svc.getSystemService(Context.KEYGUARD_SERVICE) as android.app.KeyguardManager).isKeyguardLocked
    private suspend fun proof(run:String,tag:String,detail:String){
        val name="startup_"+run+"_"+tag+"_"+System.currentTimeMillis()
        Evidence.write(svc,name+".txt",detail+"\nJST="+TokyoDate.time()+"\n"+ui.dump())
        Evidence.capture(svc,ui,name+".png")
    }
    private fun node(id:String)=nodes().singleOrNull{it.isEnabled && it.viewIdResourceName==pkg+":id/"+id}
    private fun loginButton():AccessibilityNodeInfo? {
        val observed=nodes();val ls=observed.map{ui.label(it)}
        val ids=observed.mapNotNull{it.viewIdResourceName?.takeIf{v->v.startsWith(pkg+":id/")}?.substringAfterLast('/')}.toSet()
        val id=StartupPolicy.loginClaimId(ui.currentPackage(),ls,ids)?:return null
        return observed.singleOrNull{it.isEnabled&&it.viewIdResourceName==pkg+":id/"+id&&
            (id!="bonus_point"||StartupPolicy.loginVideoClaim(ui.label(it)))}
    }
    private suspend fun tap(n:AccessibilityNodeInfo):Boolean{val r=Rect();n.getBoundsInScreen(r);return n.isVisibleToUser&&n.isEnabled&&r.width()>0&&r.height()>0&&ui.tap(r.centerX(),r.centerY())}
    private fun sdkSurface():Boolean {
        if(StartupPolicy.loginContext(ui.currentPackage(),labels()) || StartupPolicy.rewardReceipt(ui.currentPackage(),labels(),ids(),false))return false
        return ui.currentPackage()==pkg && (AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity) || close.isAdSurface() && !normal())
    }
    private fun normal():Boolean=ui.currentPackage()==pkg && labels().let{ls->!StartupPolicy.loginContext(pkg,ls)&&
        (ls.any{it in setOf("ホーム","ためる","参加可能","広告視聴")} && !AdSignals.receipt(ls) || HomeNavigationPolicy.nativeDetail(ui.currentPackage(),ls,ids()))}
    /** [recordLogin]=false (H14 R5 evening pass): navigation only, today's login record is never written. */
    suspend fun prepare(run:String, launch:Boolean=true,allowLoginSubmission:Boolean=true,recordLogin:Boolean=true,
        /** Steady reads of an ordinary page before it counts as clear; fewer only where ANA is already being used. */
        steadyReads:Int=6):StartupResult =
        // H14 X3 (Codex X1 review a1): while an evening reservation pass is active, every caller — including the home and
        // relaunch recovery paths that do not pass the flags — navigates only: no login submission, no login record.
        ReserveDay.active.let{p->prepareGated(run,launch,allowLoginSubmission&&p==null,recordLogin&&p==null,steadyReads)}
    private suspend fun prepareGated(run:String, launch:Boolean,allowLoginSubmission:Boolean,recordLogin:Boolean,steadyReads:Int):StartupResult {
        val date=AutoAccessibilityService.activeRoutineDay()?:TokyoDate.of()
        fun loginRow()=if(ReserveDay.active!=null)LoginBonusStore.readForDisplay(svc,date) else LoginBonusStore.read(svc,date)
        if(TokyoDate.of()!=date)return StartupResult(false,"BLOCKED",0,"手机日期已变化")
        if(!AccountSafety.authorize(svc,"startup"))return StartupResult(false,"BLOCKED",0,AccountSafety.message(svc))
        if(blocked())return StartupResult(false,"BLOCKED",0,"请亮屏解锁并开启无障碍")
        if(launch){
            ui.refreshCache()
            if(ui.currentPackage()!=pkg){
                val prior=loginRow()
                if(prior?.optString("state")=="UNCONFIRMED"){
                    // R5b review 2: an evening reservation pass never runs today's login recovery.
                    if(ReserveDay.active!=null)return StartupResult(false,"UNCONFIRMED",0,"reserve_pass_no_login_recovery")
                    if(StalledAdRestart.mayRelaunchLogin(svc,date)){
                        if(!ui.launchApp(pkg))return StartupResult(false,"UNCONFIRMED",0,"stalled_restart_relaunch_failed_no_replay")
                        delay(1800)
                    }else if(AdTaskReturn.restore(svc,date,run)){
                        // The original task came back.
                    }else if(StartupPolicy.mayFreshLaunchAfterFinishedLogin(date,prior.optString("date"),prior.optString("state"),prior.optLong("finishedAt"))){
                        Logger.w("STARTUP","run=$run prior_login_finished_unconfirmed fresh_launch=true no_replay")
                        if(!ui.launchApp(pkg))return StartupResult(false,"UNCONFIRMED",0,"finished_login_relaunch_failed_no_replay")
                        delay(1800)
                    }else return StartupResult(false,"UNCONFIRMED",0,"existing_login_task_unavailable_no_replay")
                }else {ui.launchApp(pkg);delay(1800)}
            }
            else Logger.i("STARTUP","run=$run ANA already foreground; launch skipped")
        }
        // R5b review 3: before today's check-in, a Boost dialog left by last evening's reservation (bound by ANA's own ids)
        // is only closed; anything it cannot bind is left to the flow below exactly as before.
        val handover=recordLogin&&ReserveDay.active==null&&ChallengeStore.rows(svc,date).let{a->(0 until a.length()).any{ReserveDay.handedOver(a.getJSONObject(it))}}
        var closed=0;var stable=0;var googleSeen=0;var googleBacks=0;var signedOutSeen=0
        if(handover){delay(1200);val r=ReserveHandover.closeLeftover(svc,run)
            if(r!=ReserveHandover.Close.NOT_OURS)closed++
            if(r==ReserveHandover.Close.CLOSED)proof(run,"reserve_handover_dialog_closed","close_only;ledger_unchanged")}
        var until=SystemClock.elapsedRealtime()+35_000L
        while(SystemClock.elapsedRealtime()<until){
            if(blocked()||TokyoDate.of()!=date)return StartupResult(false,"BLOCKED",closed,"已停止、锁屏或日期变化")
            ui.refreshCache()
            if(!AccountSafety.authorize(svc,"startup"))return StartupResult(false,"BLOCKED",closed,AccountSafety.message(svc))
            val observed=nodes();val ls=observed.map{ui.label(it)}
            if(challengeResumeVisible(observed))
                return StartupResult(false,"UNCONFIRMED",closed,StartupAdSequence.CHALLENGE_RESUME)
            val ok=observed.singleOrNull{it.viewIdResourceName=="android:id/button1"&&it.isEnabled&&it.isClickable}
            if(ok!=null&&StartupPolicy.leftoverLimitNotice(ui.currentPackage(),observed.singleOrNull{it.viewIdResourceName=="android:id/message"}?.let{ui.label(it)},
                    ui.label(ok),observed.any{it.viewIdResourceName in setOf("android:id/button2","android:id/button3")})){
                proof(run,"leftover_limit_notice_before_close","official_daily_limit_dialog;close_only;no_state_change")
                if(!tap(ok))return StartupResult(false,"BLOCKED",closed,"每日广告上限提示关闭失败")
                Logger.i("STARTUP","run=$run leftover_daily_limit_notice closed")
                closed++;if(closed>=6)return StartupResult(false,"BLOCKED",closed,"启动弹窗超过有界关闭次数")
                stable=0;until=maxOf(until,SystemClock.elapsedRealtime()+15_000L);delay(900);continue
            }
            val ii=observed.mapNotNull{it.viewIdResourceName?.takeIf{v->v.startsWith(pkg+":id/")}?.substringAfterLast('/')}.toSet()
            // R5b review 4/7: before the check-in, ad and receipt branches, a reservation's Boost dialog that shows up late is
            // closed the same bound way; a proven one that is not yet closed is retried here (bounded) and nothing else acts
            // on it. ANA's anonymous 「再開する」 that only a reservation can own is declined with its own 「やめる」.
            if(handover&&ReserveHandover.dialogVisible(svc)){
                val r=ReserveHandover.closeLeftover(svc,run)
                if(r!=ReserveHandover.Close.NOT_OURS){
                    if(r==ReserveHandover.Close.CLOSED)proof(run,"reserve_handover_dialog_closed_late","close_only;ledger_unchanged")
                    closed++;if(closed>=6)return StartupResult(false,"BLOCKED",closed,"预约遗留Boost弹窗超过有界关闭次数")
                    // The close and its verification used part of the window: recognise the check-in again, bounded.
                    stable=0;until=SystemClock.elapsedRealtime()+15_000L;delay(650);continue
                }
            }
            if(handover&&ls.contains(ReserveHandover.RESUME_MESSAGE)&&ReserveHandover.declineAnonymousResume(svc,run)){
                proof(run,"reserve_handover_anonymous_resume_declined","only_reservation_could_own;no_resume;ledger_unchanged")
                closed++;if(closed>=6)return StartupResult(false,"BLOCKED",closed,"预约遗留续接提示超过有界关闭次数")
                stable=0;until=SystemClock.elapsedRealtime()+15_000L;continue
            }
            if(StartupPolicy.maintenance(ui.currentPackage(),ls,ii)){
                proof(run,"ana_maintenance","official_maintenance_page;nothing_tapped;retry_waits_for_service")
                FaultStore.capture(svc,run,"startup","ana_maintenance")
                return StartupResult(false,"BLOCKED",closed,"ANA Pocket系统维护中（"+StartupPolicy.MAINTENANCE_TAG+"），稍后自动重试")
            }
            if(StartupPolicy.signedOut(ui.currentPackage(),ls,ii)){
                // Several reads: a signed-in start may pass over this page while it loads.
                if(++signedOutSeen<5){stable=0;delay(650);continue}
                proof(run,"ana_signed_out","welcome_page;nothing_tapped;waits_for_the_user")
                LoginApproval.request(svc,AutoAccessibilityService.currentRunId)
                return StartupResult(false,"BLOCKED",closed,"ANA Pocket已退出登录（"+StartupPolicy.SIGNED_OUT_TAG+"），等你在Telegram确认后登录")
            }else signedOutSeen=0
            val context=StartupPolicy.loginContext(ui.currentPackage(),ls);val login=StartupPolicy.loginOffer(ui.currentPackage(),ls,ii)
            // A known daily reward is never a generic dismissible popup, including transient/incomplete layouts.
            if(context&&!login){stable=0;delay(650);continue}
            // 12/06 01:02 (device): after the CAR 10km Max dialog was closed, Google's own page (gms OctarineActivity) came to
            // the front outside any live ad flow; this loop did not know it and the restore ended BLOCKED, and so did every
            // later pass. Seen on two reads in a row: one Back, at most two per prepare; nothing tapped, no reward inferred.
            if(GoogleAdPageReturnPolicy.page(ui.currentPackage(),AutoAccessibilityService.foregroundActivity)){
                googleSeen++
                if(googleSeen>=2){
                    if(googleBacks>=GoogleAdPageReturnPolicy.MAX_BACKS)return StartupResult(false,"BLOCKED",closed,"Google页面返回次数已达上限")
                    proof(run,"google_page_before_back","gms_octarine_in_front;navigation_only;no_reward_inferred;back="+(googleBacks+1))
                    googleBacks++;googleSeen=0
                    // Codex B15: the evidence write may suspend; the page is looked at once more right before the Back.
                    ui.refreshCache()
                    if(!GoogleAdPageReturnPolicy.page(ui.currentPackage(),AutoAccessibilityService.foregroundActivity)){stable=0;continue}
                    if(!ui.back())return StartupResult(false,"BLOCKED",closed,"Google页面返回失败")
                    stable=0;until=maxOf(until,SystemClock.elapsedRealtime()+15_000L);delay(1200);continue
                }
                stable=0;delay(650);continue
            }else googleSeen=0
            if(!context&&StartupPolicy.nativeBrowser(ui.currentPackage(),AutoAccessibilityService.foregroundActivity,ii)){
                val browserClose=node("close")?:return StartupResult(false,"BLOCKED",closed,"ANA内网页关闭控件不可用")
                proof(run,"native_browser_before_close","observed_ANA_WebViewActivity_toolbar;navigation_only;no_reward_claim")
                if(!ui.clickSemantic(browserClose))return StartupResult(false,"BLOCKED",closed,"ANA内网页关闭失败")
                closed++;if(closed>=6)return StartupResult(false,"BLOCKED",closed,"ANA内网页关闭次数已达上限")
                delay(900);stable=0;continue
            }
            if(login){
                val prior=loginRow()
                if(prior?.optString("state")=="REWARD_CONFIRMED"){
                    proof(run,"already_confirmed_login",prior.toString())
                    val dismiss=node("button_ok")?.takeIf{ui.label(it)=="閉じる"}?:return StartupResult(false,"BLOCKED",closed,"已确认签到窗口无法关闭")
                    if(!tap(dismiss))return StartupResult(false,"BLOCKED",closed,"签到窗口关闭失败")
                    delay(1000);stable=0;continue
                }
                val neverOpened=prior!=null&&StartupPolicy.mayReopenNeverOpenedLogin(date,prior.optString("date"),prior.optString("state"),
                    prior.optString("reason"),prior.optBoolean("adDepartureObserved"),prior.optInt("reopenRequests"))
                val unrewarded=prior!=null&&StartupPolicy.mayRepressUnrewardedLogin(date,prior.optString("date"),prior.optString("state"),
                    prior.optString("reason"),prior.optBoolean("adDepartureObserved"),prior.optInt("repressRequests"),
                    AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity)&&!normal())
                if(prior!=null&&allowLoginSubmission&&(neverOpened||unrewarded)&&loginButton()!=null){
                    // neverOpened: no ad was on screen for this attempt, so nothing is replayed.
                    // unrewarded: ANA's own dialog still offers the video after the ad returned (approved 11/14, once a day).
                    val counter=if(neverOpened)"reopenRequests" else "repressRequests"
                    prior.put(counter,prior.optInt(counter)+1).put("previousFailure",prior.optString("reason"))
                        .put("state","AD_OPENING").put("reopenAt",System.currentTimeMillis()).put("reopenRunId",run)
                    prior.remove("reason");prior.remove("finishedAt")
                    LoginBonusStore.save(svc,date,prior)
                    proof(run,"login_reopen_before_click",prior.toString()+"\n"+(if(neverOpened)"previous_attempt_showed_no_ad" else "official_offer_still_shown_after_ad_no_receipt")+";same_offer;one_more_request")
                    Logger.i("STARTUP","run=$run login "+(if(neverOpened)"never_opened" else "official_offer_still_shown")+" $counter="+prior.optInt(counter))
                    val again=AdDispatchProtocol.dispatch({phase->prior.put("dispatchPhase",phase).put(if(phase=="ARMED")"reopenArmedAt" else "reopenCompletedAt",System.currentTimeMillis());LoginBonusStore.save(svc,date,prior)},
                        {!blocked()&&TokyoDate.of()==date&&loginButton()?.let{tap(it)}==true})
                    if(!again){prior.put("state","UNCONFIRMED").put("reason","login_dispatch_unconfirmed").put("finishedAt",System.currentTimeMillis());LoginBonusStore.save(svc,date,prior);return StartupResult(false,"UNCONFIRMED",closed,"签到提交尚未确认，原记录保留待核对")}
                    if(!observeAd(run,date,prior))return StartupResult(false,prior.optString("state"),closed,prior.optString("reason"))
                    stable=0;until=SystemClock.elapsedRealtime()+15_000L;continue
                }
                if(prior!=null && !StartupPolicy.canReserveLogin(date,prior.optString("date"),prior.optString("state"))){
                    if(StartupPolicy.mayLeaveUnconfirmedOffer(date,prior.optString("date"),prior.optString("state"),prior.optLong("finishedAt"),login,AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity))){
                        val dismiss=node("button_ok")?.takeIf{ui.label(it)=="閉じる"}
                            ?:return StartupResult(false,prior.optString("state"),closed,"待核对签到窗口无法安全关闭")
                        proof(run,"unconfirmed_login_offer_before_close",prior.toString()+"\nno_reward_confirmation;no_new_ad_submission")
                        if(!tap(dismiss))return StartupResult(false,prior.optString("state"),closed,"待核对签到窗口关闭失败")
                        Logger.w("STARTUP","run=$run prior_login="+prior.optString("state")+" native_offer_dismissed_no_replay ledger_preserved=true")
                        closed++;if(closed>=6)return StartupResult(false,prior.optString("state"),closed,"待核对签到窗口未正常关闭")
                        delay(1000);stable=0;continue
                    }
                    return StartupResult(false,prior.optString("state"),closed,"此前签到广告未确认，未重复提交")
                }
                if(!allowLoginSubmission)return StartupResult(false,"UNCONFIRMED",closed,"pending_daily_ad_login_offer_no_new_submission")
                if(loginButton()==null)return StartupResult(false,"BLOCKED",closed,"签到领奖按钮不可用")
                val row=LoginBonusStore.reserve(svc,date,run)?:return StartupResult(false,"BLOCKED",closed,"签到记录不允许重复启动")
                proof(run,"login_before_click",row.toString())
                val sent=AdDispatchProtocol.dispatch({phase->row.put("dispatchPhase",phase).put(if(phase=="ARMED")"dispatchArmedAt" else "dispatchCompletedAt",System.currentTimeMillis());LoginBonusStore.save(svc,date,row)},
                    {!blocked()&&TokyoDate.of()==date&&loginButton()?.let{tap(it)}==true})
                if(!sent){row.put("state","UNCONFIRMED").put("reason","login_dispatch_unconfirmed");LoginBonusStore.save(svc,date,row);return StartupResult(false,"UNCONFIRMED",closed,"签到提交尚未确认，原记录保留待核对")}
                val watched=observeAd(run,date,row)
                if(!watched){
                    if(StartupPolicy.repressInPlace(row.optString("reason"),row.optInt("repressRequests"),row.optBoolean("adDepartureObserved"))){
                        // The loop finds the same dialog and the approved press runs at once ([StartupPolicy.repressInPlace]).
                        Logger.i("STARTUP","run=$run login offer_still_shown_after_ad; same dialog kept for the one approved press")
                        stable=0;until=SystemClock.elapsedRealtime()+15_000L;continue
                    }
                    return StartupResult(false,row.optString("state"),closed,row.optString("reason"))
                }
                stable=0;until=SystemClock.elapsedRealtime()+15_000L;continue
            }
            if(RewardClaimPolicy.closableChoiceSheet(ui.currentPackage(),ls,ii,AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity))){
                // 11/24 16:35: a reward choice sheet an earlier run left open blocked the scan and the daily ads.
                val x=node("close")?:return StartupResult(false,"BLOCKED",closed,"报酬选择框关闭控件不可用")
                proof(run,"reward_choice_sheet_before_close","left_from_earlier_reward_claim;nothing_chosen;no_ad")
                if(!tap(x))return StartupResult(false,"BLOCKED",closed,"报酬选择框关闭失败")
                closed++;if(closed>=6)return StartupResult(false,"BLOCKED",closed,"报酬选择框关闭次数已达上限")
                delay(900);stable=0;continue
            }
            if(RewardClaimPolicy.closableDetailSheet(ui.currentPackage(),ls,ii,AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity))){
                val x=node("close")?:return StartupResult(false,"BLOCKED",closed,"报酬详情页关闭控件不可用")
                proof(run,"reward_detail_sheet_before_close","left_from_earlier_reward_claim;nothing_received;no_ad")
                if(!tap(x))return StartupResult(false,"BLOCKED",closed,"报酬详情页关闭失败")
                closed++;if(closed>=6)return StartupResult(false,"BLOCKED",closed,"报酬详情页关闭次数已达上限")
                delay(900);stable=0;continue
            }
            if(sdkSurface() || AdSignals.playSheet(ui.currentPackage(),ls)){
                val prior=loginRow()
                if(prior?.optString("state")=="UNCONFIRMED"){
                    if(ReserveDay.active!=null)return StartupResult(false,"UNCONFIRMED",closed,"reserve_pass_no_login_recovery")
                    val confirmed=returnTimedOutBlankLogin(run,date,prior)
                    return StartupResult(confirmed,if(confirmed)"REWARD_CONFIRMED" else "UNCONFIRMED",closed,
                        if(confirmed)"" else "login_blank_or_original_scene_unconfirmed_no_replay")
                }
                if(!allowLoginSubmission)return StartupResult(false,"UNCONFIRMED",closed,"pending_daily_ad_surface_changed_during_counter_review")
                proof(run,"startup_ad_observed","unrequested_startup_ad;not_a_daily_viewing;no_reward_inferred")
                val lastDismissedAd=dismissAd(run,date)
                if(!lastDismissedAd&&challengeResumeVisible())
                    return StartupResult(false,"UNCONFIRMED",closed,StartupAdSequence.CHALLENGE_RESUME)
                if(!lastDismissedAd)return StartupResult(false,"BLOCKED",closed,"启动广告无法安全关闭")
                closed++;stable=0;until=SystemClock.elapsedRealtime()+15_000L;if(closed>=6)return StartupResult(false,"BLOCKED",closed,"启动广告超过有界关闭次数");continue
            }
            if(StartupPolicy.rewardReceipt(ui.currentPackage(),ls,ii,sdkSurface())){
                if(!allowLoginSubmission)return StartupResult(false,"UNCONFIRMED",closed,"pending_daily_receipt_requires_bound_review")
                proof(run,"preexisting_receipt","not_attributed_to_new_login_or_daily_viewing")
                if(!tap(node("button_ok")?:return StartupResult(false,"BLOCKED",closed,"既有回执无法关闭")))return StartupResult(false,"BLOCKED",closed,"回执关闭失败")
                delay(900);stable=0;continue
            }
            if(StartupPolicy.nativePopup(ui.currentPackage(),ii,context,false,false)){
                val x=node("image_close")
                if(x!=null){val r=Rect();x.getBoundsInScreen(r);val d=svc.resources.displayMetrics.density
                    if(r.width()/d in 12f..64f && r.height()/d in 12f..64f){proof(run,"native_popup_before_close","observed_native_image_close");if(!tap(x))return StartupResult(false,"BLOCKED",closed,"宣传弹窗关闭失败");closed++;stable=0;delay(800);if(closed>=6)return StartupResult(false,"BLOCKED",closed,"启动弹窗超过有界关闭次数");continue}}
            }
            if(ui.currentPackage()==pkg && AdSignals.error(ls)){proof(run,"startup_error","official_error");return StartupResult(false,"BLOCKED",closed,"ANA Pocket显示网络或广告错误")}
            if(normal()){stable++;if(stable>=steadyReads){
                val old=loginRow()
                if(recordLogin&&(old==null||old.optString("state")=="NOT_PRESENT"))LoginBonusStore.save(svc,date,JSONObject().put("date",date).put("runId",run).put("state","NOT_PRESENT").put("checkedAt",System.currentTimeMillis()).put("completed",false).put("rewardConfirmed",false))
                LoginApproval.signedIn(svc)
                return StartupResult(true,loginRow()?.optString("state")?:"NOT_PRESENT",closed)
            }}else stable=0
            delay(650)
        }
        val knownReward=StartupPolicy.loginContext(ui.currentPackage(),labels())
        proof(run,"startup_blocked",if(knownReward)"known_login_offer_control_incomplete; window_preserved; ids="+ids().joinToString(",") else "unknown_or_unstable_foreground")
        FaultStore.capture(svc,run,"startup","unknown_or_unstable_foreground")
        return StartupResult(false,"BLOCKED",closed,if(knownReward)"每日奖励已识别但领取控件未就绪；保留窗口未关闭" else "启动页面未稳定，已保存证据")
    }
    suspend fun reconcileLoginHistory(run: String, date: String): Boolean {
        val original = LoginBonusStore.read(svc,date)?.takeIf { LoginHistoryPolicy.eligible(it,date) } ?: return false
        fun live() = !blocked() && TokyoDate.of()==date && AutoAccessibilityService.currentRunId==run &&
            ui.currentPackage()==pkg && !AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity) &&
            !LimitedVideoHold.active(svc,date) && AccountSafetyStore.pending(svc)==null &&
            !MaxBoostCoordinator.visible(svc) && !challengeResumeVisible()
        fun navigate(n: AccessibilityNodeInfo): Boolean {
            val bounds = Rect().also { n.getBoundsInScreen(it) }
            if(bounds.isEmpty) return false
            val label = ui.label(n)
            return ui.tapSent(bounds.centerX(), bounds.centerY()) {
                live() && ui.root()?.windowId == n.windowId && n.refresh() && n.isVisibleToUser && n.isEnabled &&
                    ui.label(n) == label && Rect().also { n.getBoundsInScreen(it) } == bounds
            }
        }
        fun historyTitle() = nodes().singleOrNull {
            it.viewIdResourceName == "$pkg:id/titleTextView" && ui.label(it) == "所有ポイント"
        }
        fun children(n: AccessibilityNodeInfo?) = n?.let { parent ->
            (0 until parent.childCount).mapNotNull { parent.getChild(it) }
        }.orEmpty()
        fun historyCredit(): Pair<Int,Int>? {
            ui.refreshCache()
            val title = historyTitle() ?: return null
            val visible = nodes().filter { it.windowId == title.windowId }
            if (visible.none { it.viewIdResourceName == "$pkg:id/text_name" && ui.label(it) == "ポイント履歴" }) return null
            val entries = visible.filter { it.viewIdResourceName == "$pkg:id/pointName" && ui.label(it) == "ログインボーナス" }
            val points = entries.mapNotNull { name ->
                val entry = name.parent?.parent ?: return@mapNotNull null
                val transitions = entry.parent?.takeIf { it.viewIdResourceName == "$pkg:id/pointTransitionsLayout" } ?: return@mapNotNull null
                val group = transitions.parent?.takeIf { it.parent?.viewIdResourceName == "$pkg:id/list" } ?: return@mapNotNull null
                val header = children(group).singleOrNull { it.viewIdResourceName == "$pkg:id/container" }
                val dateNode = children(header).singleOrNull { it.viewIdResourceName == "$pkg:id/date" && it.isVisibleToUser }
                val amount = children(entry).singleOrNull { it.viewIdResourceName == "$pkg:id/point" && it.isVisibleToUser }
                LoginHistoryPolicy.credit(date,dateNode?.let { ui.label(it) },ui.label(name),amount?.let { ui.label(it) })
            }.singleOrNull() ?: return null
            return title.windowId to points
        }
        ui.refreshCache()
        if (!live() || !AccountSafety.authorize(svc,"login_history_review")) return false
        var opened = false
        try {
            if (historyTitle() == null) {
                val labels = labels()
                if (StartupPolicy.loginContext(pkg,labels) || "ホーム" !in labels || "ためる" !in labels) return false
                fun pointLink() = nodes().singleOrNull { ui.label(it) == "現在の所有ポイント" }
                if (pointLink() == null) {
                    val frame = Rect().also { ui.root()?.getBoundsInScreen(it) }
                    val earn = nodes().singleOrNull {
                        ui.label(it)=="ためる" && Rect().also { bounds->it.getBoundsInScreen(bounds) }.centerY() > frame.top + frame.height()*3/4
                    } ?: return false
                    if(!navigate(earn)) return false
                    delay(800);ui.refreshCache()
                }
                val link = pointLink() ?: return false
                if (!navigate(link)) return false
                opened = true
            }
            repeat(10) {
                if (!live()) return false
                val first = historyCredit()
                if(first!=null){
                    delay(850)
                    if(!live() || historyCredit()!=first ||
                        !LoginBonusStore.confirmHistory(svc,date,original,first.second)) return false
                    FaultStore.recoveryEvent(run,FaultStore.recoveryId(original.getString("runId"),"login",original.getString("startedAt")),
                        "official_credit","login_points=${first.second}")
                    Evidence.write(svc,"login_history_"+run+".txt","dateJst=$date\nsource=${LoginHistoryPolicy.SOURCE}\npoints=${first.second}")
                    Logger.i("LOGINRECOVER","run=$run official_credited date=$date points=${first.second}")
                    return true
                }
                delay(450)
            }
            return false
        } finally {
            if (opened && live()) {
                val back = children(historyTitle()?.parent).singleOrNull {
                    it.viewIdResourceName == "$pkg:id/leftButton" && it.isEnabled && it.isClickable
                }
                if (back != null && navigate(back)) delay(650)
            }
        }
    }

    private suspend fun session(run:String,date:String,row:JSONObject?):StartupAdOutcome {
        close.beginFlow();var closeNode:AccessibilityNodeInfo?=null
        val port=object:StartupAdPort{
            override fun now()=SystemClock.elapsedRealtime()
            override fun stopped()=blocked()
            override fun sameDate()=TokyoDate.of()==date
            override suspend fun frame():StartupAdFrame{
                if(!AccountSafety.authorize(svc,"startup_ad"))return StartupAdFrame(manualRequired=true)
                ui.refreshCache()
                if(challengeResumeVisible())return StartupAdFrame(challengeResume=true)
                close.restoreAdAfterStore();ui.refreshCache()
                if(challengeResumeVisible())return StartupAdFrame(challengeResume=true)
                val ls=labels();val ii=ids();val ad=sdkSurface()
                val login=StartupPolicy.loginOffer(ui.currentPackage(),ls,ii)
                val receipt=StartupPolicy.rewardReceipt(ui.currentPackage(),ls,ii,ad)
                val popup=StartupPolicy.nativePopup(ui.currentPackage(),ii,StartupPolicy.loginContext(ui.currentPackage(),ls),receipt,AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity))
                closeNode=if(login||receipt||popup)null else close.identifyClose()
                if(closeNode==null&&!login&&!receipt&&!popup&&close.revealIfNeeded())closeNode=close.identifyClose()
                return StartupAdFrame(ad&&!popup,receipt,normal(),login,closeNode!=null,close.observedStoreOverlay,AdSignals.part(ls),ui.currentPackage()==pkg && AdSignals.error(ls),popup,advanceControl=close.observedAdvanceControl,cornerAdvance=close.observedCornerAdvance)
            }
            override suspend fun dismissPopup():Boolean{
                val x=node("image_close")?:return false;val r=Rect();x.getBoundsInScreen(r);val d=svc.resources.displayMetrics.density
                if(r.width()/d !in 12f..64f||r.height()/d !in 12f..64f)return false
                proof(run,"intermediate_native_popup_before_close","native_image_close_and_content;not_completion_or_reward")
                val ok=tap(x);delay(650);return ok
            }
            override suspend fun diagnostic(reason:String){FaultStore.capture(svc,run,"startup",reason,row?.optString("startedAt").orEmpty())}
            override suspend fun confirmedReceipt(){
                check(row!=null&&TokyoDate.of()==date&&row.optBoolean("adDepartureObserved")){"login_receipt_binding_missing"}
                val saved=LoginBonusStore.read(svc,date)?:error("login_receipt_identity_missing")
                check(saved.getString("runId")==row.getString("runId")&&saved.getLong("startedAt")==row.getLong("startedAt")){"login_receipt_identity_changed"}
                row.put("state","REWARD_CONFIRMED").put("completed",true).put("rewardConfirmed",true).put("finishedAt",System.currentTimeMillis())
                    .put("evidence","fresh_foreground_ANA_reward_receipt_after_reserved_login_ad")
                LoginBonusStore.save(svc,date,row)
            }
            override suspend fun observedAd(){
                if(row!=null){row.put("adDepartureObserved",true).put("state","AD_PLAYING").put("adActivity",AutoAccessibilityService.foregroundActivity);LoginBonusStore.save(svc,date,row)}
                // Which SDK window the login video really was; the text dump alone could not tell on 11/13 and 11/14.
                Logger.i("STARTAD","run=$run "+(if(row==null)"startup" else "login")+" ad_observed activity="+AutoAccessibilityService.foregroundActivity+" pkg="+ui.currentPackage())
                proof(run,if(row==null)"startup_ad_playing" else "login_ad_playing",row?.toString()?:"navigation_blocker_only")
            }
            override suspend fun close(){
                val n=closeNode?:return
                val b=close.controlBounds(n)?:return
                proof(run,if(row==null)"startup_sdk_close" else "login_ad_close_available","actual_observed_close;not_completion")
                Logger.i("STARTAD","run=$run "+(if(row==null)"startup" else "login")+" close activity="+AutoAccessibilityService.foregroundActivity+" bounds=$b store="+close.observedStoreOverlay)
                if(row!=null&&!row.optBoolean("closeSceneSaved")){row.put("closeSceneSaved",true);FaultStore.capture(svc,run,"login_ad","before_close",row.optString("startedAt"))}
                ui.tap(b.centerX(),b.centerY())
            }
            override suspend fun stallKey()=(if(close.isStallReviewSurface())close.stallProgressKey() else null)?:close.stallTreeKey()
            override suspend fun stallBack():Boolean{
                if(blocked()||ui.currentPackage()!=pkg||!AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity))return false
                Logger.i("STARTAD","run=$run "+(if(row==null)"startup" else "login")+" stall_back activity="+AutoAccessibilityService.foregroundActivity)
                FaultStore.capture(svc,run,"startup","stall_back",row?.optString("startedAt").orEmpty())
                return ui.back()
            }
        }
        return try{StartupAdSequence(port).run(row!=null)}finally{closeNode=null;close.releaseVisualCache()}
    }
    private suspend fun observeAd(run:String,date:String,row:JSONObject):Boolean{
        try{
            val result=session(run,date,row)
            if(result.state=="REWARD_CONFIRMED"){
                row.put("state","REWARD_CONFIRMED").put("completed",true).put("rewardConfirmed",true).put("finishedAt",System.currentTimeMillis())
                    .put("evidence","fresh_foreground_ANA_reward_receipt_after_reserved_login_ad")
                LoginBonusStore.save(svc,date,row);proof(run,"login_reward_confirmed",row.toString())
                node("button_ok")?.let{tap(it)};delay(1000);return true
            }
            row.put("state","UNCONFIRMED").put("finishedAt",System.currentTimeMillis()).put("reason",result.reason)
            LoginBonusStore.save(svc,date,row)
            if(returnTimedOutBlankLogin(run,date,row))return true
            return false
        }finally{
            if(row.optString("state")!="REWARD_CONFIRMED"){
                row.put("state","UNCONFIRMED").put("finishedAt",System.currentTimeMillis())
                if(!row.has("reason"))row.put("reason","login_reward_not_confirmed")
                LoginBonusStore.save(svc,date,row);proof(run,"login_unconfirmed",row.toString())
                FaultStore.capture(svc,run,"login",row.optString("reason"))
            }
        }
    }
    /** Same observed login only. A normal Back never means that its reward was earned. */
    private suspend fun returnTimedOutBlankLogin(run:String,date:String,row:JSONObject):Boolean {
        if(AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity)&&DailyViewingStore.pendingDispatchAt(svc,date)>0)return false
        if(row.optString("date")!=date||row.optString("state")!="UNCONFIRMED"||
            row.optString("reason")!="startup_ad_timeout_300s"||!row.optBoolean("adDepartureObserved")||
            row.optBoolean("blankGoogleBackRequested")||row.optLong("startedAt")<=0)return false
        val owner=CheckinRuntime.ownership.owner();val ownerRun=AutoAccessibilityService.currentRunId
        fun safe()=!blocked()&&TokyoDate.of()==date&&owner!=null&&owner.app=="ANA"&&owner.run==ownerRun&&
            AutoAccessibilityService.currentRunId==ownerRun&&CheckinRuntime.ownership.valid(owner,SystemClock.elapsedRealtime())&&
            AccountSafety.authorize(svc,"bound_blank_login")
        if(!safe()||ui.currentPackage()!=pkg||OfficialAdStore.attempts(svc,date).any{!it.completed||!it.rewardConfirmed})return false
        ui.refreshCache();val visible=nodes()
        val controls=visible.count{it.isClickable}
        val png=ui.captureVisual(includePng=true).png?:return false
        val bitmap=android.graphics.BitmapFactory.decodeByteArray(png,0,png.size)?:return false
        val black=try{var dark=0;var pixels=0
            for(y in (bitmap.height*.12).toInt() until (bitmap.height*.85).toInt() step 12)
                for(x in (bitmap.width*.15).toInt() until (bitmap.width*.85).toInt() step 12){
                    val c=bitmap.getPixel(x,y);if((c shr 16 and 255)<12&&(c shr 8 and 255)<12&&(c and 255)<12)dark++;pixels++
                };pixels>0&&dark.toDouble()/pixels>.99
        }finally{bitmap.recycle()}
        if(!BlankGoogleAdPolicy.mayReturn(AutoAccessibilityService.foregroundActivity,true,System.currentTimeMillis()-row.optLong("startedAt"),false,
            visible.map{ui.label(it)},visible.map{it.className.toString()},controls,black))return false
        proof(run,"bound_blank_login_before_back",row.toString()+";one_normal_back_only;no_reward_inferred")
        row.put("blankGoogleBackRequested",true).put("blankGoogleBackAt",System.currentTimeMillis()).put("blankGoogleBackRunId",run)
        LoginBonusStore.save(svc,date,row)
        if(!safe()||!ui.back())return false
        val until=SystemClock.elapsedRealtime()+12_000
        while(SystemClock.elapsedRealtime()<until){
            if(!safe())return false
            delay(650);ui.refreshCache()
            if(StartupPolicy.rewardReceipt(ui.currentPackage(),labels(),ids(),false)){
                row.put("previousFailure",row.optString("reason")).put("state","REWARD_CONFIRMED")
                    .put("completed",true).put("rewardConfirmed",true).put("finishedAt",System.currentTimeMillis())
                    .put("evidence","same_bound_login_fresh_native_reward_receipt_after_blank_return")
                LoginBonusStore.save(svc,date,row)
                proof(run,"bound_blank_login_fresh_receipt",row.toString()+";fresh_receipt_after_same_login_normal_return")
                node("button_ok")?.let{tap(it)};return true
            }
            if(normal()||StartupPolicy.loginOffer(ui.currentPackage(),labels(),ids()))break
        }
        proof(run,"bound_blank_login_return_unconfirmed",row.toString()+";original_unknown_retained;no_replay")
        return false
    }
    private suspend fun dismissAd(run:String,date:String):Boolean{
        val result=session(run,date,null)
        proof(run,if(result.state=="DISMISSED")"startup_ad_dismissed" else "startup_ad_timeout","state="+result.state+";no_reward_claim")
        return result.state=="DISMISSED"
    }
}
