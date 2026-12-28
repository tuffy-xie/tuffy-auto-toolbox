package com.anapocket.auto

import android.content.Context
import android.os.SystemClock

/**
 * #27 ② (user 12/19). An unfinished run keeps its scene (TaskExit) and the retry 10–120 minutes later begins on it. ANA's own
 * pages — its 再開 prompt, a Boost dialog, home, a detail — are continued by the normal startup, which keeps ANA's official
 * resume. Only an ad window the stopped run could not clear is restarted (12/19 12:40: a reservation ad left on Xiaomi's store
 * page stopped the 12:46 rerun in 6 s, until a person closed ANA from Recents at 13:05). As in the reservation's own recovery,
 * a browser, store or chooser in front first brings ANA back, and only ANA's live ad window, read twice 0.8 s apart with no
 * native page, closes it from Recents; the startup then opens it fresh. Nothing in any ledger is changed.
 */
object RetryCleanStartPolicy {
    const val SCOPE="retry_clean_start"
    /**
     * Why the scene is not even looked at. Only an automatic retry; never over an ad another step may still adopt or settle:
     * a limited video of this very run (12/29: an earlier run's is nobody's to adopt, its card is read from ANA again, and skipping
     * for it left its ad in front all day), a daily viewing in flight, an official ad attempt not yet terminal, a pending Max dialog.
     */
    fun skip(trigger:String,limitedHold:Boolean,safety:Boolean,adInFlight:Boolean=false,maxPending:Boolean=false):String? = when {
        trigger!="auto_retry"->"not_an_automatic_retry"
        safety->"account_safety"
        limitedHold->"limited_video_hold"
        adInFlight->"ad_attempt_in_flight"
        maxPending->"max_dialog_pending"
        else->null
    }
    /** Tuffy's own unlock page or the system UI is still in front right after the unlock: look again shortly. */
    fun settling(front:String?,self:String)=front==null||front==self||front=="com.android.systemui"
    /**
     * A browser, store or chooser in front: bring ANA back and look at ANA itself. 12/28 22:44 (Samsung A25): Tuffy's own page
     * stayed in front, so ANA was never looked at and the startup then opened the very ad the last run had left. The startup
     * brings ANA up next in any case.
     */
    fun bringBack(front:String?,ana:String,self:String)=front==self||AdLeftAnaPolicy.lookAtAnaFirst(front,ana,false)
    /** What is in front once the unlock has settled, and ANA brought up where it has to be looked at. Returns whether it was. */
    suspend fun lookAtAna(ana:String,self:String,front:()->String?,live:()->Boolean,pause:suspend (Long)->Unit,launch:(String?)->Boolean):Boolean {
        var seen=front();var waited=0
        while(settling(seen,self)&&waited<3_000&&live()){pause(300L);waited+=300;seen=front()}
        if(!bringBack(seen,ana,self)||!live())return false
        if(launch(seen)){
            waited=0
            while(front()!=ana&&waited<3_000&&live()){pause(300L);waited+=300}
            pause(1_500L)
        }
        return true
    }
    /** Stuck only when ANA is in front with its live ad window and none of its own pages. */
    fun stuck(front:String?,ana:String,adWindow:Boolean,nativePage:Boolean)=front==ana&&adWindow&&!nativePage
}

object RetryCleanStart {
    suspend fun run(svc:AutoAccessibilityService,trigger:String,run:String,date:String){
        if(trigger!="auto_retry")return
        val inFlight=DailyViewingStore.couldBeInFlight(svc,date)||OfficialAdStore.attempts(svc,date,readOnly=true).any{!it.terminal}
        val why=RetryCleanStartPolicy.skip(trigger,LimitedVideoHold.byRun(svc,date,run),AccountSafetyStore.pending(svc)!=null,
            inFlight,MaxBoostCoordinator.hasPending(svc,date)||MaxBoostCoordinator.visible(svc))
        if(why!=null){Logger.i("RETRY","run=$run clean_start skipped=$why");return}
        val owner=CheckinRuntime.ownership.owner()
        fun live()=!AutoAccessibilityService.stopRequested&&AutoAccessibilityService.isConnected()&&AutoAccessibilityService.currentRunId==run&&
            TokyoDate.of()==date&&owner!=null&&owner.app=="ANA"&&owner.run==run&&CheckinRuntime.ownership.valid(owner,SystemClock.elapsedRealtime())&&
            AccountSafetyStore.pending(svc)==null&&!(svc.getSystemService(Context.KEYGUARD_SERVICE) as android.app.KeyguardManager).isKeyguardLocked
        if(!live()){Logger.w("RETRY","run=$run clean_start skipped=not_live");return}
        val ui=Ui(svc)
        fun front():String?{val r=svc.rootInActiveWindow;return try{r?.packageName?.toString()}finally{runCatching{@Suppress("DEPRECATION")r?.recycle()}}}
        // DeviceReady returns once the keyguard is gone; its unlock page finishes a moment later.
        val brought=RetryCleanStartPolicy.lookAtAna(StartupPolicy.ANA,svc.packageName,::front,::live,{kotlinx.coroutines.delay(it)}){seen->
            ui.launchApp(StartupPolicy.ANA).also{Logger.i("RETRY","run=$run clean_start front=$seen ANA brought back=$it")}}
        // The ad class must come from the event of the live active window (same check as the reservation's recovery).
        fun adWindow():Int?{val r=svc.rootInActiveWindow?:return null
            return try{val(cls,pkg,wid)=AutoAccessibilityService.foregroundStamp
                if(r.packageName?.toString()==StartupPolicy.ANA&&pkg==StartupPolicy.ANA&&AdSdkWindows.contains(cls)&&wid==r.windowId)r.windowId else null}
            finally{runCatching{@Suppress("DEPRECATION")r.recycle()}}}
        fun native():Boolean{ui.refreshCache();val n=ui.foregroundNodes().filter{it.isVisibleToUser};val labels=n.map{ui.label(it)}
            val ids=n.mapNotNull{it.viewIdResourceName?.substringAfterLast('/')}.toSet()
            return HomeNavigationPolicy.nativeDetail(front(),labels,ids)||labels.any{it in setOf("ホーム","ためる","参加可能","広告視聴")}}
        val w1=adWindow()
        val stuck=w1!=null&&run{kotlinx.coroutines.delay(800L);adWindow()==w1}&&RetryCleanStartPolicy.stuck(front(),StartupPolicy.ANA,true,native())
        if(!stuck){Logger.i("RETRY","run=$run clean_start not_needed front=${front()} brought=$brought");return}
        if(!live()||!AccountSafety.authorize(svc,RetryCleanStartPolicy.SCOPE)){Logger.w("RETRY","run=$run clean_start skipped=not_live");return}
        // The shared ANA restart budget, as the stalled-ad restart.
        if(!AnaRestartSupervision.gate(svc,date,TaskSupervisor.ANA_RESTART,run,AnaRestartSupervision.routineProgress(svc,date)))return
        if(adWindow()!=w1){Logger.i("RETRY","run=$run clean_start not_needed ad_window_gone");return}
        val out=ManagedAppCleanup.run(svc,StartupPolicy.ANA,{live()},{block->live()&&owner!=null&&
            CheckinRuntime.ownership.action(owner,SystemClock.elapsedRealtime(),false){if(live())block()}})
        Logger.i("RETRY","run=$run clean_start why=ad_left_in_ana brought=$brought removed="+out.optBoolean("recentTaskRemoved")+
            " stage="+out.optString("removalStage")+" home="+out.optBoolean("returnedHome"))
        kotlinx.coroutines.delay(1_500L)
    }
}
