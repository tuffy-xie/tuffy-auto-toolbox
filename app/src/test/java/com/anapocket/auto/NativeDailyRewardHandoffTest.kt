package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class NativeDailyRewardHandoffTest {
    private val day="2026-12-09";private val run="RT-mine"
    private val a=AdAttempt("AD-one",day,1,100_000L,AdState.UNCONFIRMED,finishedAt=195_000L,
        failureReason=AdSignals.NATIVE_LOADING_TIMEOUT,officialBefore=0,dispatchPhase="DISPATCHED")
    private fun proof()=StalledAdRestartPolicy.NativeLoadingProof(run,StalledAdRestart.dailyKey(day,a),NativeLoadingObservation(45080,100_000))
    private fun judge(row:AdAttempt=a,controller:String=run,wall:Long=222_000,elapsed:Long=127_000,ready:Boolean=true,
                      already:Boolean=false,scene:()->NativeDailyRewardHandoff.Scene={NativeDailyRewardHandoff.Scene(true,45080)})=
        NativeDailyRewardHandoff.decide(proof(),controller,day,row,{already},{ready},scene,{wall},{elapsed})
    private class P(val ad:RoutineStepResult,var outcome:()->RoutineStepResult?):RoutinePort{
        val calls=mutableListOf<String>();val marks=mutableListOf<String>();var stop=false;var day=true
        var endAds:()->Unit={}
        override fun stopped()=stop
        override fun sameDate()=day
        override suspend fun progress(stage:String,result:RoutineStepResult){marks+=stage+":"+result.state}
        override suspend fun startup()=RoutineStepResult("DONE","stub")
        override suspend fun challenges()=RoutineStepResult("DONE","stub")
        override suspend fun ads():RoutineStepResult{calls+="ADS";endAds();return ad}
        override fun nativeDailyRewardDeferral():RoutineStepResult?{calls+="GATE";return outcome()}
        override suspend fun rewards(blockedBefore:Boolean):RoutineStepResult{
            calls+="REWARD_UI";return RoutineStepResult("DONE","claimed")
        }
    }
    private fun blocked()=RoutineStepResult("BLOCKED","original_unknown",false)
    @Test fun exactCurrentTimeoutSkipsAllRewardUiAndRunningUntilCoordinatorRegainsControl()=runBlocking{
        val p=P(blocked()){judge()}
        val o=RoutineSequence(p).run()
        assertEquals(listOf("ADS","GATE"),p.calls);assertEquals("BLOCKED",o.state)
        assertEquals("DEFERRED",o.steps["REWARDS"]?.state);assertEquals(NativeDailyRewardHandoff.EXACT,o.steps["REWARDS"]?.detail)
        assertEquals(listOf("REWARDS:DEFERRED"),p.marks.filter{it.startsWith("REWARDS:")})
        // A later legitimate pass with no ephemeral handoff can reach the independent reward step normally.
        p.outcome={null};p.calls.clear();val later=RoutineSequence(p).run()
        assertEquals(listOf("ADS","GATE","REWARD_UI"),p.calls);assertEquals("DONE",later.steps["REWARDS"]?.state)
    }
    @Test fun elapsedOrDifferentLiveLoaderIsNotOriginalAuthorityAndNormalNativeSurfaceDoesNotStayDeferred(){
        assertEquals(NativeDailyRewardHandoff.UNSAFE,judge(elapsed=160_001)?.detail)
        assertEquals(NativeDailyRewardHandoff.UNSAFE,judge(wall=255_001)?.detail)
        assertEquals(NativeDailyRewardHandoff.UNSAFE,judge(scene={NativeDailyRewardHandoff.Scene(true,45081)})?.detail)
        assertNull(judge(wall=255_001,elapsed=160_001,scene={NativeDailyRewardHandoff.Scene(true,null,45149)}))
        for(other in listOf(a.copy(index=2),a.copy(runId="AD-other"),a.copy(startedAt=100_001),
                            a.copy(date="2026-12-10")))assertNull(judge(row=other,scene={error("foreign record")}))
        assertNull(judge(controller="RT-other",scene={error("foreign run")}))
        assertNull(judge(already=true,scene={NativeDailyRewardHandoff.Scene(true,null,45149)}))
    }
    @Test fun missingOwnershipLockOrExternalFrontNeverEntersRewardsOrClaimsOriginalWindow()=runBlocking{
        for(decide in listOf<()->RoutineStepResult?>(
            {judge(ready=false,scene={error("do not inspect a locked or revoked surface")})},
            {judge(scene={NativeDailyRewardHandoff.Scene(false,null)})})){
            val p=P(blocked(),decide);val out=RoutineSequence(p).run()
            assertEquals(NativeDailyRewardHandoff.UNSAFE,out.steps["REWARDS"]?.detail)
            assertFalse("REWARD_UI" in p.calls)
        }
        val stop=P(blocked()){error("stop before probing")};stop.endAds={stop.stop=true}
        assertEquals("STOPPED",RoutineSequence(stop).run().state);assertFalse("GATE" in stop.calls)
        val roll=P(blocked()){error("rollover before probing")};roll.endAds={roll.day=false}
        assertEquals("BLOCKED",RoutineSequence(roll).run().state);assertFalse("GATE" in roll.calls)
    }
    @Test fun onlyPositiveNormalFocusedNativeHomeCanYieldBackToRewardAdmission()=runBlocking{
        val home=VisibleDailyCounter.HOME
        val navigation=RiskFrame(StartupPolicy.ANA,false,listOf("\u30db\u30fc\u30e0","\u305f\u3081\u308b"),emptySet())
        val clear=NativeDailyRewardHandoff.landing(home,true,navigation).copy(observedWindow=45149)
        val origNoClose=NativeDailyRewardHandoff.landing("androidx.activity.ComponentDialog",true,navigation)
        val partial=NativeDailyRewardHandoff.landing(home,false,navigation)
        val hints=navigation.copy(ids=setOf(StartupPolicy.ANA+":id/loadingImage"))
        val tests=listOf(origNoClose,partial,clear.copy(observedWindow=45080),NativeDailyRewardHandoff.landing(home,true,hints),
            NativeDailyRewardHandoff.landing(home,true,navigation.copy(labels=emptyList())),
            NativeDailyRewardHandoff.landing(home,true,navigation.copy(editable=true)))
        for(uncertain in tests){
            val p=P(blocked()){judge(scene={uncertain})};val o=RoutineSequence(p).run()
            assertEquals(NativeDailyRewardHandoff.UNSAFE,o.steps["REWARDS"]?.detail);assertFalse("REWARD_UI" in p.calls)
        }
        val p=P(blocked()){judge(scene={clear})};RoutineSequence(p).run();assertTrue("REWARD_UI" in p.calls)
    }
    @Test fun appOwnedEmbeddedWebViewAboveNormalHomeTabsCannotGrantRewardNavigation()=runBlocking{
        val labels=listOf("\u30db\u30fc\u30e0","\u305f\u3081\u308b")
        val frame=RiskFrame(StartupPolicy.ANA,false,labels,emptySet())
        fun scene(classes:List<String?>)=NativeDailyRewardHandoff.landing(VisibleDailyCounter.HOME,
            classes.all{NativeDailyRewardHandoff.nativeViewClass(it)},frame).copy(observedWindow=45149)
        val native=listOf("android.widget.FrameLayout","android.widget.TextView","android.view.View")
        for(embedded in listOf("android.webkit.WebView","com.ana.EmbeddedWebView",null)){
            val p=P(blocked()){judge(scene={scene(native+listOf(embedded))})};val o=RoutineSequence(p).run()
            assertEquals(NativeDailyRewardHandoff.UNSAFE,o.steps["REWARDS"]?.detail);assertFalse("REWARD_UI" in p.calls)
        }
        val p=P(blocked()){judge(scene={scene(native)})};RoutineSequence(p).run();assertTrue("REWARD_UI" in p.calls)
    }
    @Test fun ordinaryReadFailuresDeferWithoutLosingOriginalCoordinatorOrSwallowingCancellation(){
        for(fault in listOf<Exception>(java.io.IOException("unavailable"),SecurityException("revoked"),IllegalStateException("disconnected")))
            assertEquals(NativeDailyRewardHandoff.UNSAFE,NativeDailyRewardHandoff.probe{throw fault}?.detail)
        assertTrue(runCatching{NativeDailyRewardHandoff.probe{throw kotlinx.coroutines.CancellationException("stop")}}.exceptionOrNull() is kotlinx.coroutines.CancellationException)
    }
    @Test fun completedAdsAndHistoricalUnknownRetainOrdinaryRewardsWithoutGrantingAds()=runBlocking{
        val done=P(RoutineStepResult("LIMIT_REACHED","25/25")){error("completed ad has no handoff")}
        assertEquals("DONE",RoutineSequence(done).run().state);assertEquals(listOf("ADS","REWARD_UI"),done.calls)
        val old=P(blocked()){null};assertEquals("BLOCKED",RoutineSequence(old).run().state)
        assertEquals(listOf("ADS","GATE","REWARD_UI"),old.calls)
    }
    @Test fun freshNativeResumeAfterAdsBlockDefersWithoutEnteringRewardUiOrRecordingRunning()=runBlocking{
        val host=VisibleDailyCounter.HOME
        fun scene(window:Int=12,pkg:String=StartupPolicy.ANA,focused:Boolean=true,activity:String=host,
                  labels:List<String> = listOf(ReserveHandover.RESUME_MESSAGE))=
            NativeDailyRewardHandoff.resumeScene(window,pkg,activity,focused,labels)
        val cause=NativeDailyRewardHandoff.ADS_RESUME_UNCONFIRMED
        val historical=scene()
        val replacement=scene(window=13,activity="android.app.AlertDialog")
        assertNotEquals(historical,replacement)
        for(fresh in listOf(historical,replacement)){
            val p=P(RoutineStepResult("BLOCKED",cause,false)){
                NativeDailyRewardHandoff.decideResume(cause){fresh}
            }
            val held=RoutineSequence(p).run()
            assertEquals("BLOCKED",held.state);assertEquals(cause,held.detail)
            assertEquals(listOf("ADS","GATE"),p.calls)
            assertEquals(listOf("REWARDS:DEFERRED"),p.marks.filter{it.startsWith("REWARDS:")})
            assertEquals(NativeDailyRewardHandoff.NATIVE_RESUME_STILL_PRESENT,held.steps["REWARDS"]?.detail)
        }
        // A neutral later scene goes through the original independent reward decision, not a permanent sticky hold.
        assertNull(scene(labels=emptyList()));assertNull(scene(pkg="foreign"));assertNull(scene(focused=false))
        assertNull(scene(activity="org.example.Ad"));assertNull(scene(labels=listOf(ReserveHandover.RESUME_MESSAGE,ReserveHandover.RESUME_MESSAGE)))
        assertNull(NativeDailyRewardHandoff.decideResume(cause){null})
        assertNull(NativeDailyRewardHandoff.decideResume("ordinary_settled_stop"){error("do not read a foreign ADS cause")})
        val p=P(RoutineStepResult("BLOCKED",cause,false)){
            NativeDailyRewardHandoff.decideResume(cause){scene(labels=emptyList())}
        }
        val clear=RoutineSequence(p).run()
        assertEquals(listOf("ADS","GATE","REWARD_UI"),p.calls)
        assertEquals(listOf("REWARDS:RUNNING","REWARDS:DONE"),p.marks.filter{it.startsWith("REWARDS:")})
        assertEquals("BLOCKED",clear.state);assertEquals(cause,clear.detail)
    }
    @Test fun ordinaryListStopPreservesReasonWithoutResumeOrAnyLaterStage()=runBlocking{
        val stop=OrdinaryCardOpen.listStop()
        val calls=mutableListOf<String>()
        val port=object:RoutinePort{
            override fun stopped()=false
            override fun sameDate()=true
            override suspend fun progress(stage:String,result:RoutineStepResult){}
            override suspend fun startup()=RoutineStepResult("DONE","")
            override suspend fun challenges():RoutineStepResult{calls+="CHALLENGES";return stop}
            override suspend fun limited(travel:RoutineStepResult?):RoutineStepResult?{calls+="LIMITED";return null}
            override suspend fun ads():RoutineStepResult{calls+="ADS";error("unexpected ADS")}
            override suspend fun rewards(blockedBefore:Boolean):RoutineStepResult{calls+="REWARDS";error("unexpected REWARDS")}
        }
        val outcome=RoutineSequence(port).run()
        assertEquals(listOf("CHALLENGES"),calls)
        assertEquals(listOf("STARTUP","CHALLENGES"),outcome.steps.keys.toList())
        assertEquals("BLOCKED",outcome.state)
        assertEquals("today_card_not_sent_list_unverified",outcome.detail)
        assertEquals(outcome.detail,stop.blockedReason)
        assertEquals(stop,outcome.steps["CHALLENGES"])
        assertTrue(OrdinaryCardOpen.stoppedAtList(outcome.steps["CHALLENGES"]))
        assertFalse(NativeResumeEpisode.held(outcome))
    }
    @Test fun productionAggregateStopDefersRewardsAndNeverRestoresOldNativeProofFromDisk()=runBlocking{
        val d=listOf("src/main/java/com/anapocket/auto","app/src/main/java/com/anapocket/auto").map{File(it)}.first{it.isDirectory}
        val s=File(d,"DailyRoutine.kt").readText()
        val ads=s.substringAfter("override suspend fun ads(").substringBefore("override suspend fun afterAds(")
        assertTrue(ads.contains("runDailyAggregate(child,date)"))
        assertTrue(ads.contains("aggregateBlockedThisRound=true"))
        val gate=s.substringAfter("override fun nativeDailyRewardDeferral(").substringBefore("override suspend fun rewards(")
        val aggregate=gate.indexOf("if(aggregateBlockedThisRound)return RoutineStepResult(")
        val older=gate.indexOf("NativeDailyRewardHandoff.decideResume")
        assertTrue(aggregate in 0 until older)
        assertTrue(gate.contains("val proof=nativeLoadingProof?:return null"))
        assertTrue(gate.contains("NativeDailyRewardHandoff.observe(svc,run,date,proof)"))
        val rewards=s.substringAfter("override suspend fun rewards(").substringBefore("val result:RoutineOutcome")
        assertTrue(rewards.indexOf("if(currentAggregatePending())return") in 0 until rewards.indexOf("RewardClaimTask(svc)"))
        val start=s.indexOf("while(legacyApproval==null")
        assertTrue("missing restart loop",start>=0)
        val end=s.indexOf("restarts++",start)
        assertTrue("missing restart increment",end>start)
        // Compare the entire first executable guard, not a substring in a comment or a later branch.
        val loop=s.substring(start,end).lineSequence().map{it.substringBefore("//").trim()}
            .filter{it.isNotEmpty()}.joinToString("")
        val body=loop.indexOf('{')
        assertTrue("missing restart loop body",body>0)
        val guard="if(OrdinaryCardOpen.stoppedAtList(outcome.steps[\"CHALLENGES\"])||"+
            "OrdinaryCardOpen.isolated(outcome.steps[\"CHALLENGES\"])||"+
            "aggregateBlockedThisRound||currentAggregatePending()||SharedChallengeContinuation.held(outcome)||"+
            "NativeResumeEpisode.held(outcome)||DailyNativePosition.waiting(outcome)||"+
            "RewardClaimPolicy.waiting(outcome)||RewardClaimPolicy.nativeRetained(svc,date)||"+
            "LimitedVideoHold.byRun(svc,date,run))break"
        val recovery="if(!StalledAdRestart.recoverBlankDaily(svc,date,run,nativeLoadingProof,copyVeto)){"
        val call=loop.indexOf(recovery)
        assertTrue("missing in-loop recovery",call>=0)
        assertEquals("earlier unguarded recovery",call+"if(!".length,loop.indexOf("StalledAdRestart.recoverBlankDaily("))
        assertTrue("all stop conditions must break before recovery",loop.substring(body+1,call).startsWith(guard+"val stage="))
        val oldHelper=File(d,"NativeDailyRewardHandoff.kt").readText()
        assertTrue(oldHelper.contains("AutoAccessibilityService.activeRoutineDay()==date&&TokyoDate.of()==date"))
        assertTrue(oldHelper.contains("!nativeViewClass(n.className)"))
        for(effect in listOf("ui.back(","ui.tap(","ui.click(","launchApp(","requestStop(","scheduleRoutineRetry(",".observe(svc,date,",".commit(","AccountSafety.authorize(","performGlobalAction("))
            assertFalse(effect,oldHelper.contains(effect))

        val blocked=RoutineStepResult("BLOCKED",DailyAggregatePass.TWO_COMPLETED_NO_RISE,false)
        val deferred=RoutineStepResult("DEFERRED","daily_aggregate_stopped_until_scheduled_retry")
        var rewardInputs=0
        val port=object:RoutinePort{
            override fun stopped()=false
            override fun sameDate()=true
            override suspend fun progress(stage:String,result:RoutineStepResult){}
            override suspend fun startup()=RoutineStepResult("DONE","")
            override suspend fun challenges()=RoutineStepResult("DONE","")
            override suspend fun ads()=blocked
            override fun nativeDailyRewardDeferral()=deferred
            override suspend fun rewards(blockedBefore:Boolean):RoutineStepResult{
                rewardInputs++
                error("aggregate stop cannot authorize a competing reward input")
            }
        }
        val result=RoutineSequence(port).run()
        assertEquals("BLOCKED",result.state)
        assertEquals(blocked,result.steps["ADS"])
        assertEquals(deferred,result.steps["REWARDS"])
        assertEquals(0,rewardInputs)
    }
}
