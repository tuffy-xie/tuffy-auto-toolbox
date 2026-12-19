package com.anapocket.auto

import android.content.Context
import android.os.SystemClock

/**
 * #27 ② (user 12/19). An unfinished run keeps its scene (TaskExit) and the retry 10–120 minutes later begins on it. ANA's own
 * pages — its 再開 prompt, a Boost dialog, home, a detail — are continued by the normal startup, which keeps ANA's official
 * resume. Only a scene the stopped run could not clear is restarted: an ad still open in ANA, or ANA's ad gone out to a browser,
 * a store or the system chooser (12/19 12:40: a reservation ad left on Xiaomi's store page stopped the 12:46 rerun in 6 s, until a
 * person closed ANA from Recents at 13:05). Then ANA is removed from Recents (the observed-Recents removal the other ANA
 * restarts use) and the startup opens it fresh. Nothing in any ledger is changed; an attempt left open stays as it is.
 */
object RetryCleanStartPolicy {
    const val SCOPE="retry_clean_start"
    /** Why the scene is not even looked at. Only an automatic retry; never over a limited video join left unproven. */
    fun skip(trigger:String,limitedHold:Boolean,safety:Boolean):String? = when {
        trigger!="auto_retry"->"not_an_automatic_retry"
        safety->"account_safety"
        limitedHold->"limited_video_hold"
        else->null
    }
    /**
     * Why the scene left in front is stuck, or null when the normal startup continues on it. [adSurface] is the ad-window
     * reading inside ANA; [nativePage] ANA's own tabs or detail, which wins over a stale ad reading.
     */
    fun stuck(front:String?,ana:String,adSurface:Boolean,nativePage:Boolean):String? = when {
        AdLeftAnaPolicy.lookAtAnaFirst(front,ana,false)->"ad_outside_ana"
        front==ana&&adSurface&&!nativePage->"ad_left_in_ana"
        else->null
    }
}

object RetryCleanStart {
    suspend fun run(svc:AutoAccessibilityService,trigger:String,run:String,date:String){
        val why=RetryCleanStartPolicy.skip(trigger,LimitedVideoHold.active(svc,date),AccountSafetyStore.pending(svc)!=null)
        if(why!=null){if(trigger=="auto_retry")Logger.i("RETRY","run=$run clean_start skipped=$why");return}
        val owner=CheckinRuntime.ownership.owner()
        fun live()=!AutoAccessibilityService.stopRequested&&AutoAccessibilityService.isConnected()&&AutoAccessibilityService.currentRunId==run&&
            TokyoDate.of()==date&&owner!=null&&owner.app=="ANA"&&owner.run==run&&CheckinRuntime.ownership.valid(owner,SystemClock.elapsedRealtime())&&
            AccountSafetyStore.pending(svc)==null&&!(svc.getSystemService(Context.KEYGUARD_SERVICE) as android.app.KeyguardManager).isKeyguardLocked
        if(!live()){Logger.w("RETRY","run=$run clean_start skipped=not_live");return}
        val ui=Ui(svc);val close=AdUiClose(svc)
        var front:String?=null
        fun look():String?{
            ui.refreshCache();front=ui.currentPackage()
            val n=ui.foregroundNodes().filter{it.isVisibleToUser};val labels=n.map{ui.label(it)}
            val ids=n.mapNotNull{it.viewIdResourceName?.substringAfterLast('/')}.toSet()
            val native=HomeNavigationPolicy.nativeDetail(front,labels,ids)||labels.any{it in setOf("ホーム","ためる","参加可能","広告視聴")}
            return RetryCleanStartPolicy.stuck(front,StartupPolicy.ANA,close.isAdSurface(),native)
        }
        // Twice 0.8 s apart, as the other ANA restarts: a passing window is not a stuck scene.
        val first=look()
        if(first!=null)kotlinx.coroutines.delay(800L)
        val stuck=first?.let{look()}
        if(stuck==null){Logger.i("RETRY","run=$run clean_start not_needed front=$front");return}
        if(!live()||!AccountSafety.authorize(svc,RetryCleanStartPolicy.SCOPE)){Logger.w("RETRY","run=$run clean_start skipped=not_live");return}
        if(!AnaRestartSupervision.gate(svc,date,RetryCleanStartPolicy.SCOPE,run,AnaRestartSupervision.routineProgress(svc,date)))return
        val out=ManagedAppCleanup.run(svc,StartupPolicy.ANA,{live()},{block->live()&&owner!=null&&
            CheckinRuntime.ownership.action(owner,SystemClock.elapsedRealtime(),false){if(live())block()}})
        Logger.i("RETRY","run=$run clean_start why=$stuck front=$front removed="+out.optBoolean("recentTaskRemoved")+
            " stage="+out.optString("removalStage")+" home="+out.optBoolean("returnedHome"))
        kotlinx.coroutines.delay(1_500L)
    }
}
