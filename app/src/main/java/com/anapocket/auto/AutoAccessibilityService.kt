package com.anapocket.auto

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancel

/** Longest real run on record was 96 min (Nov 3); three hours means something is stuck, not slow. */
private const val ROUTINE_WATCHDOG_MS = 3 * 60 * 60 * 1000L

/**
 * 常驻无障碍服务：系统绑定后保持存活，所有自动化动作都在此服务内执行。
 * 不依赖 PC / ADB，安装并授权后由系统闹钟即可独立运行。
 */
class AutoAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: AutoAccessibilityService? = null
            private set

        private val eventRunLock=Any()
        private data class ActiveRun(val id:String,val routineDay:String?=null,val nativeFence:RoutineExitFence?=null,val explicitManualLease:Boolean=false,
            val explicitNativeHandoff:Boolean=false,val nativeChallengeDay:String?=null,val nativeChallengeLimits:Map<Cat,Int>?=null,
            val admitsGeneralNativeResume:Boolean=false)
        @Volatile private var currentRun=ActiveRun("")
            set(value){synchronized(eventRunLock){field=value}}
        val currentRunId: String get()=currentRun.id
        fun activeRoutineDay():String?=currentRun.routineDay.takeIf{isRunning}
        internal fun nativeTodayScopeDay():String?=currentRun.let{if(isRunning)it.routineDay?:it.nativeChallengeDay else null}
        internal fun nativeDirectLimits():Map<Cat,Int>?=currentRun.nativeChallengeLimits.takeIf{isRunning}
        internal fun admitsGeneralNativeResume(day:String):Boolean=currentRun.let{
            isRunning&&it.routineDay==day&&(it.admitsGeneralNativeResume||it.explicitNativeHandoff)
        }

        @Volatile
        var stopRequested: Boolean = false
            private set

        /** Why [stopRequested] was set: user, watchdog, service_destroyed, account_safety_*… Cleared with it at run start. */
        @Volatile
        var stopReason: String = ""
            private set

        /** Coherent published owner for the one-shot retry alarm. Observation only; never grants UI ownership. */
        @Volatile internal var activeRunForRetry:String?=null
            private set

        @Volatile
        var isRunning: Boolean = false
            private set(value) {
                synchronized(eventRunLock){
                    if(value)activeRunForRetry=currentRun.id
                    field=value
                    if(!value)activeRunForRetry=null
                }
                instance?.let{svc->ManualTomorrowPolicy.ordinaryHooks(currentRun.explicitManualLease,value,{CheckinRuntime.onAnaStarted(svc)},{CheckinRuntime.onAnaFinished(svc)})}
            }

        @Volatile var foregroundActivity: String = ""
            private set
        /** Codex B18h-3: package and window id of the event that last set [foregroundActivity] (read together via [foregroundStamp]). */
        @Volatile var foregroundStamp: Triple<String, String, Int> = Triple("", "", -1)
            private set

        fun isConnected(): Boolean = instance != null

        fun trigger(reason: String): Boolean = triggerRoutine(reason)

        fun triggerRoutine(reason:String):Boolean { val s=instance?:return false; s.startDailyRoutine(reason); return true }

        internal fun triggerTomorrow(reason:String,origin:DayReviewFacts.Origin?=null,dayProof:DayFirstReservation.Ticket?=null,arrival:DayFirstGrid.Arrival?=null,canStart:()->Boolean={true}):Boolean {
            val s=instance?:return false;return s.startTomorrowReserve(reason,canStart,origin,dayProof,arrival)
        }

        internal fun triggerStandaloneDailyAds(request:StandaloneAdsOnly.Request):Boolean =
            instance?.startStandaloneDailyAds(request)==true
    }

    internal val nativeHomeEvents=NativeHomeEvents()
    internal val loginFyberRetry=LoginFyberRetry()
    internal val resumeObservationSession=java.util.UUID.randomUUID().toString()
    // Passive negative evidence for the currently observed ANA operation, including generic external window classes.
    internal val anaForeignWindowSequence=java.util.concurrent.atomic.AtomicLong()
    private val activityEventSequence=java.util.concurrent.atomic.AtomicLong()
    @Volatile internal var activityEvent:ForegroundActivityEvent?=null
        private set
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var standaloneAdsProbe:kotlinx.coroutines.Job?=null
    @Volatile private var lastSafetyScan=0L
    /** One event-driven safety scan at a time; each scan walks every window, so overlapping ones only add garbage. */
    private val safetyScanBusy=java.util.concurrent.atomic.AtomicBoolean(false)

    @Volatile
    var lastSummary: String = ""

    override fun onServiceConnected() {
        loginFyberRetry.invalidate()
        super.onServiceConnected()
        instance = this
        FixedSweepWake.bind(this)
        isRunning = false
        runCatching {
            OfficialAdStore.reconcileInterruptedDays(this)
            if (DailyAdStore.reconcileInterrupted(this, TokyoDate.of()) > 0) DailyAdStore.setState(this, AdState.UNCONFIRMED)
        }
            .onFailure { Logger.e("ADTASK", "ledger recovery blocked", it) }
        Logger.init(this)
        Notifier.ensureChannel(this)
        val today=TokyoDate.of()
        val interruptedRoutine=RoutineStore.read(this,today)
        runCatching {
            val previous=java.time.LocalDate.parse(today).minusDays(1).toString()
            if(RoutineStore.read(this,previous)?.optString("state")=="RUNNING")RoutineStore.reconcile(this,previous)
            RoutineStore.reconcile(this,today)
        }
        Logger.i("A11Y", "service connected")
        MemoryTrace.record(this,"service_connected",true)
        CheckinRuntime.serviceConnected(this)
        DailyDigest.schedule(this)
        Notifier.serviceRestored(this)
        try {
            Scheduler.schedule(this)
        } catch (t: Throwable) {
            Logger.e("A11Y", "schedule on connect failed", t)
        }
        // 闹钟在服务未连接时触发过 -> 现在补跑
        val pending = RunStore.pendingTrigger(this)
        if (pending != null) {
            Logger.i("A11Y", "resume pending trigger: $pending")
            RunStore.clearPendingTrigger(this)
            Scheduler.dispatchDaily(this, "$pending-resumed")
        } else {
            runCatching { AnaProcessRecovery.schedule(this,scope,interruptedRoutine) }
                .onFailure { Logger.e("PROCESS_RECOVERY","safe recovery unavailable",it) }
        }
    }

    @Volatile internal var observedGridRun:String?=null;private set
    @Volatile internal var gridNativeEntered:String?=null;private set
    @Volatile internal var gridExternalLoss:String?=null;private set
    internal val fixedEventSeq=java.util.concurrent.atomic.AtomicLong()
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if(event?.eventType==AccessibilityEvent.TYPE_VIEW_CLICKED&&event.packageName?.toString()==StartupPolicy.ANA)
            loginFyberRetry.clicked(event.windowId)
        if(event!=null&&isRunning&&(currentRunId.startsWith("FX")||observedGridRun==currentRunId))fixedEventSeq.incrementAndGet()
        if(event?.eventType==AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED&&gridNativeEntered!=null&&gridNativeEntered==observedGridRun&&
            event.packageName?.toString()!=StartupPolicy.ANA)gridExternalLoss=gridNativeEntered
        if(event!=null&&(event.eventType==AccessibilityEvent.TYPE_VIEW_CLICKED||event.eventType==AccessibilityEvent.TYPE_VIEW_SCROLLED||
            event.eventType==AccessibilityEvent.TYPE_VIEW_FOCUSED&&(event.packageName?.toString()=="com.android.systemui"||event.source?.isEditable==true)))FixedSweepWake.clicked(this)
        if(event!=null)FixedPlainScene.event(this,event)
        if(event!=null)FixedSweepWake.changed(this,event.packageName?.toString().orEmpty())
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            if(event.packageName?.toString()!=StartupPolicy.ANA)anaForeignWindowSequence.incrementAndGet()
            FixedSweepWake.event(this,event.packageName?.toString().orEmpty())
            CheckinRuntime.windowEvent(event.packageName?.toString().orEmpty())
            val component = event.className?.toString().orEmpty()
            nativeHomeEvents.observe(event.packageName?.toString().orEmpty(),component,event.windowId)
            // Generic FrameLayout/View announcements must not erase the actual SDK Activity.
            ForegroundActivityEvent.fromWindowState(component,event.packageName?.toString().orEmpty(),
                event.windowId,event.eventTime,activityEventSequence::incrementAndGet)?.let{observed->
                loginFyberRetry.changed(observed)
                foregroundActivity=observed.component
                foregroundStamp=observed.stamp()
                activityEvent=observed
            }
        }
        val source=currentRun
        fun scanCurrent()=instance===this&&isRunning&&currentRun===source&&source.nativeFence?.eventSafetyOpen()!=false
        if(scanCurrent() && android.os.SystemClock.elapsedRealtime()-lastSafetyScan>500 && safetyScanBusy.compareAndSet(false,true)){
            lastSafetyScan=android.os.SystemClock.elapsedRealtime()
            val scan=EventRiskScope(eventRunLock,::scanCurrent)
            scope.launch{try{
                if(scan.current())runCatching{AccountSafety.authorize(this@AutoAccessibilityService,"accessibility_event",scan)}
                    .onFailure{scan.dispatch{requestStop("safety_check_failed")}}
            }finally{safetyScanBusy.set(false)}}
        }
        // 保留分阶段轮询，事件仅作窗口/内容更新遥测，避免事件风暴直接驱动状态迁移。
        if (event?.packageName?.toString() != "us.ana_pocket.ANAPocket") return
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> DetailEvents.onWindowEvent()
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> DetailEvents.onContentEvent()
        }
    }

    override fun onInterrupt() {
        loginFyberRetry.invalidate()
        Logger.w("A11Y", "onInterrupt")
    }

    override fun onDestroy() {
        loginFyberRetry.invalidate()
        FixedSweepWake.unbind(this)
        CheckinRuntime.serviceLost()
        requestStop("service_destroyed")
        scope.cancel()
        instance = null
        Notifier.needService(this)
        Logger.w("A11Y", "service destroyed")
        super.onDestroy()
    }

    fun requestStop(reason:String="user") {
        loginFyberRetry.invalidate()
        // The first reason wins: a user stop followed by the watchdog's must stay a user stop (no retry).
        // Codex review round 4: set under the ledger's lock, so a ledger write that checks the stop inside it either commits
        // before the stop or sees it; a set-aside is never written after a stop.
        val stoppedRun=synchronized(ReliableLedger){
            if(!stopRequested)stopReason=reason
            stopRequested = true
            currentRun
        }
        // H14 X5: a user stop closes only the stopped routine's own day (never the wall-clock day after midnight).
        if(reason=="user"&&!stoppedRun.explicitNativeHandoff)stoppedRun.routineDay?.let{AnaProcessRecovery.markUserStop(this,stoppedRun.id,it)}
        Logger.w("RUN", "stop requested: "+reason)
    }


    /** Actual user gesture, not callable from broadcasts. No ordinary run publication, wakeup or slot claim for a visit. */
    @Synchronized internal fun manualVisitOpen(c:android.app.Activity,front:()->Boolean):Boolean{
        if(instance!==this||isRunning||!front()||!ManualTomorrow.awake(this)||CheckinRuntime.activeApp!=null||AccountSafetyStore.pending(this)!=null)return false
        val t=CheckinRuntime.ownership.reserveIdleTomorrow("TM"+java.util.UUID.randomUUID())?:return false
        return try{var sent=false
            CheckinRuntime.ownership.action(t,android.os.SystemClock.elapsedRealtime(),false){
                if(front()&&instance===this&&!isRunning&&ManualTomorrow.awake(this))sent=ManualTomorrow.launchNormally(c)
            };sent
        }finally{CheckinRuntime.ownership.release(t)}
    }
    /** Second native observation before this point had no business rights. This is the real existing idle-TM lease. */
    @Synchronized internal fun startManualTomorrow(v:ManualTomorrowPolicy.Visit,window:Int):Boolean{
        if(!CurrentResumeUiConflict.possibleIndependent(this,TokyoDate.of()))return false
        val me=this;val snap=v.snapshot
        if(window!=v.window||v.service!==me||instance!==me||isRunning||CheckinRuntime.activeApp!=null||!ManualTomorrow.awake(me)||
            !ManualTomorrowPolicy.timely(v.started,android.os.SystemClock.elapsedRealtime())||AccountSafetyStore.pending(me)!=null)return false
        val run="TM"+java.util.UUID.randomUUID()
        val token=CheckinRuntime.ownership.reserveIdleTomorrow(run)?:return false
        val fence=RoutineExitFence(preflightPending=true)
        if(instance!==me||isRunning||CheckinRuntime.activeApp!=null||!ManualTomorrow.awake(me)||
            !ManualTomorrow.quickWindow(me,window)){CheckinRuntime.ownership.release(token);return false}
        currentRun=ActiveRun(run,nativeFence=fence,explicitManualLease=true);stopRequested=false;stopReason="";isRunning=true
        val begun=android.os.SystemClock.elapsedRealtime();var business=false;var fgs=false
        fun owned()=instance===me&&currentRunId==run&&isRunning&&!stopRequested&&CheckinRuntime.activeApp==null&&
            CheckinRuntime.ownership.valid(token,android.os.SystemClock.elapsedRealtime())&&TokyoDate.of()==snap.src.day
        scope.launch{
            val overlay=OverlayKeeper(me)
            try{
                val result=kotlinx.coroutines.withTimeoutOrNull(ManualTomorrowPolicy.MAX_JOB){
                    fun alive()=owned()&&ManualTomorrow.awake(me)&&AccountSafetyStore.safeEpoch(me)==snap.safe&&
                        android.os.SystemClock.elapsedRealtime()-begun in 0 until ManualTomorrowPolicy.MAX_JOB
                    if(ManualTomorrow.verify(me,::alive)!=window)return@withTimeoutOrNull "native_unverified"
                    val snapshot=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){ManualTomorrow.read(me,me,run).context}
                    if(!alive()||!ManualTomorrowPolicy.confirm(v,snapshot,me,android.os.SystemClock.elapsedRealtime(),true,window)||
                        ManualTomorrow.landing(me)!=window)return@withTimeoutOrNull "authority_expired"
                    val saved=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){
                        ManualTomorrow.claim(me).claim(snap.src,run){alive()&&ManualTomorrowPolicy.timely(v.started,android.os.SystemClock.elapsedRealtime())&&
                            AccountSafetyStore.safeEpoch(me)==snap.safe&&ManualTomorrow.landing(me)==window}
                    }
                    if(!saved)return@withTimeoutOrNull "manual_claim_unverified_no_start"
                    if(!alive()||ManualTomorrow.landing(me)!=window)return@withTimeoutOrNull "claim_recorded_controller_not_started"
                    fgs=true
                    if(!RunForegroundService.ensure(me,"明日出行预约")||!alive()||ManualTomorrow.landing(me)!=window)
                        return@withTimeoutOrNull "claim_recorded_controller_not_started"
                    val final=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){ManualTomorrow.read(me,me,run,afterClaim=true).context}
                    if(!ManualTomorrowPolicy.confirm(v,final,me,android.os.SystemClock.elapsedRealtime(),true,window)||!alive()||ManualTomorrow.landing(me)!=window)
                        return@withTimeoutOrNull "claim_recorded_guard_changed_no_business"
                    fence.deviceActionOrSequenceStarted();business=true;overlay.show()
                    Logger.i("TOMORROW","START run=$run reason=confirmed_manual_tomorrow target="+snap.src.target)
                    val summary=TomorrowReserveStep.runManual(me,run,snap,::alive)
                    lastSummary=summary.line();RunStore.appendHistory(me,run,summary.line())
                    // This is a foreground user visit, not the overnight automation: preserve its scene.
                    // Never take the user Home or lock the phone, including if they switched apps at the end.
                    "terminal_"+if(summary.complete)"reported_complete" else "reported_partial"
                }
                Logger.i("TM_MANUAL","run=$run result="+(result?:"manual_timebox_elapsed")+" businessEntered="+business)
            }catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(e:Exception){Logger.w("TM_MANUAL","run=$run result=unavailable businessEntered="+business+" type="+e.javaClass.simpleName)}
            finally{
                if(business)overlay.hide()
                // Do not publish an ordinary 1006 or 1007, cancel other Android work, or close a successor's service/lease.
                synchronized(me){
                    if(instance===me&&currentRunId==run){
                        if(fgs)RunForegroundService.stop(me)
                        isRunning=false;stopRequested=false;currentRun=ActiveRun("")
                    }
                    CheckinRuntime.ownership.release(token)
                }
                // Return only an existing check-in, never mark the registered daily due handled or reschedule it.
                if(instance===me&&!isRunning)scope.launch(kotlinx.coroutines.Dispatchers.IO){CheckinRuntime.resumePending(me)}
            }
        }
        return true
    }

    @Synchronized internal fun startFixedSweep(slot:FixedSweepPlan.Slot,rail:FixedSweepPlan.Rail,selection:RetrySettings,f:FixedSweepEvidence.Facts,revision:Long,entered:Long,dayProof:DayFirstReservation.Ticket?=null):Boolean{
        fun dayGate()=rail!=FixedSweepPlan.Rail.TOMORROW||DayFirstReservation.current(dayProof)
        if(!dayGate())return false
        val me=this
        if(instance!==me||isRunning||CheckinRuntime.activeApp!=null||
            !FixedSweepPlan.valid(slot,FixedSweepScheduler.config(selection),System.currentTimeMillis()))return false
        val safe=AccountSafetyStore.safeEpoch(me)?:return false
        if(AccountSafetyStore.pending(me)!=null||!Prefs.fixedLive(revision)||android.os.SystemClock.elapsedRealtime()-entered !in 0..5_500)return false
        val run="FX"+java.util.UUID.randomUUID()
        val t=CheckinRuntime.ownership.reserveIdleFixed(run)?:return false
        if(!dayGate()||instance!==me||isRunning||CheckinRuntime.activeApp!=null||AccountSafetyStore.safeEpoch(me)!=safe){
            CheckinRuntime.ownership.release(t);return false
        }
        val begin=android.os.SystemClock.elapsedRealtime();val wall=System.currentTimeMillis()
        currentRun=ActiveRun(run,explicitManualLease=true);stopRequested=false;stopReason="";isRunning=true
        Logger.i("FIXED_SWEEP","admitted rail=$rail day="+slot.day+" due="+slot.at+" admittedAt="+wall+" run=$run")
        val job=scope.launch{
            var fgs=false
            fun quickOwned()=Prefs.fixedLive(revision)&&kotlin.math.abs((System.currentTimeMillis()-wall)-(android.os.SystemClock.elapsedRealtime()-begin))<2_000&&instance===me&&isRunning&&currentRunId==run&&!stopRequested&&
                CheckinRuntime.ownership.valid(t,android.os.SystemClock.elapsedRealtime())&&CheckinRuntime.activeApp==null&&
                TokyoDate.of()==slot.day&&
                (rail!=FixedSweepPlan.Rail.TOMORROW||TomorrowClock.nowMinute()<FixedSweepPlan.TM_CUTOFF)&&
                android.os.SystemClock.elapsedRealtime()-begin in 0 until FixedSweepExecution.JOB_MS
            fun live()=quickOwned()&&AccountSafetyStore.safeEpoch(me)==safe
            try{
                val result=kotlinx.coroutines.withTimeoutOrNull(FixedSweepExecution.JOB_MS){
                    if(!live()||!FixedSweepExecution.current(me,slot,rail,selection))return@withTimeoutOrNull "scope_changed"
                    if(rail==FixedSweepPlan.Rail.TOMORROW&&!kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){DayFirstReservation.again(me,dayProof)})return@withTimeoutOrNull "today_evidence_changed_after_lease_no_input"
                    if(!FixedSweepTrace.put(me,slot.at,rail.name,"admitted",run=run))return@withTimeoutOrNull "trace_unverified"
                    fgs=true;if(!FixedSweepService.ensure(me,run,::live))return@withTimeoutOrNull "foreground_denied"
                    FixedSweepExecution.run(me,run,slot,rail,selection,f,::live,::quickOwned)
                }?:"timebox_expired"
                FixedSweepWake.watchEnd(me,run,live()&&(result.startsWith("inventory_observed")||result.startsWith("plain_native_join_confirmed_list_restored")||result=="plain_original_confirmed_list_restored"))
                FixedSweepTrace.put(me,slot.at,rail.name,"terminal",result,run)
                Logger.i("FIXED_SWEEP","end rail=$rail day="+slot.day+" due="+slot.at+" run=$run result=$result")
            }catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(e:Exception){FixedSweepTrace.put(me,slot.at,rail.name,"terminal","exception_"+e.javaClass.simpleName,run);Logger.w("FIXED_SWEEP","end rail=$rail day="+slot.day+" due="+slot.at+" run=$run reason="+e.javaClass.simpleName)}
            finally{
                synchronized(me){if(fgs)FixedSweepService.finish(run);if(instance===me&&currentRunId==run){
                    isRunning=false;stopRequested=false;currentRun=ActiveRun("")};CheckinRuntime.ownership.release(t)}
                if(instance===me&&!isRunning)scope.launch(kotlinx.coroutines.Dispatchers.IO){CheckinRuntime.resumePending(me);Scheduler.finishFixed(me)}
            }
        }
        // Cancellation before dispatch (including service destruction) never leaves a synthetic UI lease.
        job.invokeOnCompletion{ synchronized(me){if(currentRunId==run&&instance===me){
            isRunning=false;currentRun=ActiveRun("")};CheckinRuntime.ownership.release(t)} }
        return true
    }

    @Synchronized private fun auxiliary(prefix:String,label:String,work:suspend(String)->Unit){
        if(isRunning){Logger.w("AUX","busy, ignored "+prefix);return}
        val run=prefix+java.util.UUID.randomUUID().toString();currentRun=ActiveRun(run);stopRequested=false;isRunning=true
        scope.launch{
            val overlay=OverlayKeeper(this@AutoAccessibilityService)
            @Suppress("DEPRECATION") val wake=(getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager).newWakeLock(android.os.PowerManager.SCREEN_DIM_WAKE_LOCK,"tuffy:auxiliary")
            try{wake.acquire(20*60*1000L);overlay.show();RunForegroundService.start(this@AutoAccessibilityService,label);work(run)}
            catch(e:Exception){Logger.e("AUX","run="+run+" "+e.message,e);FaultStore.capture(this@AutoAccessibilityService,run,"auxiliary",e.message.orEmpty())}
            finally{overlay.hide();if(wake.isHeld)wake.release();if(currentRunId==run){isRunning=false;stopRequested=false;RunForegroundService.stop(this@AutoAccessibilityService)}}
        }
    }
    /**
     * H14 R5 evening pass: reserve tomorrow's cards. Never touches today's rows; stops itself at 23:30 and is cancelled at 23:35,
     * so the 00:03 run always finds the phone free. Returns false when something else holds the phone.
     */
    @Synchronized internal fun startTomorrowReserve(reason:String,canStart:()->Boolean={true},origin:DayReviewFacts.Origin?=null,dayProof:DayFirstReservation.Ticket?=null,arrival:DayFirstGrid.Arrival?=null):Boolean{
        if(!CurrentResumeUiConflict.possibleIndependent(this,TokyoDate.of())&&
            !CurrentResumeUiConflict.possibleCurrentAfterNeutral(this,TokyoDate.of()))return false
        if(arrival==null||dayProof==null||arrival.day!=dayProof.day||DayFirstGrid.arrival(arrival.at,System.currentTimeMillis(),dayProof.start)!=arrival||!DayFirstReservation.current(dayProof))return false
        val secondary=!arrival.primary
        if(!canStart())return false
        if(isRunning){Logger.w("TOMORROW","busy, ignored $reason");return false}
        val run="TM"+java.util.UUID.randomUUID().toString()
        if(CheckinRuntime.activeApp!=null)return false
        val idle=CheckinRuntime.ownership.reserveIdleTomorrow(run)?:return false
        if(!canStart()||CheckinRuntime.activeApp!=null||isRunning||!DayFirstReservation.current(dayProof)){CheckinRuntime.ownership.release(idle);return false}
        currentRun=ActiveRun(run);stopRequested=false;stopReason="";isRunning=true
        if(secondary){observedGridRun=run;gridNativeEntered=null;gridExternalLoss=null}
        val untilStop=((TomorrowWindowPolicy.STOP_MINUTE+5-TomorrowClock.nowMinute()).coerceAtLeast(1))*60_000L
        val deadlineCancel=java.util.concurrent.atomic.AtomicBoolean(false)
        var terminal:DayReviewFacts.End?=null
        var normallyExited=false;var business=false
        val main=scope.launch{
            val overlay=OverlayKeeper(this@AutoAccessibilityService)
            @Suppress("DEPRECATION") val wake=(getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager).newWakeLock(android.os.PowerManager.SCREEN_DIM_WAKE_LOCK,"tuffy:tomorrow")
            try{
                if(!kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){DayFirstReservation.again(this@AutoAccessibilityService,dayProof)}||
                    instance!==this@AutoAccessibilityService||currentRunId!=run||stopRequested||!CheckinRuntime.ownership.valid(idle,android.os.SystemClock.elapsedRealtime())){
                    Logger.i("TOMORROW","run=$run today_evidence_changed_after_lease_no_input");return@launch
                }
                fun ongoing()=instance===this@AutoAccessibilityService&&currentRunId==run&&!stopRequested&&CheckinRuntime.activeApp==null&&
                    CheckinRuntime.ownership.valid(idle,android.os.SystemClock.elapsedRealtime())&&DayFirstReservation.current(dayProof,entry=false)
                fun owner()=ongoing()&&DayFirstReservation.current(dayProof)&&DayFirstGrid.arrival(arrival.at,System.currentTimeMillis(),dayProof.start)==arrival
                if(!owner()||!CurrentResumeUiConflict.permitIndependent(this@AutoAccessibilityService,dayProof.day)&&
                    (secondary||!CurrentResumeUiConflict.possibleCurrentAfterNeutral(this@AutoAccessibilityService,dayProof.day)))return@launch
                // On secondary slots the screen may only be prepared by the proven fixed-sweep path, never a generic wake or swipe.
                if(!secondary)wake.acquire(untilStop)
                check(RunForegroundService.ensure(this@AutoAccessibilityService,"预约明日任务")){"foreground_execution_unavailable"}
                val me=this@AutoAccessibilityService
                if(!CurrentResumeUiConflict.possibleIndependent(me,dayProof.day)&&
                    (secondary||!CurrentResumeUiConflict.possibleCurrentAfterNeutral(me,dayProof.day))||
                    RewardClaimPolicy.nativeRetained(me,dayProof.day))return@launch
                val scene=if(secondary)GridOriginalFront.prepare(me,run,::owner) else null
                if(secondary&&scene==null){Logger.i("TOMORROW","run=$run fixed_native_unverified_no_business");return@launch}
                if(!secondary){overlay.show();val ready=DeviceReady.ensure(me,run);check(ready.ready){"device_not_ready:"+ready.reason}}
                check(AccountSafety.authorize(me,"tomorrow_start")){"account_safety_blocked"}
                if(!DayFirstReservation.again(me,dayProof)||!owner()||(secondary&&!GridOriginalFront.edge(me,scene,::owner))){
                    Logger.i("TOMORROW","run=$run last_preflight_refused_no_business");return@launch}
                val s=if(secondary)TomorrowReserveStep.runGrid(me,run,scene!!,::owner,::ongoing){business=true;gridNativeEntered=run;Logger.i("TOMORROW","START run=$run origin=fixed_1006")}
                    else {business=true;Logger.i("TOMORROW","START run=$run reason=$reason");TomorrowReserveStep.run(me,run,if(origin==null)null else { e->terminal=e })}
                lastSummary=s.line();RunStore.appendHistory(this@AutoAccessibilityService,run,s.line())
                if(!secondary)TaskExit.finish(this@AutoAccessibilityService,run,s.complete)
                normallyExited=true
            }catch(e:kotlinx.coroutines.CancellationException){Logger.w("TOMORROW","run=$run cancelled reason="+stopReason.ifBlank{"lifecycle"})
                // R5b review 4: the 23:35 cancel locks (scene kept, bounded) while this pass still owns the UI, i.e. before
                // the finally below releases ANA's ownership to a check-in.
                if(!secondary&&deadlineCancel.get()&&currentRunId==run)kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable){
                    runCatching{kotlinx.coroutines.withTimeoutOrNull(60_000L){TaskExit.finish(this@AutoAccessibilityService,run,false)}}}
                throw e}
            catch(e:Exception){Logger.e("TOMORROW","run=$run "+e.message,e);runCatching{FaultStore.capture(this@AutoAccessibilityService,run,"tomorrow",e.message.orEmpty())}
                // R5b review 2: an aborted pass still ends locked with its scene kept (the unfinished branch of TaskExit).
                if(!secondary)runCatching{TaskExit.finish(this@AutoAccessibilityService,run,false)}}
            finally{
                if(observedGridRun==run){observedGridRun=null;gridNativeEntered=null;gridExternalLoss=null}
                overlay.hide();if(wake.isHeld)wake.release()
                val regularEnd=normallyExited&&currentRunId==run&&!stopRequested&&stopReason.isBlank()&&isConnected()
                if(currentRunId==run){isRunning=false;stopRequested=false;RunForegroundService.stop(this@AutoAccessibilityService)}
                runCatching{Scheduler.scheduleTomorrow(this@AutoAccessibilityService)}
                val e=terminal
                if(regularEnd&&origin!=null&&e!=null&&activeRunForRetry!=run&&CheckinRuntime.ownership.owner()?.run!=run){
                    scope.launch(kotlinx.coroutines.Dispatchers.IO){DayReviewLocal.issueAfterExit(applicationContext,origin,e)}
                }
            }
        }
        scope.launch{
            kotlinx.coroutines.delay(untilStop-5*60_000L)
            if(isRunning&&currentRunId==run){Logger.w("TOMORROW","deadline 23:30 run=$run; safe stop");requestStop("tomorrow_deadline")}
            kotlinx.coroutines.delay(5*60_000L)
            if(isRunning&&currentRunId==run){Logger.w("TOMORROW","run=$run still active at 23:35; cancelling")
                // R5b review 3/4: the cancelled pass still ends locked with its scene kept (bounded), inside its own catch.
                deadlineCancel.set(true);main.cancel()}
        }
        return true
    }

    fun startSafetyReview()=auxiliary("REVIEW","复核人工处理结果") { run->
        val ok=AccountSafety.review(this,run)
        Logger.i("SAFETY_REVIEW","run="+run+" cleared="+ok+" no_tasks_started")
        startActivity(android.content.Intent(this,MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP))
    }
    fun startReadinessCheck()=auxiliary("WAKE","检查锁屏启动，不观看广告") { run->
        fun journal()=org.json.JSONObject().put("challenges",ChallengeStore.rows(this,TokyoDate.of())).put("daily",org.json.JSONArray().also{a->DailyAdStore.allAttempts(this,TokyoDate.of()).forEach{a.put(it.toJson())}}).put("login",LoginBonusStore.read(this,TokyoDate.of())).toString()
        val before=journal();val ready=DeviceReady.ensure(this,run)
        val ui=Ui(this);var ana=false
        if(ready.ready&&AccountSafety.authorize(this,"readiness_test")){ui.launchApp(StartupPolicy.ANA);repeat(16){if(!ana){kotlinx.coroutines.delay(500);ui.refreshCache();ana=AccountSafety.cleanNative(this,AccountSafety.frame(this))}}}
        val unchanged=before==journal()
        Evidence.write(this,"r44_readiness_"+run+".json",org.json.JSONObject().put("runId",run).put("ready",ready.ready).put("reason",ready.reason).put("nativeAna",ana).put("journalsUnchanged",unchanged).put("deviceTime",TokyoDate.time()).put("newAdDispatches",0).toString(2))
        Logger.i("READY_TEST","run="+run+" ready="+ready.ready+" nativeAna="+ana+" journalsUnchanged="+unchanged)
        val ok=ready.ready&&ana&&unchanged&&!stopRequested&&AccountSafety.authorize(this,"readiness_finish")
        Notifier.readinessResult(this,run,ok,if(!ready.ready)ready.reason else if(!ana)"ANA页面未稳定，任务未启动" else if(!unchanged)"记录发生变化，请检查" else AccountSafety.message(this))
        if(ok)TaskExit.finish(this,run,true,lockAfter=false)
    }
    fun resumeExistingChallengeCheck(){
        check(BuildConfig.DEBUG)
        auxiliary("RECOVER","恢复已记录的同一广告") { run->
            val date=TokyoDate.of();val a=ChallengeStore.rows(this,date)
            val pending=(0 until a.length()).map{a.getJSONObject(it)}.filter{it.optString("state") in setOf("AD_OPENING","UNCONFIRMED","JOINED")}.single()
            val cat=Cat.ofName(pending.getString("cat"))!!;val km=(pending.getInt("meters")+999)/1000
            val settings=Prefs.loadBlocking(this).copy(catKm=Prefs.loadBlocking(this).catKm+(cat.name to km))
            val step=ChallengeTaskController(this).run(run,listOf(cat),allCards=true,settingsOverride=settings);val result=step.detail
            Evidence.write(this,"r44_existing_challenge_"+run+".txt",result)
            Notifier.challengeSummary(this,run,result)
            Logger.i("RECOVER_TEST","run="+run+" "+result.lineSequence().firstOrNull())
            // Codex review B6 (4): this run's own result decides first; an older coverage never finishes it.
            TaskExit.finish(this,run,DebugExitPolicy.finished(step.state,ChallengeScanStore.runOf(this,date,cat),run,!ChallengeStore.hasPending(this,date),
                !ChallengeScanStore.journalOpen(this,date,cat,km),CategoryCompletionPolicy.covers(ChallengeStore.coverage(this,date,cat),km)))
        }
    }

    @Synchronized
    fun startCategoryTest(cat:Cat,navigateOnly:Boolean,resumeScope:Boolean=false){
        check(BuildConfig.DEBUG){"debug_only_category_test"};if(isRunning)return
        check(navigateOnly||cat.longDistance){"acceptance_test_only_for_new_modes"}
        val run=(if(navigateOnly)"NAV" else "CH")+java.util.UUID.randomUUID().toString();val date=TokyoDate.of()
        currentRun=ActiveRun(run);stopRequested=false;isRunning=true
        scope.launch{
            val overlay=OverlayKeeper(this@AutoAccessibilityService)
            @Suppress("DEPRECATION") val wake=(getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager).newWakeLock(android.os.PowerManager.SCREEN_DIM_WAKE_LOCK,"tuffy:category_test")
            try{
                wake.acquire(2*60*60*1000L);overlay.show();RunForegroundService.start(this@AutoAccessibilityService,"核验"+cat.title+"任务")
                val settings=Prefs.loadBlocking(this@AutoAccessibilityService)
                val stored=ChallengeStore.rows(this@AutoAccessibilityService,date)
                val pending=(0 until stored.length()).map{stored.getJSONObject(it)}.filter{it.optString("state") in setOf("AD_OPENING","UNCONFIRMED","JOINED")}
                val bound=pending.singleOrNull()?.takeIf{it.optString("cat")==cat.name} ?: if(resumeScope)(0 until stored.length()).map{stored.getJSONObject(it)}.filter{it.optString("cat")==cat.name&&it.optInt("boost")==5}.minByOrNull{it.optInt("meters")} else null
                var card:ChallengeCard?=null
                if(bound==null){
                    val engine=AutomationEngine(this@AutoAccessibilityService,settings)
                    check(engine.prepareFilteredCategory(cat)){"test_category_unreachable"}
                    card=engine.nextFilteredChallenge(cat,20_000_000,emptySet())
                }
                val meters=bound?.optInt("meters")?:card?.meters
                val meta=org.json.JSONObject().put("date",date).put("cat",cat.name).put("nativeFilteredNavigation",bound==null).put("resumingBoundAttempt",bound!=null)
                    .put("actualTitle",bound?.optString("title")?:card?.title?:"").put("meters",meters).put("navigateOnly",navigateOnly)
                Evidence.write(this@AutoAccessibilityService,"r43_category_"+cat.name+"_"+run+".json",meta.toString(2))
                if(!navigateOnly){
                    check(meters!=null&&meters>0){"no_real_today_remote_card"};val km=(meters+999)/1000
                    val step=ChallengeTaskController(this@AutoAccessibilityService).run(run,listOf(cat),allCards=true,adBudget=6,settingsOverride=settings.copy(catKm=settings.catKm+(cat.name to km)))
                    val result=step.detail
                    Evidence.write(this@AutoAccessibilityService,"challenge_result_"+run+".txt",result)
                    RunStore.appendHistory(this@AutoAccessibilityService,run,result);Notifier.challengeSummary(this@AutoAccessibilityService,run,result)
                    Logger.i("REMOTE_TEST","END run="+run+" cat="+cat+" "+result.lineSequence().firstOrNull())
                    TaskExit.finish(this@AutoAccessibilityService,run,DebugExitPolicy.finished(step.state,ChallengeScanStore.runOf(this@AutoAccessibilityService,date,cat),run,
                        !ChallengeStore.hasPending(this@AutoAccessibilityService,date),!ChallengeScanStore.journalOpen(this@AutoAccessibilityService,date,cat,km),
                        CategoryCompletionPolicy.covers(ChallengeStore.coverage(this@AutoAccessibilityService,date,cat),km)))
                }
            }catch(e:Exception){Logger.e("REMOTE_TEST","run="+run+" "+e.message,e);Evidence.write(this@AutoAccessibilityService,"r43_category_error_"+run+".txt",e.toString());FaultStore.capture(this@AutoAccessibilityService,run,"category",e.message.orEmpty())}
            finally{overlay.hide();if(wake.isHeld)wake.release();if(currentRunId==run){isRunning=false;stopRequested=false;RunForegroundService.stop(this@AutoAccessibilityService)}}
        }
    }

    @Synchronized
    fun startStartupCheck(){
        check(BuildConfig.DEBUG){"debug_only_startup_test"};if(isRunning)return
        val run="LOGIN"+java.util.UUID.randomUUID().toString();val date=TokyoDate.of()
        currentRun=ActiveRun(run);stopRequested=false;isRunning=true
        scope.launch{
            val overlay=OverlayKeeper(this@AutoAccessibilityService)
            @Suppress("DEPRECATION") val wake=(getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager).newWakeLock(android.os.PowerManager.SCREEN_DIM_WAKE_LOCK,"tuffy:startup_check")
            try{
                wake.acquire(10*60*1000L);overlay.show();RunForegroundService.start(this@AutoAccessibilityService,"检查每日签到与启动弹窗")
                val result=StartupFlow(this@AutoAccessibilityService).prepare(run)
                Evidence.write(this@AutoAccessibilityService,"r43_startup_"+run+".json",org.json.JSONObject().put("date",date).put("ok",result.ok).put("loginState",result.loginState).put("closedPopups",result.closedPopups).put("reason",result.reason).put("loginRecord",LoginBonusStore.read(this@AutoAccessibilityService,date)).toString(2))
                Logger.i("STARTUP_TEST","run="+run+" state="+result.loginState+" ok="+result.ok)
            }finally{overlay.hide();if(wake.isHeld)wake.release();if(currentRunId==run){isRunning=false;stopRequested=false;RunForegroundService.stop(this@AutoAccessibilityService)}}
        }
    }

    @Synchronized
    fun startDailyRoutine(reason:String="manual",originalMode:RoutineRunMode?=null,runDay:String=TokyoDate.of()){
        if(isRunning||TokyoDate.of()!=runDay)return
        startDailyRoutineLocked(reason,originalMode,runDay)
    }

    @Synchronized internal fun startScheduledRoutineRetry(runDay:String,refusal:()->IndependentRetryCollision.Admission?,
                                                         debit:()->Boolean):IndependentRetryCollision.Admission =
        startDailyRoutineLocked("auto_retry",null,runDay,refusal,debit)

    @Synchronized internal fun startLegacyNativeHandoff(approved:NativeResumeEpisode.Ticket):Boolean {
        val date=TokyoDate.of()
        if(instance!==this||scope.coroutineContext[kotlinx.coroutines.Job]?.isActive!=true||isRunning||approved.day!=date||CheckinRuntime.activeApp!=null||
            AccountSafetyStore.pending(this)!=null||!NativeDailyLaunchRecovery.awakeUnlocked(this)||
            NativeResumeEpisode.offeredLegacyHandoff(this,date)!=approved)return false
        return startDailyRoutineLocked("manual_native_handoff",null,date,legacyApproval=approved)==IndependentRetryCollision.Admission.STARTED
    }

    /** All entry points already hold this service monitor. The retry gate publishes before releasing it. */
    private fun startDailyRoutineLocked(reason:String,originalMode:RoutineRunMode?,runDay:String,
            retryRefusal:(()->IndependentRetryCollision.Admission?)?=null,retryDebit:(()->Boolean)?=null,
            legacyApproval:NativeResumeEpisode.Ticket?=null):IndependentRetryCollision.Admission{
        val mode=RoutineRunModes.choose(reason,originalMode)
        val run="RT"+java.util.UUID.randomUUID().toString()
        // H14 X3 (Codex X1 review a4): the run's own JST day, carried to its finish so a run that ends after midnight never
        // writes the next day's retry state or cancels the next day's recovery.
        val exitFence=RoutineExitFence(preflightPending=true)
        val nativeHandoffLease=if(legacyApproval==null)null else{
            CheckinRuntime.ownership.reserveIdleNativeHandoff(run)?:return IndependentRetryCollision.Admission.OTHER_BUSY
        }
        if(nativeHandoffLease!=null&&(instance!==this||scope.coroutineContext[kotlinx.coroutines.Job]?.isActive!=true||
                CheckinRuntime.activeApp!=null||TokyoDate.of()!=runDay)){
            CheckinRuntime.ownership.release(nativeHandoffLease)
            return IndependentRetryCollision.Admission.OTHER_BUSY
        }
        fun publish(){currentRun=ActiveRun(run,runDay,exitFence,admitsGeneralNativeResume=!mode.challengesOnly);stopRequested=false;stopReason="";isRunning=true}
        if(nativeHandoffLease!=null){
            currentRun=ActiveRun(run,runDay,exitFence,explicitManualLease=true,explicitNativeHandoff=true)
            stopRequested=false;stopReason="";isRunning=true
        }else if(retryRefusal==null)publish()
        else{
            val result=IndependentRetryCollision.admit(this,refusal={
                retryRefusal()?:when {
                    instance==null->IndependentRetryCollision.Admission.SERVICE_LOST
                    instance!==this->IndependentRetryCollision.Admission.SERVICE_REPLACED
                    scope.coroutineContext[kotlinx.coroutines.Job]?.isActive!=true->IndependentRetryCollision.Admission.SERVICE_LOST
                    else->null
                }
            },owner={activeRunForRetry?:if(isRunning)"" else null},debit=checkNotNull(retryDebit),publish={
                // The original ticket is already consumed. Never publish busy on a dead/replaced scope, or retry its debit.
                if(instance!==this||scope.coroutineContext[kotlinx.coroutines.Job]?.isActive!=true)false
                else{publish();true}
            })
            if(result!=IndependentRetryCollision.Admission.STARTED)return result
        }
        loginFyberRetry.publish(run,retryRefusal!=null&&retryDebit!=null&&legacyApproval==null&&!mode.challengesOnly)
        var legacyFgsAttempted=false
        fun releaseNativeHandoff(token:UiOwnership.Token){
            val handBack=synchronized(this){
                val ownRun=instance===this&&currentRunId==run
                if(ownRun){
                    if(legacyFgsAttempted)RunForegroundService.stop(this)
                    isRunning=false;stopRequested=false;currentRun=ActiveRun("")
                }
                val released=CheckinRuntime.ownership.release(token)
                ownRun&&released&&CheckinRuntime.ownership.owner()==null
            }
            // A check-in that waited on this exact lease gets only its existing pending handback.
            // Do not mark an ANA due alarm handled, and do not create another schedule.
            if(handBack)scope.launch(kotlinx.coroutines.Dispatchers.IO){
                if(instance===this@AutoAccessibilityService&&!isRunning&&CheckinRuntime.ownership.owner()==null)
                    CheckinRuntime.resumePending(this@AutoAccessibilityService)
            }
        }
        val main=scope.launch{
            var endState="BLOCKED";var endDetail="";var cancelled=false
            var completedSummary:String?=null
            try{
                if(legacyApproval==null)AnaProcessRecovery.controllerStarting(this@AutoAccessibilityService,run,mode,runDay)
                else legacyFgsAttempted=true
                if(!RunForegroundService.ensure(this@AutoAccessibilityService,"每日流程执行中")){
                    if(legacyApproval!=null){
                        endDetail="manual_native_handoff_foreground_not_established_no_input"
                        completedSummary="系统未允许本次前台运行，没有向 ANA 发送操作。"
                        Logger.w("ROUTINE","run=$run $endDetail")
                    }else{
                        endState="DEFERRED" // AnaProcessRecovery owns this restart
                        if(reason.startsWith("persistent_"))AnaProcessRecovery.defer(this@AutoAccessibilityService,"foreground_start_temporarily_disallowed",runDay)
                        else AnaProcessRecovery.deferUnstarted(this@AutoAccessibilityService,run,runDay)
                    }
                    return@launch
                }
                Logger.i("ROUTINE","START run=$run reason=$reason")
                scope.launch{while(isRunning&&currentRunId==run){MemoryTrace.record(this@AutoAccessibilityService,"routine_active");kotlinx.coroutines.delay(60_000)}}
                val (outcome,summary)=if(legacyApproval==null)
                    DailyRoutineController(this@AutoAccessibilityService).run(run,mode.manual,mode.challengesOnly,runDay,exitFence)
                else DailyRoutineController(this@AutoAccessibilityService).run(run,mode.manual,mode.challengesOnly,runDay,exitFence,legacyApproval)
                endState=outcome.state;endDetail=outcome.detail
                if(legacyApproval==null)AnaProcessRecovery.controllerFinished(this@AutoAccessibilityService,outcome.state,runDay)
                completedSummary=summary
                Logger.i("ROUTINE","END run=$run state="+outcome.state)
                exitFence.deviceExit{
                    if(outcome.state!="DONE")FaultStore.capture(this@AutoAccessibilityService,run,"routine",outcome.detail)
                    val keepManualAdScene=TaskExitPolicy.keepManualDailyAdScene(reason,outcome)
                    if(keepManualAdScene)Logger.i("EXIT","run=$run scene kept, manual_daily_ad_waiting_for_original_evidence_no_lock")
                    TaskExit.finish(this@AutoAccessibilityService,run,TaskExitPolicy.routineFinished(outcome.state),lockAfter=!keepManualAdScene)
                }
            }catch(e:kotlinx.coroutines.CancellationException){
                // Cancellation is not a business failure: record it, let finally release the run, then propagate.
                cancelled=true;endDetail="cancelled:"+stopReason.ifBlank{"lifecycle"}
                if(legacyApproval==null)runCatching{AnaProcessRecovery.controllerFinished(this@AutoAccessibilityService,"STOPPED",runDay)}
                Logger.w("ROUTINE","run=$run cancelled reason="+stopReason.ifBlank{"lifecycle"})
                throw e
            }catch(e:Exception){endDetail=e.message.orEmpty();if(legacyApproval==null)runCatching{AnaProcessRecovery.controllerFinished(this@AutoAccessibilityService,"BLOCKED",runDay)};Logger.e("ROUTINE","execution failed",e);Notifier.routineSummary(this@AutoAccessibilityService,run,"每日流程中止，请查看手机记录")
                exitFence.deviceExit{
                    runCatching{FaultStore.capture(this@AutoAccessibilityService,run,"routine",e.message.orEmpty())}
                // A failed run also ends with the screen locked (scene kept); the retry wakes and unlocks first.
                    try{TaskExit.finish(this@AutoAccessibilityService,run,false)}catch(c:kotlinx.coroutines.CancellationException){throw c}catch(x:Exception){Logger.e("EXIT","run=$run lock after failure: "+x.message,x)}
                }
            }
            finally{
                // Read before the fields are reset below; the retry decision needs the real ending.
                val finalState=RoutineRetryPolicy.terminalState(endState,if(currentRunId==run)stopReason else "",cancelled)
                if(nativeHandoffLease!=null){
                    releaseNativeHandoff(nativeHandoffLease)
                }else if(currentRunId==run){isRunning=false;stopRequested=false;RunStore.setLastRunAt(this@AutoAccessibilityService,System.currentTimeMillis());RunForegroundService.stop(this@AutoAccessibilityService)}
                completedSummary?.let{fallback->runCatching {
                    val row=RoutineStore.read(this@AutoAccessibilityService,runDay)?.takeIf{it.optString("runId")==run}
                    val message=row?.let{RoutineSummary.display(it,false)}?:fallback
                    lastSummary=message
                    RunStore.appendHistory(this@AutoAccessibilityService,run,message)
                    Notifier.routineSummary(this@AutoAccessibilityService,run,message)
                }.onFailure{Logger.w("ROUTINE","run=$run summary_publish_failed "+it.javaClass.simpleName)}}
                Logger.i("ROUTINE","run=$run terminal=$finalState reported=$endState cancelled=$cancelled")
                if(!mode.challengesOnly&&legacyApproval==null)RoutineRetry.afterRun(this@AutoAccessibilityService,run,finalState,endDetail,runDay)
                else Logger.i("RETRY","run=$run explicit_scope_no_automatic_retry")
                DailyDigest.evaluate(this@AutoAccessibilityService)
            }
        }
        // A cancelled coroutine might never enter its try/finally; release only the exact idle-only owner.
        nativeHandoffLease?.let{token->main.invokeOnCompletion{releaseNativeHandoff(token)}}
        // Each step has its own bound, the run had none: a hang would hold the phone and every check-in.
        scope.launch{
            kotlinx.coroutines.delay(ROUTINE_WATCHDOG_MS)
            if(!isRunning||currentRunId!=run)return@launch
            Logger.w("ROUTINE","watchdog run=$run exceeded "+ROUTINE_WATCHDOG_MS/60_000+"min; safe stop")
            if(legacyApproval==null)RoutineRetry.watchdogRun=run
            requestStop("watchdog")
            kotlinx.coroutines.delay(10*60_000L)
            if(isRunning&&currentRunId==run){Logger.w("ROUTINE","watchdog run=$run still active after stop; cancelling");main.cancel()}
        }
        return IndependentRetryCollision.Admission.STARTED
    }

    /**
     * 每日广告任务：固定 25 次上限，与挑战引擎完全独立。
     * 同一时刻只允许一个广告任务实例。
     */
    @Synchronized
    fun startDailyAds(reason: String, maxAttempts: Int = DAILY_AD_LIMIT, manualNew: Boolean = false) {
        if (isRunning) {
            Logger.w("ADTASK", "already running, ignore trigger: $reason")
            return
        }
        val st = Prefs.loadBlocking(this)
        if (!st.adEnabled) {
            Logger.i("ADTASK", "ad task disabled, skip trigger: $reason")
            return
        }
        val runId = "AD" + java.util.UUID.randomUUID().toString()
        val admittedDay=TokyoDate.of()
        currentRun=ActiveRun(runId)
        stopRequested = false
        isRunning = true
        scope.launch {
            var result: DailyAdResult? = null
            try {
                if(TokyoDate.of()!=admittedDay){
                    result=DailyAdResult(runId,admittedDay,0,0,0,0,0,false,false,"date_changed","手机日期已变化")
                    Logger.i("ADTASK","run=$runId rejected=admitted_day_expired")
                    return@launch
                }
                check(RunForegroundService.ensure(this@AutoAccessibilityService,"广告任务 $runId")){"foreground_execution_unavailable"}
                Logger.i("ADTASK", "=== $runId START reason=$reason ===")
                val r = DailyAdTaskController(this@AutoAccessibilityService).run(runId, reason, maxAttempts, manualNew,admittedDay=admittedDay)
                result = r
                DailyAdStore.saveResult(this@AutoAccessibilityService, r)
                Logger.i("ADTASK", "=== $runId END ${r.line()} detail=${r.detail} ===")
                RunStore.appendHistory(this@AutoAccessibilityService, runId, "AD ${r.line()}")
                lastSummary = r.line()
                Notifier.dailyAdSummary(this@AutoAccessibilityService, r)
                TaskExit.finish(this@AutoAccessibilityService,runId,r.limitReached&&!r.stopped&&r.blockedReason.isBlank()&&
                    DayReceiptFacts.counter(this@AutoAccessibilityService,r.date).complete)
            } catch (t: Throwable) {
                Logger.e("ADTASK", "run crashed: ${t.message}", t)
            } finally {
                if (currentRunId == runId) {
                    isRunning = false
                    stopRequested = false
                }
                RunStore.setLastRunAt(this@AutoAccessibilityService, System.currentTimeMillis())
                if (result == null) {
                    val date = admittedDay
                    val c = runCatching { DailyAdStore.counters(this@AutoAccessibilityService, date) }.getOrNull()
                    if (c != null) {
                    val fallback = DailyAdResult(
                        runId, date, c.started, c.completed, c.rewardConfirmed,
                        c.failed, c.unconfirmed, false, false, "crashed", "crashed"
                    )
                    DailyAdStore.saveResult(this@AutoAccessibilityService, fallback)
                    Notifier.dailyAdSummary(this@AutoAccessibilityService, fallback)
                    } else Notifier.storageBlocked(this@AutoAccessibilityService)
                }
                RunForegroundService.stop(this@AutoAccessibilityService)
            }
        }
    }

    private fun standaloneBudget(day:String):StandaloneAdsOnly.Budget? {
        val revision=Prefs.fixedRevision.get()
        val saved=Prefs.loadBlocking(this)
        val wall=System.currentTimeMillis()
        val elapsed=android.os.SystemClock.elapsedRealtime()
        if(TokyoDate.of(wall)!=day||!saved.adEnabled||!Prefs.fixedLive(revision))return null
        val d=FixedSweepPlan.date(wall)
        // The source day cannot be crossed. Use the actual existing ANA registration,
        // and do not work over a same-day original delivery that is already due.
        var stop=FixedSweepPlan.at(d.plusDays(1),0)
        val registered=if(saved.enabled&&saved.mode.today){
            val actual=CheckinRuntime.appliedAnaDue(saved.hour,saved.minute)?:return null
            val nominal=FixedSweepPlan.at(d,saved.hour*60+saved.minute)
            val delivered=getSharedPreferences("ana_ad_schedule",0).getString("dispatched_date","")==day
            if(!delivered){
                if(nominal<=wall)return null
                stop=minOf(stop,nominal,actual.takeIf{TokyoDate.of(it)==day}?:nominal)
            }
            actual
        }else null
        if(saved.enabled&&saved.mode.tomorrow){
            val start=TomorrowWindowPolicy.start(saved.tomorrowHour,saved.tomorrowMinute)
            if(DayFirstGrid.minutes(start).isNotEmpty()){
                // Reserve a real configured 1006 grid opportunity including its delivery grace.
                stop=minOf(stop,DayFirstGrid.next(wall-DayFirstGrid.GRACE,start))
            }
        }
        return StandaloneAdsOnly.Budget(revision,wall,elapsed,stop,registered)
            .takeIf{Prefs.fixedLive(revision)&&it.fits(wall,elapsed,StandaloneAdsOnly.ADMISSION_BUDGET_MS)}
    }

    private fun idleForStandaloneAds(day:String,budget:StandaloneAdsOnly.Budget,owner:UiOwnership.Token?=null):Boolean =
        instance===this&&scope.coroutineContext[kotlinx.coroutines.Job]?.isActive==true&&TokyoDate.of()==day&&!isRunning&&
            !Scheduler.dailyEntering&&!CheckinRuntime.protected(this)&&CheckinRuntime.activeApp==null&&
            CheckinRuntime.ownership.owner()==owner&&Prefs.fixedLive(budget.revision)&&
            (budget.registered==null||CheckinRuntime.anaDue()==budget.registered)&&
            budget.fits(System.currentTimeMillis(),android.os.SystemClock.elapsedRealtime(),StandaloneAdsOnly.ADMISSION_BUDGET_MS)

    @Synchronized internal fun startStandaloneDailyAds(request:StandaloneAdsOnly.Request):Boolean {
        val admittedDay=TokyoDate.of()
        if(standaloneAdsProbe?.isActive==true)return false
        val budget=standaloneBudget(admittedDay)?:return false
        if(!idleForStandaloneAds(admittedDay,budget))return false
        val controller=DailyAdTaskController(this)
        val runId="AD"+java.util.UUID.randomUUID().toString()
        standaloneAdsProbe=scope.launch {
            val diagnostic=StandaloneAdsProbeDiagnostics(budget.elapsed,android.os.SystemClock::elapsedRealtime)
            fun emitProbe(end:StandaloneAdsProbeDiagnostics.End){
                val prefix=if(end==StandaloneAdsProbeDiagnostics.End.OBSERVATION_ENDED)
                    "standalone_read_only_ended_without_native_ana" else "standalone_read_only_claim_refused"
                runCatching{Logger.i("ADTASK",prefix+" "+diagnostic.summary(end))}
            }
            val frame=controller.awaitStandaloneRequest(admittedDay,diagnostic){idleForStandaloneAds(admittedDay,budget)}
            if(frame==null){emitProbe(StandaloneAdsProbeDiagnostics.End.OBSERVATION_ENDED);return@launch}
            val only=synchronized(this@AutoAccessibilityService){
                StandaloneAdsOnly.claim(admittedDay,frame,{owner->idleForStandaloneAds(admittedDay,budget,owner)},
                    {controller.standaloneRequestCandidate(admittedDay)},{CheckinRuntime.ownership.reserveIdleDailyAds(runId)},
                    {CheckinRuntime.ownership.release(it)})?.copy(budget=budget)?.also{
                    // Normal RT hooks can preempt check-ins and mark the scheduled due handled; this is only Ads.
                    currentRun=ActiveRun(runId,explicitManualLease=true)
                    stopRequested=false
                    stopReason=""
                    isRunning=true
                }
            }
            if(only==null){emitProbe(StandaloneAdsProbeDiagnostics.End.CLAIM_REFUSED);return@launch}
            var foreground=false
            val svc=this@AutoAccessibilityService
            val r=try {
                if(TokyoDate.of()!=admittedDay||stopRequested||
                    !CheckinRuntime.ownership.valid(only.lease,android.os.SystemClock.elapsedRealtime()))return@launch
                foreground=RunForegroundService.ensure(svc,"Daily Ads $runId")
                if(!foreground)return@launch
                Logger.i("ADTASK","=== $runId START standalone="+request.reason+" source_day=$admittedDay ===")
                controller.runStandalone(only,request,frame)
            } catch(e:kotlinx.coroutines.CancellationException){throw e}
              catch(e:Exception){Logger.e("ADTASK","standalone_run_failed: "+e.javaClass.simpleName,e);return@launch}
            finally {
                try {
                    if(foreground)RunForegroundService.stop(this@AutoAccessibilityService)
                } finally {
                    synchronized(this@AutoAccessibilityService){
                        if(currentRunId==runId){isRunning=false;stopRequested=false}
                        CheckinRuntime.ownership.release(only.lease)
                    }
                }
            }
            // Strict Settings results are their own run diagnostics, never the shared daily result/preferences.
            Logger.i("ADTASK","=== $runId END "+r.line()+" detail="+r.detail+" ===")
        }
        return true
    }

    /** 独立详情诊断：只识别/关闭详情，不进入任何参加或广告领取流程。 */
    @Synchronized
    fun startDetailDiagnostic(observeOnly: Boolean) {
        if (isRunning) {
            Logger.w("RUN", "already running, ignore detail diagnostic")
            return
        }
        val runId = "D" + System.currentTimeMillis()
        currentRun=ActiveRun(runId)
        stopRequested = false
        isRunning = true
        scope.launch {
            RunForegroundService.start(this@AutoAccessibilityService, "详情诊断 $runId")
            var summary = "crashed"
            try {
                Logger.i("DIAG", "=== $runId START observeOnly=$observeOnly ===")
                val engine = AutomationEngine(this@AutoAccessibilityService, Prefs.loadBlocking(this@AutoAccessibilityService))
                summary = engine.runDetailDiagnostic(runId, observeOnly)
            } catch (t: Throwable) {
                Logger.e("DIAG", "detail diagnostic crashed: ${t.message}", t)
                summary = "crashed:${t.javaClass.simpleName}"
            } finally {
                isRunning = false
                stopRequested = false
                lastSummary = "$runId $summary"
                Logger.i("DIAG", "=== $runId END $summary ===")
                Evidence.write(
                    this@AutoAccessibilityService,
                    "detail_result_$runId.json",
                    org.json.JSONObject().apply {
                        put("runId", runId)
                        put("observeOnly", observeOnly)
                        put("summary", summary)
                        put("finishedAt", System.currentTimeMillis())
                    }.toString(2)
                )
                RunForegroundService.stop(this@AutoAccessibilityService)
            }
        }
    }

    @Synchronized
    fun startChallenges(categories: List<Cat> = listOf(Cat.WALK, Cat.BIKE, Cat.MOV_ANY, Cat.CAR), allCards: Boolean = false, adBudget: Int = 6, pilot: Boolean = false, resumePilot: Cat? = null, reviewedNoGain: Boolean = false, reviewedReceipt: Boolean = false, reviewedInitial: Boolean = false, reviewedTitle: String? = null, settingsOverride:AppSettings?=null) {
        if (isRunning) return
        val runId = "CH" + java.util.UUID.randomUUID().toString()
        val settings=settingsOverride?:Prefs.loadBlocking(this)
        val frozen=TravelSelectionPolicy.queue(categories,settings).associateWith{settings.kmOf(it)*1000}
        currentRun=if(pilot||resumePilot!=null)ActiveRun(runId) else ActiveRun(runId,
            nativeChallengeDay=TokyoDate.of(),nativeChallengeLimits=frozen)
        stopRequested = false; isRunning = true
        scope.launch {
            try {
                check(RunForegroundService.ensure(this@AutoAccessibilityService,"挑战接取与 Boost")){"foreground_execution_unavailable"}
                Logger.i("CHBOOST", "START run=$runId categories=$categories budget=$adBudget pilot=$pilot")
                var state = ""
                lastSummary = if (BuildConfig.DEBUG && resumePilot != null) ChallengeTaskController(this@AutoAccessibilityService).continuePilot(runId, resumePilot, reviewedNoGain, reviewedReceipt, reviewedInitial, reviewedTitle)
                    else ChallengeTaskController(this@AutoAccessibilityService).run(runId, categories, allCards, adBudget, pilot,settingsOverride).also { state = it.state }.detail
                Evidence.write(this@AutoAccessibilityService, "challenge_result_" + runId + ".txt", lastSummary)
                RunStore.appendHistory(this@AutoAccessibilityService, runId, lastSummary)
                Notifier.challengeSummary(this@AutoAccessibilityService, runId, lastSummary)
                val settings=settingsOverride?:Prefs.loadBlocking(this@AutoAccessibilityService)
                // Codex review B4: this run's own result must be DONE; old coverage and the ledger alone never finish it.
                TaskExit.finish(this@AutoAccessibilityService,runId,allCards&&!pilot&&state=="DONE"&&!ChallengeStore.hasPending(this@AutoAccessibilityService,TokyoDate.of())&&categories.all{CategoryCompletionPolicy.covers(ChallengeStore.coverage(this@AutoAccessibilityService,TokyoDate.of(),it),settings.kmOf(it))})
            } catch (t: Throwable) {
                Logger.e("CHBOOST", "controller crashed", t)
                Notifier.challengeSummary(this@AutoAccessibilityService, runId, "挑战执行中止：" + t.message)
            } finally {
                isRunning = false; stopRequested = false
                RunForegroundService.stop(this@AutoAccessibilityService)
            }
        }
    }

    fun startRun(reason: String) {
        Logger.w("RUN", "challenge execution paused; ignoring trigger: $reason")
        return
    }

    @Synchronized
    private fun retainedChallengeRun(reason: String) {
        if (isRunning) {
            Logger.w("RUN", "already running, ignore trigger: $reason")
            return
        }
        val st = Prefs.loadBlocking(this)
        val bypass = reason.contains("manual") || reason.contains("selftest")
        if (!st.enabled && !bypass) {
            Logger.i("RUN", "disabled in settings, skip trigger: $reason")
            return
        }
        if (!bypass) {
            val last = RunStore.lastRunAt(this)
            if (last > 0 && System.currentTimeMillis() - last < 3L * 60 * 60 * 1000) {
                Logger.i("RUN", "ran within 3h, skip trigger: $reason")
                return
            }
        }

        val runId = "R" + System.currentTimeMillis()
        currentRun=ActiveRun(runId)
        stopRequested = false
        isRunning = true

        scope.launch {
            var outcome: RunOutcome? = null
            RunForegroundService.start(this@AutoAccessibilityService, "执行中 $runId")
            try {
                Logger.i("RUN", "=== $runId START reason=$reason ===")
                val queue = QueueBuilder.build(this@AutoAccessibilityService, st).toMutableList()
                Logger.i("RUN", "queue size=${queue.size} :: " + queue.joinToString(",") { it.id })
                Evidence.write(this@AutoAccessibilityService, "settings_snapshot.json", st.toJson())
                Evidence.write(this@AutoAccessibilityService, "queue_${runId}_before.json", AutoTask.listToJson(queue))
                RunStore.saveQueue(this@AutoAccessibilityService, runId, queue)

                val engine = AutomationEngine(this@AutoAccessibilityService, st)
                outcome = engine.execute(runId, queue)
                RunStore.saveQueue(this@AutoAccessibilityService, runId, queue)
                Evidence.write(this@AutoAccessibilityService, "queue_${runId}_after.json", AutoTask.listToJson(queue))
            } catch (t: Throwable) {
                Logger.e("RUN", "run crashed: ${t.message}", t)
            } finally {
                isRunning = false
                val o = outcome ?: RunOutcome(runId, 0, 0, 0, 0, 0, stopRequested, "crashed")
                stopRequested = false
                lastSummary = o.line()
                RunStore.setLastRunAt(this@AutoAccessibilityService, System.currentTimeMillis())
                RunStore.record(this@AutoAccessibilityService, runId, o.line())
                RunStore.appendHistory(this@AutoAccessibilityService, runId, o.line())
                Logger.i("RUN", "=== $runId END: ${o.line()} ===")
                Logger.i("RUN", "=== $runId DETAIL: ${o.detail} ===")
                Evidence.write(
                    this@AutoAccessibilityService,
                    "result_$runId.json",
                    org.json.JSONObject().apply {
                        put("runId", runId)
                        put("summary", o.line())
                        put("detail", o.detail)
                        put("stopped", o.stopped)
                        put("finishedAt", System.currentTimeMillis())
                    }.toString(2)
                )
                Notifier.summary(this@AutoAccessibilityService, o)
                RunForegroundService.stop(this@AutoAccessibilityService)
            }
        }
    }
}
