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
        fun edge(reply:Boolean)=one.send({owned}){inputs++;reply}
        assertFalse(edge(true));assertTrue(one.available());assertEquals(0,inputs)
        owned=true
        assertFalse(edge(false));assertFalse(one.available()) // unknown Android callback, not permission to retry.
        assertFalse(edge(true));assertEquals(1,inputs)
        owned=false
        assertFalse(edge(true));assertEquals(1,inputs)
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
        assertTrue(entry.indexOf("standaloneLive(only)") in 0 until entry.indexOf("CurrentResumeUiConflict.permitIndependent"))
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
        assertTrue(ad.contains("only?.let{standaloneMayStartView(it)&&standaloneNative(it)?.window==watch.window}!=false"))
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
