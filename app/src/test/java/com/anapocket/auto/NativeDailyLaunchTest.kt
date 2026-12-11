package com.anapocket.auto

import org.junit.Assert.*
import org.junit.Test

class NativeDailyLaunchTest {
    private val stamp=NativeDailyLaunch.Stamp(1,11,22,"risk-initial","none")
    private val ticket=NativeDailyLaunch.Ticket("DAILY|date|child|1|start","date","original","incident",1000L,stamp)
    private class Store(var state:String?=NativeDailyLaunch.WAIT) { var launchCount=0; var transitions=0 }
    private inner class Runner(val store:Store):NativeDailyLaunch.Port {
        var currentScene=NativeDailyLaunch.Scene.HOME
        var live=true; var owner=true;var original=true; var accepted=true
        var now=2000L;var sameDay="date";var currentKey=ticket.key;var currentStamp:NativeDailyLaunch.Stamp?=stamp
        var afterClaim:()->Unit={};var beforeOwned:()->Unit={}
        val inputs=mutableListOf<String>()
        override fun state()=store.state
        override fun readable()=live&&original&&sameDay==ticket.date&&currentKey==ticket.key&&currentStamp?.lastStopped!=ticket.source
        override fun safe()=readable()&&ticket.validFor(currentKey,sameDay,currentStamp,now)
        override fun scene()=currentScene
        override fun transition(from:String,to:String):Boolean=synchronized(store){
            if(store.state!=from)return false
            store.state=to;store.transitions++
            if(to==NativeDailyLaunch.CLAIMED)afterClaim()
            true
        }
        override fun owned(action:()->Unit):Boolean { beforeOwned();if(!owner)return false;action();return true }
        override fun open():Boolean { inputs+="launch";store.launchCount++;return accepted }
        fun run()=NativeDailyLaunch.step(this)
    }
    @Test fun recreatedProcessCanOpenOnlyAfterPositiveRemovalAndVerifyWithoutAnotherLaunch(){
        val db=Store();val newOwner=Runner(db)
        assertEquals(NativeDailyLaunch.Result.SENT,newOwner.run())
        assertEquals(NativeDailyLaunch.CLAIMED,db.state)
        val afterCrash=Runner(db)
        assertEquals(NativeDailyLaunch.Result.HOLD,afterCrash.run())
        afterCrash.currentScene=NativeDailyLaunch.Scene.NATIVE
        assertEquals(NativeDailyLaunch.Result.VERIFIED,afterCrash.run())
        assertEquals(NativeDailyLaunch.OBSERVED,db.state)
        assertEquals(1,db.launchCount);assertTrue(afterCrash.inputs.isEmpty())
        assertEquals(listOf("launch"),newOwner.inputs)
    }
    @Test fun noLaunchFromAmbiguousOldStatesAndAlreadyOpenNativeNeedsNoLaunch(){
        for(old in listOf(null,"REQUESTED","REMOVAL_NOT_CONFIRMED","BLANK_TASK_REMOVED","BLANK_RELAUNCHED","BLOCKED_NO_REPEAT")){
            val r=Runner(Store(old));assertEquals(NativeDailyLaunch.Result.NONE,r.run());assertEquals(0,r.store.launchCount)
        }
        val r=Runner(Store());r.currentScene=NativeDailyLaunch.Scene.NATIVE
        assertEquals(NativeDailyLaunch.Result.VERIFIED,r.run());assertEquals(0,r.store.launchCount)
    }
    @Test fun beforeAndAfterClaimRevocationAndCallFailureNeverCauseTwoInvocations(){
        for(disable in listOf<(Runner)->Unit>({it.live=false},{it.original=false},{it.currentScene=NativeDailyLaunch.Scene.OTHER},{it.sameDay="new"})){
            val a=Runner(Store());a.beforeOwned={disable(a)};assertEquals(NativeDailyLaunch.Result.HOLD,a.run())
            assertEquals(NativeDailyLaunch.WAIT,a.store.state);assertEquals(0,a.store.launchCount)
            val b=Runner(Store());b.afterClaim={disable(b)};assertEquals(NativeDailyLaunch.Result.HOLD,b.run())
            assertEquals(NativeDailyLaunch.CLAIMED,b.store.state);assertEquals(0,b.store.launchCount)
            assertEquals(NativeDailyLaunch.Result.HOLD,Runner(b.store).run());assertEquals(0,b.store.launchCount)
        }
        val noOwner=Runner(Store());noOwner.owner=false;assertEquals(NativeDailyLaunch.Result.HOLD,noOwner.run());assertEquals(NativeDailyLaunch.WAIT,noOwner.state())
        val fail=Runner(Store());fail.accepted=false;assertEquals(NativeDailyLaunch.Result.HOLD,fail.run())
        assertEquals(NativeDailyLaunch.Result.HOLD,Runner(fail.store).run());assertEquals(1,fail.store.launchCount)
    }
    @Test fun competingControllersNeverBothLaunchEvenIfTheOtherRunsInsideClaimBoundary(){
        val db=Store();val a=Runner(db);val b=Runner(db)
        a.beforeOwned={assertEquals(NativeDailyLaunch.Result.SENT,b.run())}
        assertEquals(NativeDailyLaunch.Result.HOLD,a.run());assertEquals(1,db.launchCount)
    }
    @Test fun staleTicketOnAlreadyValidNativeUiOnlyObservesWithNoStateOrRunProgress(){
        for(invalidate in listOf<(Runner)->Unit>({it.now=ticket.removedAt+NativeDailyLaunch.WINDOW+1},{it.currentStamp=stamp.copy(boot=2)},
            {it.currentStamp=stamp.copy(appInstall=99)},{it.currentStamp=stamp.copy(riskEpoch="acknowledged")})){
            for(state in listOf(NativeDailyLaunch.WAIT,NativeDailyLaunch.CLAIMED)){
                val r=Runner(Store(state));invalidate(r)
                assertEquals(NativeDailyLaunch.Result.HOLD,r.run()) // stale HOME still cannot launch
                r.currentScene=NativeDailyLaunch.Scene.NATIVE
                repeat(12){val observed=r.run();assertEquals(NativeDailyLaunch.Result.REVIEW_ONLY,observed);assertFalse(NativeDailyLaunch.repeatAfter(observed))}
                assertEquals(state,r.state());assertEquals(0,r.store.transitions);assertTrue(r.inputs.isEmpty())
            }
        }
    }
    @Test fun retainedLockedTicketCannotInvokeOrdinaryReadinessOrEmitUiAction()=kotlinx.coroutines.runBlocking {
        var ordinary=0
        suspend fun readiness(passive:Boolean,awake:Boolean)=NativeDailyLaunch.readiness(passive,{awake}){ordinary++;DeviceReadyResult(true)}
        assertFalse(readiness(true,false).ready);assertTrue(readiness(true,true).ready);assertEquals(0,ordinary)
        assertTrue(readiness(false,false).ready);assertEquals(1,ordinary)
        val src=listOf("src/main/java/com/anapocket/auto","app/src/main/java/com/anapocket/auto").map{java.io.File(it,"DailyRoutine.kt")}.first{it.isFile}.readText()
        val fence=src.indexOf("val passive=NativeDailyLaunch.resolvePassiveProbe(!challengesOnly&&legacyApproval==null,")
        assertTrue(fence>=0&&src.indexOf("NativeDailyLaunch.prepareOrdinary(passive,copyVeto::clear){overlay.show()}",fence)>fence)
        assertTrue(src.indexOf("NativeDailyLaunchRecovery.passiveReadiness(svc,date,readOnly=true)",fence)>fence)
        assertTrue(src.indexOf("exitFence::retainedNativePreflight",fence)>fence)
        var probes=0;var fences=0
        suspend fun uncertain(native:Boolean)=NativeDailyLaunch.resolvePassiveProbe(true,
            {probes++;throw IllegalStateException("retained read unavailable")},{native},{fences++})
        assertTrue(runCatching{uncertain(false)}.exceptionOrNull() is IllegalStateException)
        assertFalse(uncertain(true))
        assertEquals(2,probes);assertEquals(2,fences)
        assertTrue(NativeDailyLaunch.resolvePassiveProbe(true,{true},{error("proof not needed")},{error("known")}))
        assertFalse(NativeDailyLaunch.resolvePassiveProbe(false,{error("ineligible read")},{false},{error("ineligible")}))
        var overlays=0;var copyReads=0
        fun prepare(passive:Boolean,clear:Boolean)=NativeDailyLaunch.prepareOrdinary(passive,{copyReads++;clear}){overlays++}
        prepare(true,true);prepare(true,false)
        assertEquals(0,overlays);assertEquals(0,copyReads)
        prepare(false,false);assertEquals(0,overlays);assertEquals(1,copyReads)
        prepare(false,true);assertEquals(1,overlays);assertEquals(2,copyReads)
        assertTrue(src.contains("NativeDailyLaunch.readiness(passive,{NativeDailyLaunchRecovery.awakeUnlocked(svc)}){DeviceReady.ensure(svc,run)}"))
        assertTrue(src.contains("if(nativeReviewOnly)return RoutineStepResult(\"DEFERRED\""))
        val retry=src.substringAfter("while(legacyApproval==null").substringBefore("){")
        assertTrue(retry.contains("!held&&!nativeReviewOnly&&"))
        assertTrue(src.contains("continuation==NativeDailyLaunch.Result.REVIEW_ONLY||"))
    }
    @Test fun passiveHoldAndExceptionNeverCaptureOrLockButOrdinaryFinishedRunsKeepDeviceExit()=kotlinx.coroutines.runBlocking {
        val fence=RoutineExitFence();val actions=mutableListOf<String>()
        suspend fun finish()=fence.deviceExit {actions+=listOf("capture","cleanup","HOME","lock")}
        fence.retainedNativePreflight()
        finish();finish() // early return and exception share the same service fence
        assertTrue(actions.isEmpty())
        fence.deviceActionOrSequenceStarted();finish()
        assertEquals(listOf("capture","cleanup","HOME","lock"),actions)
        actions.clear();RoutineExitFence().deviceExit{actions+="ordinary"};assertEquals(listOf("ordinary"),actions)
        val folder=listOf("src/main/java/com/anapocket/auto","app/src/main/java/com/anapocket/auto").map{java.io.File(it)}.first{it.isDirectory}
        val bridge=java.io.File(folder,"NativeDailyLaunchRecovery.kt").readText()
        assertFalse(bridge.contains("AccountSafety.authorize("));assertFalse(bridge.contains("AccountSafety.frame("))
        assertFalse(bridge.contains("FaultStore.capture("));assertFalse(bridge.contains("Notifier."))
        assertTrue(bridge.contains("AccountSafetyStore.pending(svc)==null"))
        val native=bridge.indexOf("if(pkg==ANA){")
        val exact=bridge.indexOf("it.windowId==root.windowId&&it.packageName?.toString()==ANA",native)
        assertTrue(native>=0&&exact>native&&bridge.indexOf("AccountSafety.cleanNative(svc,frame)",exact)>exact)
        val routine=java.io.File(folder,"DailyRoutine.kt").readText()
        assertTrue(routine.indexOf("if(passive)exitFence.retainedNativePreflight()") in 0 until routine.indexOf("NativeDailyLaunch.readiness(passive,"))
        assertTrue(routine.contains("if(passive&&!held){exitFence.deviceActionOrSequenceStarted();overlay.show()}"))
        val service=java.io.File(folder,"AutoAccessibilityService.kt").readText().substringAfter("fun startDailyRoutine(").substringBefore("finally{")
        assertTrue(service.contains("run(run,mode.manual,mode.challengesOnly,runDay,exitFence)"))
        val scopes=service.split("exitFence.deviceExit{")
        assertEquals(3,scopes.size)
        assertFalse(scopes.first().contains("TaskExit.finish"));assertFalse(scopes.first().contains("FaultStore.capture"))
        for(scoped in scopes.drop(1)){
            val slice=scoped.substringBefore("\n                }")
            assertTrue(slice.contains("FaultStore.capture"));assertTrue(slice.contains("TaskExit.finish"))
        }
    }
    @Test fun exactHomeEventFeedsLiveWindowButWrongWindowOrRecentsNeverCounts(){
        val events=NativeHomeEvents();val pkg="com.miui.home";val launcher="com.miui.home.launcher.Launcher";val ids=setOf("com.miui.home:id/workspace")
        fun home(id:Int)=NativeDailyLaunch.launcherHome(pkg,pkg,events.activityFor(id),ids)
        assertFalse(home(81));events.observe(pkg,launcher,81);assertTrue(home(81));assertFalse(home(82))
        events.observe(pkg,"android.widget.FrameLayout",81);assertTrue(home(81))
        events.observe(pkg,"com.miui.home.recents.RecentsActivity",81);assertFalse(home(81))
        events.observe(pkg,launcher,81);events.observe("com.android.chrome","ChromeActivity",81);assertFalse(home(81))
        events.observe(pkg,launcher,-1);assertFalse(home(-1))
        val folder=listOf("src/main/java/com/anapocket/auto","app/src/main/java/com/anapocket/auto").map{java.io.File(it)}.first{it.isDirectory}
        val svc=java.io.File(folder,"AutoAccessibilityService.kt").readText().substringAfter("override fun onAccessibilityEvent(")
        val stateGuard="if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {"
        assertEquals(2,svc.split(stateGuard).size)
        val state=svc.substringAfter(stateGuard).substringBefore("val source=currentRun")
        val rawHome=state.indexOf("nativeHomeEvents.observe(event.packageName?.toString().orEmpty(),component,event.windowId)")
        val typed=state.indexOf("ForegroundActivityEvent.fromWindowState(component,event.packageName?.toString().orEmpty(),")
        val stamp=state.indexOf("foregroundStamp=observed.stamp()")
        val published=state.indexOf("activityEvent=observed")
        assertTrue(rawHome in 0 until typed);assertTrue(typed in 0 until stamp);assertTrue(stamp in 0 until published)
        assertTrue(state.contains("event.windowId,event.eventTime,activityEventSequence::incrementAndGet"))
        assertTrue(java.io.File(folder,"NativeDailyLaunchRecovery.kt").readText().contains("svc.nativeHomeEvents.activityFor(root.windowId)"))

        var sequence=0L
        fun stateEvent(c:String,w:Int,at:Long):ForegroundActivityEvent? {
            // Same real split: raw window-state goes to the Home observer, then eligible Activity to the typed event.
            events.observe(pkg,c,w)
            return ForegroundActivityEvent.fromWindowState(c,pkg,w,at){++sequence}
        }
        assertNull(stateEvent(launcher,81,120L))
        assertTrue(home(81));assertFalse(home(82))
        val homeStamp=events.stampFor(81)
        assertNull(stateEvent("android.widget.FrameLayout",81,125L));assertEquals(0L,sequence)
        assertEquals(homeStamp,events.stampFor(81))
        val recentsClass="com.miui.home.recents.RecentsActivity"
        val recents=stateEvent(recentsClass,81,130L)!!
        assertEquals(1L,recents.sequence);assertEquals(Triple(recentsClass,pkg,81),recents.stamp())
        assertFalse(AdSdkWindows.contains(recents.component))
        assertFalse(home(81));assertFalse(home(82));assertTrue(events.systemContradiction(81))
    }
    @Test fun passiveEventQueueAndStaleActiveScanCannotCreateEffectsInLaterRun(){
        var run=Any();val captured=run;var live=true;val f=RoutineExitFence(preflightPending=true)
        val s=EventRiskScope(Any()){live&&run===captured&&f.eventSafetyOpen()}
        val effects=mutableListOf<String>();fun event(){s.dispatch{effects+="latch-notify-stop"}}
        assertFalse(s.current());event();f.retainedNativePreflight();event();f.nativeLaunchSent();event();assertTrue(effects.isEmpty())
        f.deviceActionOrSequenceStarted();assertTrue(s.current());event();assertEquals(1,effects.size)
        run=Any();assertFalse(s.current());event();assertEquals(1,effects.size)
        live=false;assertFalse(s.current())
        val folder=listOf("src/main/java/com/anapocket/auto","app/src/main/java/com/anapocket/auto").map{java.io.File(it)}.first{it.isDirectory}
        val svc=java.io.File(folder,"AutoAccessibilityService.kt").readText()
        assertTrue(svc.contains("currentRun=ActiveRun(run,runDay,exitFence,admitsGeneralNativeResume=!mode.challengesOnly);stopRequested=false;stopReason=\"\";isRunning=true"))
        assertTrue(svc.contains("if(scanCurrent() &&"));assertTrue(svc.contains("if(scan.current())runCatching{AccountSafety.authorize"))
        val risk=java.io.File(folder,"AccountSafety.kt").readText()
        assertTrue(risk.contains("eventScope.dispatch(::recordRisk)"));assertTrue(risk.contains("stillCurrent=eventScope?.let{it::current}"))
    }
    @Test fun launcherPackageAloneIsNeverSufficient(){
        val pkg="com.miui.home";val act="com.miui.home.launcher.Launcher";val ws="com.miui.home:id/workspace"
        assertTrue(NativeDailyLaunch.launcherHome(pkg,pkg,act,setOf(ws)))
        for(id in listOf("recents_view","folder_content","all_apps"))
            assertFalse(NativeDailyLaunch.launcherHome(pkg,pkg,act,setOf(ws,"com.miui.home:id/"+id)))
        assertFalse(NativeDailyLaunch.launcherHome(pkg,pkg,act,emptySet()))
        assertFalse(NativeDailyLaunch.launcherHome(pkg,"other",act,setOf(ws)))
        assertFalse(NativeDailyLaunch.launcherHome(pkg,pkg,"com.miui.home.recents.RecentsActivity",setOf(ws)))
    }
    @Test fun staleOrInvalidSessionAndChangedAttemptNeverLaunch(){
        for(bad in listOf(null,stamp.copy(boot=-1),stamp.copy(boot=2),stamp.copy(appInstall=12),
                stamp.copy(anaInstall=23),stamp.copy(riskEpoch="new"),stamp.copy(lastStopped="original"),stamp.copy(lastStopped="another"))){
            val r=Runner(Store());r.currentStamp=bad;assertEquals(NativeDailyLaunch.Result.HOLD,r.run());assertEquals(0,r.store.launchCount)
        }
        val stale=Runner(Store());stale.now=ticket.removedAt+NativeDailyLaunch.WINDOW+1;assertEquals(NativeDailyLaunch.Result.HOLD,stale.run())
        val reversed=Runner(Store());reversed.now=ticket.removedAt-1;assertEquals(NativeDailyLaunch.Result.HOLD,reversed.run())
        val foreign=Runner(Store());foreign.currentScene=NativeDailyLaunch.Scene.OTHER;assertEquals(NativeDailyLaunch.Result.HOLD,foreign.run())
        val other=Runner(Store());other.currentKey="different-original";assertEquals(NativeDailyLaunch.Result.HOLD,other.run())
    }
}
