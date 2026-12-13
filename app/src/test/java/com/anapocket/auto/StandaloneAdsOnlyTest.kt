package com.anapocket.auto

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class StandaloneAdsOnlyTest {
    private val today="2026-12-11"
    private val run="AD00000000-0000-4000-8000-000000000001"

    @Test fun waitFromSettingsThenOnlyExactUnobstructedAnaRoleMaySend()=runBlocking {
        val leases=UiOwnership()
        val lease=leases.reserveIdleDailyAds(run)!!
        val ads=StandaloneAdsOnly(today,lease)
        val clean=StandaloneAdsOnly.Probe.Clean("home-window-37")
        var reads=0
        var input=0
        fun live()=ads.owns(today,run,leases.owner(),7)
        val fromSettings=StandaloneAdsOnly.awaitNative(::live,{
            if(++reads<4)StandaloneAdsOnly.Probe.WaitForAna else clean
        },{})
        assertEquals("home-window-37",fromSettings)
        assertEquals(5,reads)
        assertEquals(0,input) // The bounded wait has no path to a launch/Back/SDK/control.
        var visible:String?=fromSettings
        fun send()=ads.nativeEdge(fromSettings!!,::live,{visible}){edge->
            ExistingUiInput.send(edge){input++;true}
        }
        assertTrue(send())
        visible=null // current login, real resume, old SDK or obscured native DOM have no clean proof.
        assertFalse(send())
        visible="different-window"
        assertFalse(send())
        visible=fromSettings
        assertTrue(leases.release(lease))
        assertFalse(send())
        assertEquals(1,input)
    }


    @Test fun actualFocusedProbeNeverReadsOldWorkInSettingsOrAfterFocusRace()=runBlocking {
        var focus:Int?=null
        var reads=0
        var waits=0
        var retainsCurrent=false
        var swap=false
        val arbiter=UiOwnership()
        fun inspect()=StandaloneAdsOnly.inspectFocused({focus}){w->
            reads++
            if(swap)focus=99
            if(retainsCurrent)StandaloneAdsOnly.Probe.Blocked else StandaloneAdsOnly.Probe.Clean(w)
        }
        val frame=StandaloneAdsOnly.awaitNative({arbiter.owner()==null},::inspect,{
            assertNull(arbiter.owner())
            if(++waits==3){assertEquals(0,reads);focus=17}
        })
        assertEquals(17,frame)
        assertEquals(2,reads)
        assertNull(arbiter.owner())

        retainsCurrent=true
        assertNull(StandaloneAdsOnly.awaitNative({true},::inspect,{}))
        retainsCurrent=false
        swap=true
        assertNull(StandaloneAdsOnly.awaitNative({true},::inspect,{}))
    }

    @Test fun modalOnArrivalAndDayOrLeaseChangesNeverQualifyEvenWithOldCleanSample()=runBlocking {
        val leases=UiOwnership()
        val l=leases.reserveIdleDailyAds(run)!!
        val ads=StandaloneAdsOnly(today,l)
        var date=today
        fun live()=ads.owns(date,run,leases.owner(),8)
        var n=0
        assertNull(StandaloneAdsOnly.awaitNative(::live,{ if(++n==1)StandaloneAdsOnly.Probe.Clean("ANA") else StandaloneAdsOnly.Probe.Blocked },{}))
        assertEquals(2,n)
        assertNull(StandaloneAdsOnly.awaitNative(::live,{StandaloneAdsOnly.Probe.Clean("saved-native")},{date="2026-12-12"}))
        assertFalse(ads.nativeEdge("ANA",::live,{"ANA"}){fail("past-JST-day emit");true})
        date=today
        assertTrue(leases.release(l))
        val another=leases.reserveIdleDailyAds(run)!!
        assertNotEquals(l,another)
        assertFalse(ads.nativeEdge("ANA",::live,{"ANA"}){fail("retired lease emit");true})
    }

    @Test fun foregroundRequestCannotPreemptOtherOwnerAndNeverBorrowsRoutineLease(){
        val leases=UiOwnership()
        val checkin=leases.acquire("RAKUTEN","checkin",10,120,false)!!
        assertNull(leases.reserveIdleDailyAds(run))
        assertTrue(leases.valid(checkin,11))
        assertTrue(leases.release(checkin))
        assertNull(leases.reserveIdleDailyAds("RT00000000-0000-4000-8000-000000000001"))
        val ads=leases.reserveIdleDailyAds(run)!!
        assertNull(leases.reserveIdleDailyAds("AD00000000-0000-4000-8000-000000000002"))
        assertFalse(leases.release(checkin))
        assertTrue(leases.valid(ads,11))
    }

    @Test fun actualUnofficialWaitAndLateScheduledWinnerNeverConsumeOriginalReceipt()=runBlocking {
        val leases=UiOwnership()
        val priorDue="scheduled-1001-original-source-day"
        var due=priorDue
        var schedulerReceipt=0
        var physical=0
        fun normal() {
            assertNotNull(leases.acquire("ANA","RT00000000-0000-4000-8000-000000000010",10,1000,false))
            schedulerReceipt++
            due="handled-by-original"
        }
        val standby=StandaloneAdsOnly.awaitNative(
            {leases.owner()==null},{StandaloneAdsOnly.Probe.WaitForAna},
            {if(schedulerReceipt==0){assertNull(leases.owner());assertEquals(priorDue,due);normal()}}
        )
        assertNull(standby)
        assertEquals(1,schedulerReceipt)
        assertEquals("handled-by-original",due)
        val replaced=StandaloneAdsOnly.claim(today,"verified-ANA",{leases.owner()==it},{"verified-ANA"},
            {physical++;leases.reserveIdleDailyAds(run)},{leases.release(it)})
        assertNull(replaced)
        assertEquals(0,physical)
    }

    @Test fun duplicateNativeProbeNeverClaimsStaleWindowAndRealDueWinsBeforePublish(){
        val leases=UiOwnership()
        var frame:String?="nativeHome241"
        var due=false
        var dropped=0
        fun release(t:UiOwnership.Token){if(leases.release(t))dropped++}
        fun mayClaim(expected:UiOwnership.Token?)=!due&&leases.owner()==expected
        fun safe()=StandaloneAdsOnly.claim(today,"nativeHome241",::mayClaim,{frame},
            {leases.reserveIdleDailyAds(run)},::release)
        assertEquals("ANA",safe()!!.lease.app)
        assertTrue(leases.release(leases.owner()!!))
        val changed=StandaloneAdsOnly.claim(today,"nativeHome241",::mayClaim,{frame},
            {leases.reserveIdleDailyAds(run).also{frame="nativeHome242"}},::release)
        assertNull(changed);assertNull(leases.owner());assertEquals(1,dropped)
        frame="nativeHome241"
        val priority=StandaloneAdsOnly.claim(today,"nativeHome241",::mayClaim,{frame},
            {leases.reserveIdleDailyAds(run).also{due=true}},::release)
        assertNull(priority);assertNull(leases.owner());assertEquals(2,dropped)
    }

    @Test fun noCrossAppAltControlOrSecondTapAfterAnUncertainOwnedSemanticClose() {
        val one=StandaloneAdsOnly.CloseOnce()
        var owned=false
        var inputs=0
        fun edge(reply:Boolean)=one.send({owned}){entered->entered();inputs++;reply}
        assertFalse(edge(true));assertTrue(one.available());assertEquals(0,inputs)
        owned=true
        assertFalse(edge(false));assertFalse(one.available()) // unknown Android callback, not permission to retry.
        assertFalse(edge(true));assertEquals(1,inputs)
        owned=false
        assertFalse(edge(true));assertEquals(1,inputs)
    }

    @Test fun actualNativeSinkRejectsEarlierUnfinishedJournalAndKeepsOldDiagnosticUncredited() {
        val arbiter=UiOwnership()
        val l=arbiter.reserveIdleDailyAds(run)!!
        val ads=StandaloneAdsOnly(today,l)
        val previous=AdAttempt("ADolder",today,1,100L,dispatchPhase="ARMED",officialBefore=4,
            officialBinding="""{"scope":"old-original"}""")
        var rows=listOf(previous)
        var inputs=0
        fun input()=ads.nativeEdge("clear-native",{ads.owns(today,run,arbiter.owner(),7)},{
            "clear-native".takeIf{StandaloneAdsOnly.journalClear(today,rows)}
        }){edge->ExistingUiInput.send(edge){inputs++;true}}
        assertFalse(input())
        rows=listOf(previous.copy(dispatchPhase="DISPATCHED",state=AdState.AD_PLAYING))
        assertFalse(input())
        assertEquals(0,inputs)
        val diagnostic=previous.copy(finishedAt=220L,dispatchPhase="DISPATCHED",state=AdState.UNCONFIRMED)
        val originalBytes=diagnostic.toJson().toString()
        rows=listOf(diagnostic)
        assertTrue(input())
        assertEquals(originalBytes,rows.single().toJson().toString())
        assertFalse(rows.single().rewardConfirmed)
        val own=AdAttempt(run,today,2,300L,dispatchPhase="RESERVED",officialBefore=5,
            officialBinding="""{"scope":"own-exact"}""")
        val armed=own.copy(dispatchPhase="ARMED")
        assertTrue(StandaloneAdsOnly.journalClear(today,listOf(diagnostic,armed),own,StandaloneAdsOnly.OwnEdge.WATCH))
        assertFalse(StandaloneAdsOnly.journalClear(today,listOf(previous,armed),own,StandaloneAdsOnly.OwnEdge.WATCH))
        assertFalse(StandaloneAdsOnly.journalClear(today,listOf(armed.copy(index=3)),own,StandaloneAdsOnly.OwnEdge.WATCH))
        assertFalse(StandaloneAdsOnly.journalClear(today,listOf(armed),own,StandaloneAdsOnly.OwnEdge.CLOSE))
        assertTrue(StandaloneAdsOnly.journalClear(today,listOf(armed.copy(dispatchPhase="DISPATCHED")),own,StandaloneAdsOnly.OwnEdge.CLOSE))
    }

    @Test fun onlyFirstContiguousSdkAndSameUninterruptedWindowMayActuallyClose() {
        val home=ForegroundActivityEvent(VisibleDailyCounter.HOME,StartupPolicy.ANA,11,7,190)
        val edge=CurrentOfficialResume.WatchEdge.fromFocusedNative(11,11,home.component,home,true,200)!!
        val sdk=StalledAdRestart.WatchSdk(29,MBridgePlaybackPolicy.REWARDED_PLAYER,1,2)
        val qualified=ForegroundActivityEvent(sdk.activity,StartupPolicy.ANA,sdk.window,8,205)
        var actualInput=0
        val action=StandaloneAdsOnly.CloseOnce()
        fun send(provider:ForegroundActivityEvent,foreground:ForegroundActivityEvent,foreignSerial:Long)=
            action.send({foreignSerial==0L&&foreground==provider&&edge.ownsProvider(provider,sdk)}){entered->
                entered();actualInput++;true
            }
        val foreign=ForegroundActivityEvent("ForeignActivity","foreign.app",3,8,204)
        val later=qualified.copy(sequence=9,atUptime=210)
        assertFalse(send(later,later,0))
        assertFalse(send(qualified,foreign,1));assertFalse(send(qualified,qualified,1))
        assertFalse(send(qualified.copy(window=30),qualified.copy(window=30),0))
        assertEquals(0,actualInput)
        assertTrue(send(qualified,qualified,0));assertFalse(send(qualified,qualified,0))
        assertEquals(1,actualInput)
        val returned=home.copy(sequence=9,atUptime=230)
        assertTrue(edge.ownsNativeReturn(returned,qualified,11))
        assertFalse(edge.ownsNativeReturn(returned.copy(sequence=10),qualified,11))
    }

    @Test fun newWatchBeforeFiveMinuteGuardStillRefusedUnlessEntireWindowFits() {
        val d=java.time.LocalDate.parse(today)
        val deadline=FixedSweepPlan.at(d,30)
        val floor=FixedSweepPlan.at(d,20)
        val b=StandaloneAdsOnly.Budget(3,floor,100L,deadline,deadline)
        val lastBeforeOriginalFiveMinuteGuard=FixedSweepPlan.at(d,25)-1
        assertFalse(CheckinClock.registeredProtection(lastBeforeOriginalFiveMinuteGuard,deadline,0,true))
        assertFalse(b.fits(lastBeforeOriginalFiveMinuteGuard,100+lastBeforeOriginalFiveMinuteGuard-floor,StandaloneAdsOnly.WATCH_BUDGET_MS))
        assertTrue(b.fits(floor+130_000,130_100,StandaloneAdsOnly.ADMISSION_BUDGET_MS))
        val exact=deadline-StandaloneAdsOnly.WATCH_BUDGET_MS
        assertTrue(b.fits(exact,100+exact-floor,StandaloneAdsOnly.WATCH_BUDGET_MS))
        assertFalse(b.fits(exact+1,100+exact-floor+1,StandaloneAdsOnly.WATCH_BUDGET_MS))
        assertFalse(b.fits(floor+30_000,300_100,StandaloneAdsOnly.WATCH_BUDGET_MS))
        assertFalse(b.fits(deadline+1,1000,StandaloneAdsOnly.WATCH_BUDGET_MS))
    }

    @Test fun probeTelemetryUsesExistingFocusReadsAndOnlyClassifiesObservedFailures(){
        var now=1000L
        val trace=StandaloneAdsProbeDiagnostics(1000L){now}
        var checks=0
        var reads=0
        trace.beginSample()
        val absent=StandaloneAdsOnly.inspectFocused<StandaloneAdsOnly.Focused<CurrentOfficialResume.Neutral>>({
            checks++;trace.reject(StandaloneAdsProbeGate.OTHER_ROOT);null
        },{error("no focus to lose")}){
            reads++;error("must not inspect another app")
        }
        trace.sample(absent)
        assertEquals(1,checks)
        assertEquals(0,reads)

        now=1400L
        trace.beginSample()
        val lost=StandaloneAdsOnly.inspectFocused<StandaloneAdsOnly.Focused<CurrentOfficialResume.Neutral>>({
            ++checks
            if(checks==2){trace.sawFocus();42}else null
        },{trace.endEarly(StandaloneAdsProbeGate.FOCUS_CHANGED)}){
            reads++
            trace.reject(StandaloneAdsProbeGate.CACHED_EVENT_WRONG_WINDOW)
            trace.reject(StandaloneAdsProbeGate.NATIVE_SHAPE_UNRECOGNIZED)
            StandaloneAdsOnly.Probe.WaitForAna
        }
        trace.sample(lost)
        assertEquals(StandaloneAdsOnly.Probe.Blocked,lost)
        assertEquals(3,checks)
        assertEquals(1,reads)
        val line=trace.summary(StandaloneAdsProbeDiagnostics.End.OBSERVATION_ENDED)
        assertTrue(line.contains("first_focus_ms=400"))
        assertTrue(line.contains("last_focused_gate=CACHED_EVENT_WRONG_WINDOW"))
        assertTrue(line.contains("early_stop=FOCUS_CHANGED"))
        assertFalse(line.contains("NATIVE_SHAPE_UNRECOGNIZED"))
        assertFalse(line.contains("42"))
    }

    @Test fun probeTelemetryCountsRealStabilityWithoutLoggingSessionOrWindow()=runBlocking {
        var t=10L
        val observe=StandaloneAdsProbeDiagnostics(10L){t}
        fun shape(epoch:Long)=StandaloneAdsOnly.Focused(
            CurrentOfficialResume.Neutral("must-not-log", "2026-12-12",41L,42L,98765,"NATIVE_LIST"),
            "opaque-session-never-log",epoch)
        var i=0
        val unstable=StandaloneAdsOnly.awaitNative({true},{
            observe.beginSample();observe.sawFocus()
            StandaloneAdsOnly.Probe.Clean(shape((i++ % 2).toLong())).also{observe.sample(it)}
        },{t+=500L},{prior,next->observe.noteEpochChange(prior.session!=next.session||prior.foreignEpoch!=next.foreignEpoch)})
        assertNull(unstable)
        assertEquals(30,i)
        val wait=observe.summary(StandaloneAdsProbeDiagnostics.End.OBSERVATION_ENDED)
        assertTrue(wait.contains("samples=30 clean=30"))
        assertTrue(wait.contains("first_shape=LIST last_shape=LIST"))
        assertTrue(wait.contains("epoch_changed=true stable_native=false"))
        assertFalse(wait.contains("opaque-session"))
        assertFalse(wait.contains("must-not-log"))
        assertFalse(wait.contains("98765"))

        val stable=StandaloneAdsProbeDiagnostics(t){t}
        val accepted=StandaloneAdsOnly.awaitNative({true},{
            stable.beginSample();stable.sawFocus()
            StandaloneAdsOnly.Probe.Clean(shape(3L)).also{stable.sample(it)}
        },{t+=500L})!!
        var reserveCalls=0
        assertNull(StandaloneAdsOnly.claim("2026-12-12",accepted,{false},{error("no read after admission refused")},
            {reserveCalls++;null},{error("there is no lease")}))
        assertEquals(0,reserveCalls)
        val refused=stable.summary(StandaloneAdsProbeDiagnostics.End.CLAIM_REFUSED)
        assertTrue(refused.contains("phase=CLAIM_REFUSED"))
        assertTrue(refused.contains("samples=2 clean=2"))
        assertTrue(refused.contains("stable_native=true"))
    }

    @Test fun probeOnlyLabelsLivenessTerminalWhenTheExistingLoopActuallyStops()=runBlocking {
        val d=StandaloneAdsProbeDiagnostics(0L){0L}
        val frame=StandaloneAdsOnly.Focused(
            CurrentOfficialResume.Neutral("opaque", "2026-12-12",1L,1L,4,"NATIVE_HOME"),"private",1L)
        var samples=0
        var liveCalls=0
        var markedLive=0
        val resumedAfterTransient=StandaloneAdsOnly.awaitNative({++liveCalls!=3},{
            d.beginSample()
            val got=if(++samples<3)StandaloneAdsOnly.Probe.Clean(frame)
                else StandaloneAdsOnly.Probe.Blocked.also{d.endEarly(StandaloneAdsProbeGate.CURRENT_RESUME)}
            d.sample(got)
            got
        },{},onLivenessTerminated={markedLive++;d.endEarly(StandaloneAdsProbeGate.DEVICE_NOT_AWAKE)})
        assertNull(resumedAfterTransient)
        assertEquals(3,samples)
        assertEquals(4,liveCalls)
        assertEquals(0,markedLive)
        assertTrue(d.summary(StandaloneAdsProbeDiagnostics.End.OBSERVATION_ENDED).contains("early_stop=CURRENT_RESUME"))

        val stopped=StandaloneAdsProbeDiagnostics(0L){0L}
        val noPermission=StandaloneAdsOnly.awaitNative<StandaloneAdsOnly.Focused<CurrentOfficialResume.Neutral>>(
            {false},{error("a terminal permission failure cannot inspect")},{error("or wait")},
            onLivenessTerminated={stopped.endEarly(StandaloneAdsProbeGate.NO_IDLE_ADMISSION)})
        assertNull(noPermission)
        assertTrue(stopped.summary(StandaloneAdsProbeDiagnostics.End.OBSERVATION_ENDED).contains("early_stop=NO_IDLE_ADMISSION"))
    }

    @Test fun actualStandaloneGateNeverInvokesGenericStartupOrChangesOriginalScheduler() {
        val src=listOf(File("src/main/java/com/anapocket/auto"),File("app/src/main/java/com/anapocket/auto")).first{it.isDirectory}
        val main=File(src,"MainActivity.kt").readText().substringAfter("btn(R.id.btnRun).setOnClickListener{")
            .substringBefore("btn(R.id.btnChallenges)")
        assertTrue(main.contains("triggerStandaloneDailyAds(StandaloneAdsOnly.Request("))
        for(sink in listOf("saveSettings","triggerDailyAds(","startDailyRoutine(","selectMode"))
            assertFalse(sink,main.contains(sink))
        val service=File(src,"AutoAccessibilityService.kt").readText()
        val svc=service.substringAfter("private fun idleForStandaloneAds(").substringBefore("fun startDetailDiagnostic(")
        assertTrue(svc.contains("!Scheduler.dailyEntering&&!CheckinRuntime.protected(this)"))
        val wait=svc.indexOf("controller.awaitStandaloneRequest")
        val sync=svc.indexOf("synchronized(this@AutoAccessibilityService)",wait)
        val reserve=svc.indexOf("reserveIdleDailyAds(runId)",sync)
        val publish=svc.indexOf("currentRun=ActiveRun(runId,explicitManualLease=true)",reserve)
        val foreground=svc.indexOf("RunForegroundService.ensure(",publish)
        val ads=svc.indexOf("controller.runStandalone(only,request,frame)",foreground)
        assertTrue(wait>=0&&wait<sync&&sync<reserve&&reserve<publish&&publish<foreground&&foreground<ads)
        assertTrue(svc.indexOf("isRunning=true")>reserve)
        assertTrue(svc.indexOf("standaloneBudget(admittedDay)") in 0 until wait)
        assertTrue(svc.indexOf("CheckinRuntime.ownership.release(only.lease)")>ads)
        assertFalse(svc.contains("DailyAdStore.saveResult"))
        assertTrue(svc.substringAfter("finally {").contains("CheckinRuntime.ownership.release(only.lease)"))
        for(sink in listOf("TaskExit.finish(","DeviceReady.ensure(","StartupFlow(","startDailyRoutine(",
            "clearPendingTrigger","handledDue","RunStore.setLastRunAt","resumePending"))
            assertFalse(sink,svc.contains(sink))
        val schedule=File(src,"Scheduler.kt").readText().substringAfter("private fun dispatchDailyOwned(")
        assertTrue(schedule.indexOf("synchronized(svc)") in 0 until schedule.indexOf("svc.startDailyRoutine(reason,runDay=date)"))
        val ad=File(src,"DailyAdTask.kt").readText()
        val entry=ad.substringAfter("internal suspend fun awaitStandaloneRequest").substringBefore("private suspend fun stableCounter")
        val passive=entry.substringBefore("private suspend fun confirmStandaloneNative")
        for(sink in listOf("permitIndependent","clickExactSemanticOwned","launchApp(","AdTaskReturn","StartupFlow(","ui.back("))
            assertFalse(sink,passive.contains(sink))
        assertTrue(passive.contains("inspectFocused"))
        assertFalse(entry.contains("CurrentResumeUiConflict.permitIndependent"))
        assertTrue(entry.contains("standaloneRequestCandidate(only.day)==expected"))
        assertTrue(ad.contains("reviewedKeys(svc,date,readOnly=only!=null)"))
        assertTrue(entry.indexOf("standalone?.let{return navigateStandalone(it)}") in 0 until entry.indexOf("StartupFlow("))
        val only=entry.substringAfter("private suspend fun navigateStandalone").substringBefore("private suspend fun navigate(")
        assertTrue(only.contains("NativeEarnNavigation.read"))
        assertTrue(only.contains("only.nativeEdge"))
        assertTrue(only.contains("ui.clickExactSemanticOwned(node,only.lease)"))
        assertTrue(only.contains("nativeCounter(only.lease,only.day)"))
        for(sink in listOf("launchApp(","AdTaskReturn","StartupFlow(","ui.back(","TaskExit.","runRail("))
            assertFalse(sink,only.contains(sink))
        assertTrue(ad.contains("if(only==null)reviewBlankStall"))
        assertTrue(ad.contains("if(only==null && advancedCounter==null && unresolved.isNotEmpty())"))
        assertTrue(ad.contains("only==null&&ChallengeStore.pendingRows"))
        assertTrue(ad.contains("if(standalone==null)closeDriver.restoreAdAfterStore()"))
        assertTrue(ad.contains("OfficialAdStore.attemptsInLedger(svc,day,readOnly=true)"))
        assertTrue(ad.contains("standaloneWatch?.ownsProvider(e,sdk)==true"))
        assertTrue(ad.contains("standaloneWatch?.ownsNativeReturn(homeReturn,departure,"))
        assertTrue(service.contains("anaForeignWindowSequence.incrementAndGet()"))
        assertTrue(ad.contains("only?.let{standaloneArmedPage(it,attempt)?.window==watch.window}!=false"))
        assertTrue(ad.contains("if(standalone!=null)return standaloneResult"))
        assertTrue(ad.contains("compareStandaloneAdsDay"))
        val ordinaryGuard=File(src,"CheckinRuntime.kt").readText()
        assertTrue(ordinaryGuard.contains("AutoAccessibilityService.isRunning||anaPriorityWindow()"))
        assertTrue(ordinaryGuard.contains("CheckinClock.registeredProtection(System.currentTimeMillis(),registeredDue,handledDue,anaEnabled)"))
        val frame=ad.substringAfter("override suspend fun frame(): AdFrame").substringBefore("override suspend fun extendedObservationSource")
        assertTrue(frame.indexOf("if(standalone!=null)") in 0 until frame.indexOf("closeDriver.observeProtectedClose"))
        assertTrue(frame.indexOf("closeDriver.observeProtectedClose") in 0 until frame.indexOf("identifyClose("))
        val close=ad.substringAfter("override suspend fun close(): Boolean").substringBefore("override suspend fun receiptObserved(")
        assertTrue(close.indexOf("standaloneClose.send") in 0 until close.indexOf("dispatchUnityRightStoreAction"))
        assertTrue(close.contains("sendProtectedAdAction(n,ui,token,::closeLive)"))
    }
}
