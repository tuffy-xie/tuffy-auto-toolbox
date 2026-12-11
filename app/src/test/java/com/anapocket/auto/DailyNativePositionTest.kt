package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DailyNativePositionTest {
    private val date="2026-12-11"
    private val run="AD00000000-0000-4000-8000-000000000001"
    private val rt="RT-authorized"
    private val at=java.time.Instant.parse("2026-12-11T03:00:00Z").toEpochMilli()
    private fun opening(before:Int,index:Int=1,start:Long=at):AdAttempt=AdAttempt(run,date,index,start,
        dispatchPhase="DISPATCHED",officialBefore=before,dispatchArmedAt=start+100,dispatchCompletedAt=start+200,
        adDepartureObserved=true,officialBinding=JSONObject().put("source","ANA_native_daily_counter_v1").put("date",date)
            .put("runId",run).put("index",index).put("startedAt",start).put("controllerRun",rt)
            .put("observedAt",start).put("officialBefore",before).toString())
    private fun returnUnattributed(old:AdAttempt,shown:Int,refreshed:Int,active:Boolean=true):AdAttempt? {
        if(!DailyNativePosition.observedNext(old.officialBefore,shown,refreshed,true,old.adDepartureObserved,active)||
            !DailyNativePosition.preservesOriginal(old,date,old,rt,refreshed))return null
        return DailyNativePosition.uncreditedPosition(old,old.startedAt+100_000,refreshed)
    }
    @Test fun admittedStandaloneDailySourceNeverAuthorizesNextDaysStartupOrInput(){
        val admitted=date
        var activeDate=date
        var sends=0
        fun emit()=ExistingUiInput.send({DailyNativePosition.sourceDayClear(admitted,activeDate)}){sends++;true}
        assertTrue(DailyNativePosition.sourceDayClear(admitted,activeDate))
        activeDate="2026-12-12" // real source check is repeated at the final existing Android action.
        assertFalse(emit());assertEquals(0,sends)
        assertFalse(DailyNativePosition.sourceDayClear(null,activeDate))
        activeDate=date
        assertTrue(emit());assertEquals(1,sends)
    }
    @Test fun sameDayNineToTenToElevenGivesOnlyNewDistinctVerifiedPosition(){
        val first=returnUnattributed(opening(9),10,10)!!
        assertFalse(first.rewardConfirmed);assertFalse(first.completed)
        assertTrue(OfficialAdQuota.hasBoundUnattributedPosition(first))
        fun eligible(rows:List<AdAttempt>,position:Int,official:Int=position,currentDay:String=date)=
            OfficialAdQuota.canReservePastUnresolvedPositions(rows,emptySet(),date,currentDay,official,position,false)
        assertFalse(eligible(listOf(first),9))
        assertTrue(eligible(listOf(first),10))
        val second=returnUnattributed(opening(10,2,at+200_000),11,11)!!
        assertTrue(eligible(listOf(first,second),11))
        assertFalse(eligible(listOf(first,second),10));assertFalse(eligible(listOf(first,second),11,currentDay="2026-12-12"))
        assertEquals(1,first.index);assertEquals(2,second.index);assertEquals(9,first.officialBefore)
        assertFalse(OfficialLoadFailurePolicy.resolved(first,emptySet()))
        val last=returnUnattributed(opening(24,16,at+900_000),25,25)!!
        assertTrue(OfficialAdQuota.isPastUnresolvedPositions(listOf(first,second,last),emptySet(),date,25))
        assertFalse(eligible(listOf(first,second,last),25))
        assertTrue(DailyNativePosition.allPastAtTwentyFive(listOf(first,second,last),emptySet(),date,true,25,true))
        assertFalse(DailyNativePosition.allPastAtTwentyFive(listOf(first,second,last),emptySet(),date,false,25,true))
        assertFalse(DailyNativePosition.allPastAtTwentyFive(listOf(first,second,last),emptySet(),date,true,25,false))
        assertFalse(DailyNativePosition.allPastAtTwentyFive(listOf(first,second,opening(24)),emptySet(),date,true,25,true))
        val cap=JSONObject().put("date",date).put("runId",run).put("checkedAt",at+1_100_000)
            .put("watched",25).put("source",DailyNativePosition.SOURCE)
        assertTrue(DayReceiptFacts.counter(date,cap).complete)
        assertFalse(DayReceiptFacts.counter("2026-12-12",cap).complete)
    }
    @Test fun noMovedOwnerOldArmMissingDepartureOrCounterCopyBecomesNextPosition(){
        val original=opening(9)
        assertNull(returnUnattributed(original,10,9))
        assertNull(returnUnattributed(original,10,11))
        assertNull(returnUnattributed(original,10,10,active=false))
        assertNull(returnUnattributed(original.copy(adDepartureObserved=false),10,10))
        assertNull(returnUnattributed(original.copy(dispatchPhase="ARMED"),10,10))
        assertFalse(DailyNativePosition.preservesOriginal(original,date,original,"RT-other",10))
        assertFalse(DailyNativePosition.preservesOriginal(original,date,original.copy(index=2),rt,10))
        assertFalse(DailyNativePosition.preservesOriginal(original,"2026-12-12",original,rt,10))
        val proved=returnUnattributed(original,10,10)!!
        assertFalse(OfficialAdQuota.hasBoundUnattributedPosition(proved.copy(officialBinding="{}")))
        assertFalse(OfficialAdQuota.hasBoundUnattributedPosition(proved.copy(officialAfter=11)))
        assertTrue(DailyNativePosition.unresolvedMayOwnCopy(original))
        assertTrue(DailyNativePosition.unresolvedMayOwnCopy(proved)) // Still no proven receipt, even past its old position.
        assertFalse(DailyNativePosition.unresolvedMayOwnCopy(null))
    }
    @Test fun archiveNavIconAndTextAreOneActionButTwoSeparateParentsAreAmbiguous(){
        val graph=mapOf(253 to 252,254 to 252,252 to 251,159 to 158)
        assertEquals(252,NativeEarnNavigation.soleControl(listOf(253,254,142),graph::get){it==252})
        assertNull(NativeEarnNavigation.soleControl(listOf(253,254,159),graph::get){it in setOf(252,158)})
        assertNull(NativeEarnNavigation.soleControl(listOf(142),graph::get){it==252})
        val ana=StartupPolicy.ANA+":id/"
        val ids=mapOf(39 to ana+"challenge_tab_compose_view",47 to ana+"challenge_view_pager",53 to ana+"list")
        val parents=mapOf(39 to 38,47 to 38,53 to 52,52 to 50,50 to 49,49 to 48,48 to 47)
        assertTrue(NativeDailySurface.challengeListStructure(ids.keys.toList(),ids::get,parents::get){true})
        assertFalse(NativeDailySurface.challengeListStructure(ids.keys.toList(),ids::get,(parents+(53 to 38))::get){true})
        assertFalse(NativeDailySurface.challengeListStructure(ids.keys.toList(),ids::get,parents::get){it!=48})
    }
    @Test fun retainedMidnightAdsCounterCannotBeTheIndependentOtherNativePane(){
        val ana=StartupPolicy.ANA+":id/"
        val tabs=listOf("チャレンジ","参加可能","参加中","履歴")
        val ids=setOf(ana+"challenge_view_pager",ana+"list")
        assertTrue(NativeDailySurface.nativeChallengePane(tabs,ids))
        assertFalse(NativeDailySurface.nativeChallengePane(tabs+"25/25",ids))
        assertFalse(NativeDailySurface.nativeChallengePane(tabs+"今日の視聴済み回数：",ids))
        assertFalse(NativeDailySurface.nativeChallengePane(tabs,setOf(ana+"collecting_view_pager")))
        assertFalse(NativeDailySurface.nativeChallengePane(tabs+ReserveHandover.RESUME_MESSAGE,ids))
        assertFalse(NativeDailySurface.nativeChallengePane(tabs.dropLast(1),ids))
    }
    @Test fun acceptedCurrentWatchRequiresRealSdkThenNativeHomeActivityEvents(){
        val pkg=StartupPolicy.ANA
        val home=ForegroundActivityEvent(VisibleDailyCounter.HOME,pkg,40,3,100L)
        val sdk=ForegroundActivityEvent("com.mbridge.msdk.reward.player.MBRewardVideoActivity",pkg,42,4,120L)
        val returned=home.copy(sequence=5,atUptime=180L)
        fun qualifies(s:ForegroundActivityEvent?=sdk,r:ForegroundActivityEvent?=returned,edge:Long=110L)=
            DailyNativePosition.actualNativeReturn(home,edge,s,r)
        assertTrue(qualifies()) // Android may reuse the real Home window ID after the SDK window left.
        assertTrue(qualifies(r=returned.copy(window=43)))
        assertFalse(qualifies(r=home)) // Content or count repaint is not a new Home activity event.
        assertFalse(qualifies(r=returned.copy(component="android.widget.FrameLayout")))
        assertFalse(qualifies(s=null));assertFalse(qualifies(s=sdk.copy(pkg="foreign.app")))
        assertFalse(qualifies(s=sdk.copy(atUptime=109L))) // Old queued event delivered late.
        assertFalse(qualifies(s=sdk.copy(atUptime=110L))) // No proof of relative ordering in the same tick.
        assertFalse(qualifies(s=sdk.copy(window=home.window)))
        assertFalse(qualifies(r=returned.copy(atUptime=119L)))
        assertFalse(qualifies(r=returned.copy(sequence=sdk.sequence)))
        assertFalse(qualifies(edge=-1L))
    }
    @Test fun actualTabAndLaunchSeamsRejectLateReceiptAndAbsentSelectedSteps()=runBlocking{
        assertTrue(NativeEarnNavigation.verifiedSelected(false,false,false,true))
        assertFalse(NativeEarnNavigation.verifiedSelected(true,true,false,false)) // Actual archive: enabled but not selected Steps.
        assertFalse(NativeEarnNavigation.verifiedSelected(false,false,false,false)) // The child label/absent group is not selected.
        assertTrue(NativeEarnNavigation.actionable(true,true,false))
        class View(var mode:String) {
            var ticks=0;var first=0;var second=0;var launches=0;var copy=mode=="preflight_copy"
            var ads=true;var steps=false;var live=true
            val veto=DailyNativePosition.CopyVeto{copy}
            suspend fun round()=DailyNativePosition.exactTabRoundTrip(veto,{live},{ads},{steps},
                {first++;ads=false;true},{second++;steps=false;ads=true;true}){
                    ticks++
                    when(mode){
                        "preflight_copy"->Unit
                        "late_steps_copy"->{if(ticks==1)copy=true}
                        "late_ads_copy"->{if(ticks==1)steps=true else if(ticks>=3)copy=true}
                        "scope_lost"->{live=false;steps=true}
                        "old_native_unreadable"->Unit
                        else->if(ticks==1)steps=true
                    }
                }
        }
        val good=View("correct");assertTrue(good.round());assertEquals(1,good.first);assertEquals(1,good.second)
        val initial=View("preflight_copy");assertFalse(initial.veto.action{initial.launches++;true})
        initial.copy=false;assertFalse(initial.round());assertEquals(0,initial.first);assertEquals(0,initial.launches)
        val lateSteps=View("late_steps_copy");assertFalse(lateSteps.round());assertTrue(lateSteps.veto.held);assertEquals(0,lateSteps.second)
        lateSteps.copy=false;assertFalse(lateSteps.veto.action{lateSteps.launches++;true});assertEquals(0,lateSteps.launches)
        val lateAds=View("late_ads_copy");assertFalse(lateAds.round());assertTrue(lateAds.veto.held);assertEquals(1,lateAds.second)
        val moved=View("scope_lost");assertFalse(moved.round());assertEquals(0,moved.second)
        val ordinaryBad=View("old_native_unreadable");assertFalse(ordinaryBad.round());assertEquals(0,ordinaryBad.second)
    }
    @Test fun unverifiedCopyDoesNotFallThroughToRewardsOnStartupOrAfterDaily()=runBlocking{
        for(stage in listOf("STARTUP","LIMITED","ADS","AFTER_ADS")){
            val called=mutableListOf<String>()
            val hold=RoutineStepResult("BLOCKED",DailyNativePosition.COPY_HOLD,false,DailyNativePosition.COPY_HOLD)
            val ok=RoutineStepResult("DONE","ok")
            val port=object:RoutinePort {
                override fun connected()=true
                override fun stopped()=false
                override fun sameDate()=true
                override suspend fun progress(stage:String,result:RoutineStepResult)=Unit
                override suspend fun startup()=if(stage=="STARTUP")hold else ok
                override suspend fun challenges():RoutineStepResult{called+="CH";return ok}
                override suspend fun limited(travel:RoutineStepResult?)=if(stage=="LIMITED")hold else null
                override suspend fun ads():RoutineStepResult{called+="ADS";return if(stage=="ADS")hold else ok}
                override suspend fun afterAds(travel:RoutineStepResult?)=
                    if(stage=="AFTER_ADS")mapOf("STARTUP" to hold) else emptyMap()
                override suspend fun rewards(blockedBefore:Boolean):RoutineStepResult{called+="REWARDS";return ok}
            }
            val outcome=RoutineSequence(port).run()
            assertEquals("BLOCKED",outcome.state)
            assertTrue(DailyNativePosition.waiting(outcome))
            assertFalse("never move from "+stage,"REWARDS" in called)
            assertEquals(when(stage){"STARTUP"->emptyList<String>();"LIMITED"->listOf("CH");else->listOf("CH","ADS")},called)
        }
    }
}
