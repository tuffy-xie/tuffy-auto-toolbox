package com.anapocket.auto

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.delay
import org.json.JSONObject

/** The native-only continuation runs at existing routine boundaries and never touches the ad ledger. */
internal object NativeDailyLaunchRecovery {
    private const val ANA=StartupPolicy.ANA
    private fun prefs(c:Context)=c.getSharedPreferences("ana_stalled_restart_v1",Context.MODE_PRIVATE)
    private fun record(c:Context,key:String)=prefs(c).getString(key,null)?.let{JSONObject(it)}
    fun stamp(c:Context):NativeDailyLaunch.Stamp?=runCatching{
        NativeDailyLaunch.Stamp(Settings.Global.getInt(c.contentResolver,Settings.Global.BOOT_COUNT,-1),
            c.packageManager.getPackageInfo(c.packageName,0).lastUpdateTime,c.packageManager.getPackageInfo(ANA,0).lastUpdateTime,
            AccountSafetyStore.safeEpoch(c)?:return null,AnaProcessRecovery.userStoppedRun(c)?:"none")
    }.getOrNull()?.takeIf{it.valid()}
    fun recordRemoval(c:Context,date:String,a:AdAttempt,run:String,incident:String,start:NativeDailyLaunch.Stamp):Boolean=
        synchronized(StalledAdRestart){
            val key=StalledAdRestart.dailyKey(date,a);val o=record(c,key)?:return false
            if(o.optString("identity")!=key||o.optString("state")!="REQUESTED"||o.optString("date")!=date||
                o.optString("controllerRun")!=run||o.optString("reason")!=AdSignals.NATIVE_LOADING_TIMEOUT||
                start!=stamp(c)||start.lastStopped==run||TokyoDate.of()!=date)return false
            o.put("state",NativeDailyLaunch.WAIT).put("nativeLaunchVersion",1).put("nativeSourceRun",run)
                .put("nativeIncident",incident).put("nativeRemovedElapsed",SystemClock.elapsedRealtime())
                .put("nativeBoot",start.boot).put("nativeInstall",start.appInstall).put("anaInstall",start.anaInstall)
                .put("riskEpoch",start.riskEpoch).put("stoppedEpoch",start.lastStopped)
            prefs(c).edit().putString(key,o.toString()).commit()
        }
    private fun parse(o:JSONObject):NativeDailyLaunch.Ticket? {
        if(o.optInt("nativeLaunchVersion")!=1||o.optString("reason")!=AdSignals.NATIVE_LOADING_TIMEOUT)return null
        return NativeDailyLaunch.Ticket(o.optString("identity"),o.optString("date"),o.optString("nativeSourceRun"),o.optString("nativeIncident"),
            o.optLong("nativeRemovedElapsed",-1),NativeDailyLaunch.Stamp(o.optInt("nativeBoot",-1),o.optLong("nativeInstall",-1),
                o.optLong("anaInstall",-1),o.optString("riskEpoch"),o.optString("stoppedEpoch")))
    }
    private fun current(c:Context,key:String,t:NativeDailyLaunch.Ticket)=record(c,key)?.takeIf{parse(it)==t}
    private fun transition(c:Context,t:NativeDailyLaunch.Ticket,from:String,to:String,run:String):Boolean=synchronized(StalledAdRestart){
        val o=current(c,t.key,t)?:return false
        if(o.optString("state")!=from)return false
        prefs(c).edit().putString(t.key,o.put("state",to).put("nativeContinuationRun",run).put("updatedAt",System.currentTimeMillis()).toString()).commit()
    }
    private fun rowEligible(a:AdAttempt)=a.terminal&&a.state==AdState.UNCONFIRMED&&!a.completed&&!a.rewardConfirmed&&
        !a.adDepartureObserved&&a.failureReason==AdSignals.NATIVE_LOADING_TIMEOUT&&a.dispatchPhase=="DISPATCHED"&&a.officialBefore in 0..24
    private fun pending(svc:AutoAccessibilityService,date:String,a:AdAttempt):Boolean {
        val latest=OfficialAdStore.attempts(svc,date).lastOrNull()?:return false
        return latest==a&&rowEligible(latest)&&!OfficialAdStore.hasRecordedReceipt(svc,date,a)&&
            OfficialLoadFailurePolicy.key(a) !in OfficialAdStore.reviewedKeys(svc,date)&&!LimitedVideoHold.active(svc,date)&&
            !StalledAdRestartPolicy.travelHoldsDailyRestart(a.startedAt,TravelSelection.unresolvedAdTimes(svc,date))
    }
    private fun scene(svc:AutoAccessibilityService,ui:Ui):NativeDailyLaunch.Scene {
        ui.refreshCache()
        val root=ui.root()?:return NativeDailyLaunch.Scene.OTHER
        val pkg=root.packageName?.toString()?:return NativeDailyLaunch.Scene.OTHER
        val focused=svc.windows.filter{it.isActive||it.isFocused}
        if(focused.isEmpty()||focused.any{it.id!=root.windowId||it.type!=AccessibilityWindowInfo.TYPE_APPLICATION}||
            focused.none{it.isActive&&it.isFocused})return NativeDailyLaunch.Scene.OTHER
        if(pkg==ANA){
            if(AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity)||AdNativeLoadingWindow.find(ui,ANA)!=null)
                return NativeDailyLaunch.Scene.OTHER
            val nodes=ui.foregroundNodes().filter{it.isVisibleToUser&&it.windowId==root.windowId&&it.packageName?.toString()==ANA}
            if(nodes.isEmpty()||ui.root()?.windowId!=root.windowId||ui.currentPackage()!=ANA)return NativeDailyLaunch.Scene.OTHER
            val frame=RiskFrame(ANA,false,nodes.map{ui.label(it)},nodes.mapNotNull{it.viewIdResourceName}.toSet(),nodes.any{it.isEditable})
            // Pure classification of this exact ANA window: no account latch, screenshot, notification or stop.
            return if(AccountSafety.cleanNative(svc,frame))NativeDailyLaunch.Scene.NATIVE else NativeDailyLaunch.Scene.OTHER
        }
        if(pkg!="com.miui.home")return NativeDailyLaunch.Scene.OTHER
        val home=svc.packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),0)?.activityInfo?.packageName
        val nodes=ui.foregroundNodes().filter{it.isVisibleToUser&&it.windowId==root.windowId&&it.packageName?.toString()==pkg}
        val ids=nodes.mapNotNull{it.viewIdResourceName}.toSet()
        return if(NativeDailyLaunch.launcherHome(pkg,home,svc.nativeHomeEvents.activityFor(root.windowId),ids))
            NativeDailyLaunch.Scene.HOME else NativeDailyLaunch.Scene.OTHER
    }
    private val retained=setOf(NativeDailyLaunch.WAIT,NativeDailyLaunch.CLAIMED,"BLANK_TASK_REMOVED","REQUESTED")
    fun passiveReadiness(svc:AutoAccessibilityService,date:String,readOnly:Boolean=false):Boolean {
        val a=OfficialAdStore.attempts(svc,date,readOnly=readOnly).lastOrNull()?.takeIf(::rowEligible)?:return false
        return record(svc,StalledAdRestart.dailyKey(date,a))?.optString("state") in retained&&
            !OfficialAdStore.hasRecordedReceipt(svc,date,a,readOnly=readOnly)&&OfficialLoadFailurePolicy.key(a) !in OfficialAdStore.reviewedKeys(svc,date,readOnly=readOnly)
    }
    fun awakeUnlocked(svc:AutoAccessibilityService)=
        (svc.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).isInteractive&&
        !(svc.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager).isKeyguardLocked
    /** Recognizes only the original unresolved native record. Legacy 'removed' cannot ever make a launch claim. */
    suspend fun resume(svc:AutoAccessibilityService,date:String,run:String,
        copyVeto:DailyNativePosition.CopyVeto=DailyNativePosition.CopyVeto{NativeDailySurface.unverifiedReceiptCopy(svc,Ui(svc))},
         onLaunchEdge:(Long)->Unit={},onLaunchSent:()->Unit={}):NativeDailyLaunch.Result {
        if(!copyVeto.clear()||RewardClaimPolicy.nativeRetained(svc,date))return NativeDailyLaunch.Result.HOLD
        val a=OfficialAdStore.attempts(svc,date).lastOrNull()?.takeIf(::rowEligible)?:return NativeDailyLaunch.Result.NONE
        val key=StalledAdRestart.dailyKey(date,a);val o=record(svc,key)?:return NativeDailyLaunch.Result.NONE
        val state=o.optString("state")
        if(state==NativeDailyLaunch.OBSERVED)return NativeDailyLaunch.Result.NONE
        if(state !in retained)return NativeDailyLaunch.Result.NONE
        if(OfficialAdStore.hasRecordedReceipt(svc,date,a)||OfficialLoadFailurePolicy.key(a) in OfficialAdStore.reviewedKeys(svc,date))
            return NativeDailyLaunch.Result.NONE // normal official receipt reconciliation, not a recovery launch
        val ui=Ui(svc);val owner=CheckinRuntime.ownership.owner();val t=parse(o)
        fun live():Boolean {
            val mode=Prefs.loadBlocking(svc)
            return mode.enabled&&mode.adEnabled&&date==TokyoDate.of()&&AutoAccessibilityService.currentRunId==run&&
                AutoAccessibilityService.isConnected()&&!AutoAccessibilityService.stopRequested&&owner?.app=="ANA"&&owner.run==run&&
                CheckinRuntime.ownership.valid(owner,SystemClock.elapsedRealtime())&&
                awakeUnlocked(svc)&&o.optString("controllerRun").isNotBlank()&&
                AnaProcessRecovery.userStoppedRun(svc)!=o.optString("controllerRun")&&
                AccountSafetyStore.pending(svc)==null&&copyVeto.clear()&&!RewardClaimPolicy.nativeRetained(svc,date)&&pending(svc,date,a)
        }
        suspend fun stableScene():NativeDailyLaunch.Scene {
            if(!live())return NativeDailyLaunch.Scene.OTHER
            val sample=scene(svc,ui)
            if(sample==NativeDailyLaunch.Scene.OTHER)return sample
            delay(250)
            return if(live()&&scene(svc,ui)==sample)sample else NativeDailyLaunch.Scene.OTHER
        }
        if(t==null){
            // Legacy or ambiguous REQUESTED: can observe verified native UI, never reopen from HOME.
            return if(state in setOf("BLANK_TASK_REMOVED","REQUESTED")&&stableScene()==NativeDailyLaunch.Scene.NATIVE)
                NativeDailyLaunch.Result.REVIEW_ONLY else NativeDailyLaunch.Result.HOLD
        }
        if(t.source!=o.optString("controllerRun")||t.incident!=FaultStore.recoveryId(a.runId,"daily_ads",a.index.toString()))
            return NativeDailyLaunch.Result.HOLD
        var stable=stableScene()
        val p=object:NativeDailyLaunch.Port{
            override fun state()=current(svc,key,t)?.optString("state")
            override fun readable()=live()&&t.key==key&&t.date==date&&t.source!=AnaProcessRecovery.userStoppedRun(svc)
            override fun safe()=readable()&&t.validFor(key,date,stamp(svc),SystemClock.elapsedRealtime())
            override fun scene()=NativeDailyLaunchRecovery.scene(svc,ui).takeIf{it==stable}?:NativeDailyLaunch.Scene.OTHER
            override fun transition(from:String,to:String)=NativeDailyLaunchRecovery.transition(svc,t,from,to,run)
            override fun owned(action:()->Unit)=owner!=null&&CheckinRuntime.ownership.action(owner,SystemClock.elapsedRealtime(),false,action)
            override fun open()=copyVeto.action{
                if(RewardClaimPolicy.nativeRetained(svc,date))false else{
                    val edge=SystemClock.uptimeMillis()
                    ui.launchApp(ANA).also{if(it)onLaunchEdge(edge)}
                }
            }.also{if(it)onLaunchSent()}
        }
        val first=NativeDailyLaunch.step(p)
        if(first!=NativeDailyLaunch.Result.SENT){
            if(first==NativeDailyLaunch.Result.VERIFIED)FaultStore.recoveryEvent(run,t.incident,"relaunch","native_foreground_verified_no_new_launch")
            else if(first==NativeDailyLaunch.Result.HOLD&&state==NativeDailyLaunch.WAIT&&p.state()==NativeDailyLaunch.CLAIMED)
                FaultStore.recoveryEvent(run,t.incident,"relaunch","one_time_claimed_dispatch_not_confirmed_observe_only")
            return first
        }
        FaultStore.recoveryEvent(run,t.incident,"relaunch","native_launch_sent_once")
        repeat(45){
            delay(400)
            if(!p.safe()||p.state()!=NativeDailyLaunch.CLAIMED)return NativeDailyLaunch.Result.HOLD
            stable=stableScene()
            if(NativeDailyLaunch.step(p)==NativeDailyLaunch.Result.VERIFIED){
                FaultStore.recoveryEvent(run,t.incident,"relaunch","native_foreground_verified")
                return NativeDailyLaunch.Result.VERIFIED
            }
        }
        FaultStore.recoveryEvent(run,t.incident,"relaunch","awaiting_foreground_observe_only")
        return NativeDailyLaunch.Result.HOLD
    }
}
