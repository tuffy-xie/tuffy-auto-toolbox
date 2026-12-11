package com.anapocket.auto

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DailyAggregatePassTest {
    private class NativeLoop(private val initial:Int?,private val results:List<Pair<Boolean,Int?>>,
        private val returning:Boolean=true,private val capVerified:Boolean=true,private val accepted:Boolean=true):DailyAggregatePass.Port {
        var started=0
        var closed=0
        var waits=mutableListOf<Long>()
        var commits=mutableListOf<Int>()
        var safeReturns=0
        override fun live()=true
        override suspend fun starting()=initial
        override suspend fun watch(before:Int):DailyAggregatePass.Return {
            val defined=results[started++].first
            val playback=DailyAggregatePass.Playback()
            playback.observe(DailyAggregatePass.Renderer(3,false),0L)
            if(defined)playback.observe(DailyAggregatePass.Renderer(1,false),2_000L)
            var now=0L
            var read=0
            val receipt=AdInteraction(object:AdInteractionPort {
                override fun now()=now
                override fun stopped()=false
                override suspend fun pause(ms:Long){now+=ms}
                override suspend fun state(state:AdState)=Unit
                override suspend fun dismissReceipt()=Unit
                override suspend fun close()=true.also{closed++}
                override suspend fun frame():AdFrame {
                    read++
                    if(!returning&&now>4000L)return AdFrame(false,false,blocked=true)
                    if(read<=4)return AdFrame(true,false,closeAvailable=DailyAggregatePass.mayClose(accepted,true,read==4),adSurface=true)
                    return AdFrame(true,true,if(now<6000L)before else (results[started-1].second?:before))
                }
            }).awaitReceipt(before)
            return DailyAggregatePass.Return(true,returning&&receipt.reason!="accessibility_or_keyguard",
                accepted&&playback.observe(DailyAggregatePass.Renderer(null,true),3_100L))
        }
        override suspend fun counter(before:Int,graceMs:Long):Int? {
            waits.add(graceMs)
            return results[started-1].second
        }
        override fun settled(value:Int)=true.also{commits.add(value)}
        override fun safelyReturned()=true.also{safeReturns++}
        override suspend fun cap()=capVerified
    }

    @Test fun actualSharedProductionEntryUsesAggregateAndNativeProofBeforeCapOrWatch(){
        val roots=listOf(File("src/main/java/com/anapocket/auto"),File("app/src/main/java/com/anapocket/auto"))
        val root=roots.first{it.isDirectory}
        val runtime=File(root,"DailyAdTask.kt").readText()
        val wired=runtime.substringAfter("internal suspend fun runDailyAggregate")
            .substringBefore("suspend fun run(runId: String")
        assertTrue(File(root,"DailyRoutine.kt").readText().contains(".runDailyAggregate(child,date)"))
        assertTrue(runtime.contains("return runDailyAggregate(runId,only.day,request.maxAttempts)"))
        assertTrue(wired.contains("refreshOfficialEntry(runId,date){roundLive()&&DailyAggregatePass.pending(svc,date)==null}"))
        assertTrue(wired.contains("clickExactSemanticOwnedAtBoundary"))
        assertTrue(wired.contains("dailyRendererSample(window,observed.activity)"))
        assertTrue(wired.contains("watchSdk(svc)"))
        assertTrue(wired.contains("ownsNativeReturn"))
        assertFalse(wired.contains("OfficialAdStore.reserve"))
        assertFalse(wired.contains("commitReceipt"))
    }

    @Test fun exactNativeCapUsesZeroWatchAndUnprovedCountIsNotComplete()=runBlocking{
        val full=NativeLoop(25,emptyList())
        assertTrue(DailyAggregatePass.run(full,25).done)
        assertEquals(0,full.started)
        val old=NativeLoop(25,emptyList(),capVerified=false)
        assertFalse(DailyAggregatePass.run(old,25).done)
        assertEquals(0,old.started)
    }

    @Test fun twoCompletedFlatStopWithGraceAndNoPretendIndividualCredit()=runBlocking{
        val loop=NativeLoop(12,listOf(true to 12,true to 12))
        val result=DailyAggregatePass.run(loop,25)
        assertEquals(DailyAggregatePass.TWO_COMPLETED_NO_RISE,result.reason)
        assertEquals(2,loop.started)
        assertEquals(listOf(15_000L,15_000L),loop.waits)
        assertEquals(listOf(12,12),loop.commits)
    }

    @Test fun delayedOfficialRiseResetsStreakAndUnknownDoesNotSettle()=runBlocking{
        val loop=NativeLoop(23,listOf(true to 23,true to 24,true to 24,true to 25))
        assertTrue(DailyAggregatePass.run(loop,25).done)
        assertEquals(listOf(23,24,24,25),loop.commits)
        val uncertain=NativeLoop(10,listOf(false to 10),returning=false)
        assertEquals("daily_watch_outcome_unverified",DailyAggregatePass.run(uncertain,25).reason)
        assertTrue(uncertain.commits.isEmpty())
        assertEquals(1,uncertain.started)
    }

    @Test fun onlyExactCurrentEffectCanBeSettled(){
        val edge=DailyAggregatePass.Edge("2026-12-11","native run",19,"same nonce")
        val raw=DailyAggregatePass.edgeState(null,edge)!!
        assertNull(DailyAggregatePass.edgeState(raw,edge.copy(nonce="other")))
        assertNull(DailyAggregatePass.settleState(raw,edge.copy(nonce="other"),20,false))
        assertNull(DailyAggregatePass.settleState(raw,edge,18,false))
        assertEquals("RETURNED",DailyAggregatePass.settleState(raw,edge,19,false)?.getString("phase"))
        assertEquals("NO_INPUT",DailyAggregatePass.settleState(raw,edge,null,true)?.getString("phase"))
    }

    @Test fun terminalRequiresRealCountdownAndNormalProviderRepaintKeepsIdentity(){
        val a=DailyAggregatePass.Playback()
        assertFalse(a.observe(DailyAggregatePass.Renderer(null,true),5_000L))
        assertFalse(a.observe(DailyAggregatePass.Renderer(3,false),6_000L))
        assertFalse(a.observe(DailyAggregatePass.Renderer(1,false),8_000L))
        assertFalse(a.observe(DailyAggregatePass.Renderer(null,true),8_500L))
        assertTrue(a.observe(DailyAggregatePass.Renderer(null,true),9_100L))
        val bad=DailyAggregatePass.Playback()
        bad.observe(DailyAggregatePass.Renderer(3,false),0L)
        bad.observe(DailyAggregatePass.Renderer(1,false),2_000L)
        bad.observe(DailyAggregatePass.Renderer(null,false,contaminated=true),2_500L)
        assertFalse(bad.observe(DailyAggregatePass.Renderer(null,true),3_200L))
        val sdk=StalledAdRestart.WatchSdk(4,"trusted.Player",7L,8L)
        assertTrue(DailyAggregatePass.sameProvider(sdk,sdk.copy(generation=99L)))
        assertFalse(DailyAggregatePass.sameProvider(sdk,sdk.copy(window=9)))
        assertFalse(DailyAggregatePass.sameProvider(sdk,sdk.copy(safety=0L)))
    }

    @Test fun normallyReturnedButUnknownPlaybackReleasesOnlyPhysicalHold()=runBlocking{
        val loop=NativeLoop(12,listOf(false to 12))
        val result=DailyAggregatePass.run(loop,25)
        assertEquals("daily_renderer_completion_unverified",result.reason)
        assertEquals(1,loop.safeReturns)
        assertEquals(listOf(4_000L),loop.waits)
        assertTrue(loop.commits.isEmpty())
    }

    @Test fun terminalFollowedByPlayerRestartIsNoLongerCertified(){
        val proof=DailyAggregatePass.Playback()
        assertFalse(proof.observe(DailyAggregatePass.Renderer(3,false),0))
        assertFalse(proof.observe(DailyAggregatePass.Renderer(1,false),2_000))
        assertTrue(proof.observe(DailyAggregatePass.Renderer(null,true),3_200))
        assertFalse(proof.observe(DailyAggregatePass.Renderer(12,false),3_800))
        assertFalse(proof.observe(DailyAggregatePass.Renderer(null,true),4_900))
        proof.invalidate()
        assertFalse(proof.observe(DailyAggregatePass.Renderer(null,true),16_000))
    }

    @Test fun physicallyInvokedButRejectedIsObserveOnlyAndNeverAFlatView()=runBlocking{
        val returned=NativeLoop(12,listOf(true to 12),accepted=false)
        assertEquals("daily_renderer_completion_unverified",DailyAggregatePass.run(returned,25).reason)
        assertEquals(1,returned.started)
        assertEquals(0,returned.closed)
        assertEquals(1,returned.safeReturns)
        assertTrue(returned.commits.isEmpty())
        val unknown=NativeLoop(12,listOf(true to 12),accepted=false,returning=false)
        assertEquals("daily_watch_outcome_unverified",DailyAggregatePass.run(unknown,25).reason)
        assertEquals(1,unknown.started)
        assertEquals(0,unknown.closed)
        assertEquals(0,unknown.safeReturns)
    }
    @Test fun pendingNativePositionNeverCallsRealRefreshEvenIfPriorProofIsMissing()=runBlocking {
        var inputs=0
        assertNull(DailyAggregatePass.starting(true,{false},{inputs++;13}))
        assertEquals(25,DailyAggregatePass.starting(true,{true},{inputs++;13}))
        assertEquals(0,inputs)
        assertEquals(13,DailyAggregatePass.starting(false,{false},{inputs++;13}))
        assertEquals(1,inputs)
        assertEquals(DailyAggregatePass.Entry.ACTIVE_WATCH_NO_AD_AUTHORITY,DailyAggregatePass.entry(false,true,true))
        assertEquals(DailyAggregatePass.Entry.OBSERVE_NATIVE_FIRST,DailyAggregatePass.entry(true,false,true))
    }

    @Test fun alreadyObservedAdsEntersContinuationOnceAndDoesNotReenterAdLane()=runBlocking {
        val seen=mutableListOf<String>()
        val p=object:RoutinePort {
            override fun stopped()=false
            override fun sameDate()=true
            override suspend fun progress(stage:String,result:RoutineStepResult){}
            override suspend fun startup()=RoutineStepResult("PROVED","").also{seen.add("startup")}
            override suspend fun challenges()=RoutineStepResult("PROVED","").also{seen.add("challenges")}
            override suspend fun limited(travel:RoutineStepResult?)=RoutineStepResult("PROVED","").also{seen.add("limited")}
            override suspend fun ads():RoutineStepResult=error("aggregate already observed; competing legacy read or Watch")
            override suspend fun rewards(blockedBefore:Boolean)=RoutineStepResult("PROVED","").also{seen.add("rewards")}
        }
        val result=RoutineSequence(p).run(RoutineStepResult("LIMIT_REACHED","Official daily ads: 25/25"))
        assertEquals("DONE",result.state)
        assertEquals("LIMIT_REACHED",result.steps["ADS"]?.state)
        assertEquals(listOf("startup","challenges","limited","rewards"),seen)
    }

    @Test fun onlyTrustedSameDayOfficialMonotonicGainsResetRetryStall(){
        assertTrue(DailyAggregatePass.retryObservedGain(5,9))
        assertTrue(DailyAggregatePass.retryObservedGain(9,13))
        assertFalse(DailyAggregatePass.retryObservedGain(13,null))
        assertFalse(DailyAggregatePass.retryObservedGain(13,13))
        assertFalse(DailyAggregatePass.retryObservedGain(13,5))
        assertFalse(DailyAggregatePass.retryObservedGain(null,13))
    }
    @Test fun pendingRealCurrentAdvanceUsesNoTabOrWatchAndKeepsUnverifiedScopeUnsettled()=runBlocking{
        val d="2026-12-12";val edge=DailyAggregatePass.Edge(d,"AD-current",12,"nonce")
        var settled=0;var caps=0
        suspend fun run(sample:DailyAggregatePass.PureCounter?,owns:Boolean=true,capProved:Boolean=true,
            heldEdge:DailyAggregatePass.Edge=edge)=DailyAggregatePass.observePending(heldEdge,{sample},{owns},
            {settled++;true},{caps++;capProved})
        val stable=DailyAggregatePass.PureCounter(d,21,13,true)
        assertEquals(13,run(stable).count);assertEquals(1,settled);assertEquals(0,caps)
        assertNull(run(stable.copy(count=11)).count);assertNull(run(stable.copy(count=12)).count)
        assertNull(run(stable.copy(day="2026-12-11")).count);assertNull(run(stable.copy(sameDayAnchor=false)).count)
        assertNull(run(stable,owns=false).count);assertEquals(1,settled)
        val atCap=heldEdge(edge,24)
        assertTrue(run(stable.copy(count=25),heldEdge=atCap).done)
        assertEquals(1,caps);assertEquals(2,settled)
        assertFalse(run(stable.copy(count=25,sameDayAnchor=false),heldEdge=atCap).done)
        assertFalse(run(stable.copy(count=25),capProved=false,heldEdge=atCap).done)
        assertEquals(2,caps)
    }
    @Test fun pendingGraceIgnoresEarlyStableFlatAndOnlyUsesAnAnchoredLaterRise(){
        val d="2026-12-12";val edge=DailyAggregatePass.Edge(d,"AD-live",12,"exact")
        val baseline=DailyAdBaseline()
        val samples=listOf(0L to 12,750L to 12,1500L to 12,3000L to 12,9000L to 13,9750L to 13,10500L to 13,12000L to 13)
        val confirmed=samples.mapNotNull{(at,n)->baseline.observe(at,n,true)}
        assertEquals(listOf(12,13),confirmed.distinct())
        val measured=confirmed.filter{DailyAggregatePass.pendingRise(edge,it,anchored=true)}
        assertEquals(listOf(13),measured.distinct())
        assertFalse(DailyAggregatePass.pendingRise(edge,25,anchored=false))
    }

    @Test fun pendingAnchorRequiresImmediateActualSameOwnedNativeReturn(){
        val home=ForegroundActivityEvent(VisibleDailyCounter.HOME,StartupPolicy.ANA,11,7,190)
        val proof=CurrentOfficialResume.WatchEdge.fromFocusedNative(11,11,home.component,home,true,200)!!
        val provider=ForegroundActivityEvent(MBridgePlaybackPolicy.REWARDED_PLAYER,StartupPolicy.ANA,29,8,205)
        val returned=home.copy(sequence=9,atUptime=230)
        assertTrue(DailyAggregatePass.exactCausalReturn(proof,home,provider,returned,11))
        assertFalse(DailyAggregatePass.exactCausalReturn(proof,home,provider,returned.copy(sequence=10),11))
        assertFalse(DailyAggregatePass.exactCausalReturn(proof,home,provider,returned,12))
    }
    @Test fun fixedActionOnlyYieldsToActuallyValidCurrentAggregateEdge(){
        val day="2026-12-12"
        val edge=DailyAggregatePass.Edge(day,"AD00000000-0000-0000-0000-000000000001",12,"exact-current-edge")
        assertTrue(DailyAggregatePass.protectIssuedEdge(edge,day))
        assertFalse(DailyAggregatePass.protectIssuedEdge(edge,"2026-12-13"))
        assertFalse(DailyAggregatePass.protectIssuedEdge(edge.copy(nonce=""),day))
        assertFalse(DailyAggregatePass.protectIssuedEdge(null,day))
    }
    private fun heldEdge(e:DailyAggregatePass.Edge,before:Int)=e.copy(before=before)
}
