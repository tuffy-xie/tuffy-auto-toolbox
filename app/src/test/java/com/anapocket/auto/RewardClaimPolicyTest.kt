package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

/** 11/23 22:00, ANA 参加中 → 報酬未受取 on the phone; the user chose the claim deadline (not 参加日) as the filter. */
class RewardClaimPolicyTest {
    private val nov23=LocalDate.of(2026,11,23)

    @Test fun readsTheCardDeadline() {
        assertEquals(LocalDate.of(2026,11,24),RewardClaimPolicy.cardDeadline("11/24まで報酬を受け取りましょう！",nov23))
        assertEquals(LocalDate.of(2026,12,23),RewardClaimPolicy.cardDeadline("12/23まで報酬を受け取りましょう！",nov23))
        // A December card read in January belongs to the year before, a January card read in December to the next.
        assertEquals(LocalDate.of(2026,12,30),RewardClaimPolicy.cardDeadline("12/30まで報酬を受け取りましょう！",LocalDate.of(2027,1,2)))
        assertEquals(LocalDate.of(2027,1,5),RewardClaimPolicy.cardDeadline("1/5まで報酬を受け取りましょう！",LocalDate.of(2026,12,20)))
        assertNull(RewardClaimPolicy.cardDeadline("参加日：2026/10/25",nov23))
        assertNull(RewardClaimPolicy.cardDeadline("2026/11/30まで",nov23))
    }
    @Test fun readsTheSheetDeadline() {
        assertEquals(LocalDate.of(2026,11,24),RewardClaimPolicy.detailDeadline("受取期限：2026/11/24"))
        assertNull(RewardClaimPolicy.detailDeadline("参加日時：2026/10/25 00:38"))
    }
    @Test fun rangesFollowTheDeadline() {
        val today=nov23;val d={n:Long->today.plusDays(n)}
        assertTrue(RewardClaimPolicy.inRange(d(0),today,RewardRange.TODAY))
        assertFalse(RewardClaimPolicy.inRange(d(1),today,RewardRange.TODAY))
        assertTrue(RewardClaimPolicy.inRange(d(7),today,RewardRange.WEEK))
        assertFalse(RewardClaimPolicy.inRange(d(8),today,RewardRange.WEEK))
        assertTrue(RewardClaimPolicy.inRange(d(30),today,RewardRange.MONTH))
        assertFalse(RewardClaimPolicy.inRange(d(31),today,RewardRange.MONTH))
        assertTrue(RewardClaimPolicy.inRange(d(40),today,RewardRange.ALL))
        assertFalse(RewardClaimPolicy.inRange(d(-1),today,RewardRange.ALL))   // already expired
        assertTrue(RewardClaimPolicy.beyond(d(1),today,RewardRange.TODAY))
        assertFalse(RewardClaimPolicy.beyond(d(400),today,RewardRange.ALL))
    }
    @Test fun sheetTexts() {
        assertTrue(RewardClaimPolicy.claimed("報酬受け取り済み"))
        assertFalse(RewardClaimPolicy.claimed("チャレンジ達成！報酬を受け取りましょう！"))
        assertTrue(RewardClaimPolicy.receiptDialog(listOf("報酬を受け取りました\nおつかれさまでした!","OK")))
        assertFalse(RewardClaimPolicy.receiptDialog(listOf("11/24まで報酬を受け取りましょう！")))
        assertTrue(RewardClaimPolicy.choiceSheet(listOf("受け取りたい報酬を選んでください","動画を見て","250pt","または","200pt")))
        assertTrue(RewardClaimPolicy.receiveButton("報酬を受け取る"))
        assertEquals(250,RewardClaimPolicy.points("250pt"))
        assertEquals(1000,RewardClaimPolicy.points("1,000pt"))
        assertNull(RewardClaimPolicy.points("ブースト5回"))
    }
    @Test fun plainPointsOnlyToSaveAnExpiringReward() {
        assertFalse(RewardClaimPolicy.plainFallback(true,0,0))
        assertTrue(RewardClaimPolicy.plainFallback(true,RewardClaimPolicy.MAX_AD_ATTEMPTS,0))
        assertTrue(RewardClaimPolicy.plainFallback(false,0,0))
        assertFalse(RewardClaimPolicy.plainFallback(false,0,1))
        assertFalse(RewardClaimPolicy.plainFallback(true,5,3))
    }
    @Test fun rewardsOnlyMeansNothingElseIsSelected() {
        val none=AppSettings().let{s->s.copy(adEnabled=false,catEnabled=Cat.values().associate{it.name to false})}
        assertFalse(RewardClaimPolicy.rewardsOnly(none))
        assertTrue(RewardClaimPolicy.rewardsOnly(none.copy(rewardEnabled=true)))
        assertFalse(RewardClaimPolicy.rewardsOnly(none.copy(rewardEnabled=true,adEnabled=true)))
        assertFalse(RewardClaimPolicy.rewardsOnly(none.copy(rewardEnabled=true,catEnabled=none.catEnabled+("CAR" to true))))
    }
    @Test fun rewardsAreOffAndDueTodayByDefault() {
        // org.json is not available to plain unit tests; the JSON keys are covered by the device install.
        assertFalse(AppSettings().rewardEnabled);assertEquals(RewardRange.TODAY,RewardRange.of(AppSettings().rewardRange))
        assertEquals(RewardRange.WEEK,RewardRange.of("WEEK"));assertEquals(RewardRange.TODAY,RewardRange.of("bogus"));assertEquals(RewardRange.TODAY,RewardRange.of(null))
    }

    @Test fun rewardsNeverLeaveSomethingOpen() {
        assertTrue(RewardClaimPolicy.mayRun(false,false,false,false,false))
        assertFalse(RewardClaimPolicy.mayRun(true,false,false,false,false))
        assertFalse(RewardClaimPolicy.mayRun(false,true,false,false,false))
        assertFalse(RewardClaimPolicy.mayRun(false,false,true,false,false))
        assertFalse(RewardClaimPolicy.mayRun(false,false,false,true,false))
        assertFalse(RewardClaimPolicy.mayRun(false,false,false,false,true))
    }
    @Test fun aLeftoverChoiceSheetIsClosedByItsOwnCross() {
        val ana="us.ana_pocket.ANAPocket"
        val ls=listOf("受け取りたい報酬を選んでください","動画を見て","500pt","または","450pt")
        val ids=setOf("design_bottom_sheet","headerLayout","title","close","button_reward_ad","button_reward")
        assertTrue(RewardClaimPolicy.closableChoiceSheet(ana,ls,ids,false))
        assertFalse(RewardClaimPolicy.closableChoiceSheet(ana,ls,ids,true))
        assertFalse(RewardClaimPolicy.closableChoiceSheet("com.android.vending",ls,ids,false))
        assertFalse(RewardClaimPolicy.closableChoiceSheet(ana,ls,ids-"close",false))
        assertFalse(RewardClaimPolicy.closableChoiceSheet(ana,listOf("ホーム","ためる"),ids,false))
    }
    @Test fun aStuckChoiceSheetRestartsAnaOncePerCard() {
        assertTrue(RewardClaimPolicy.sheetRestartAllowed(false,0,false,false))
        assertTrue(RewardClaimPolicy.sheetRestartAllowed(false,RewardClaimPolicy.SHEET_RESTART_LIMIT-1,false,false))
        assertFalse(RewardClaimPolicy.sheetRestartAllowed(true,0,false,false))
        assertFalse(RewardClaimPolicy.sheetRestartAllowed(false,RewardClaimPolicy.SHEET_RESTART_LIMIT,false,false))
        assertFalse(RewardClaimPolicy.sheetRestartAllowed(false,0,true,false))
        assertFalse(RewardClaimPolicy.sheetRestartAllowed(false,0,false,true))
        assertTrue(RewardClaimPolicy.loginOpen("UNCONFIRMED"));assertTrue(RewardClaimPolicy.loginOpen("AD_PLAYING"))
        assertFalse(RewardClaimPolicy.loginOpen("REWARD_CONFIRMED"));assertFalse(RewardClaimPolicy.loginOpen("NOT_PRESENT"));assertFalse(RewardClaimPolicy.loginOpen(null))
    }
    @Test fun aStuckRewardAdRestartsAnaWithinItsOwnBudget() {
        // 11/26 02:37: the ad was still open at 300 s after the ten sheet restarts were spent; that budget is not this one.
        assertTrue(RewardClaimPolicy.stuckRestartAllowed(0,false))
        assertTrue(RewardClaimPolicy.stuckRestartAllowed(RewardClaimPolicy.STUCK_RESTART_LIMIT-1,false))
        assertFalse(RewardClaimPolicy.stuckRestartAllowed(RewardClaimPolicy.STUCK_RESTART_LIMIT,false))
        assertFalse(RewardClaimPolicy.stuckRestartAllowed(0,true))
    }
    @Test fun aLeftoverDetailSheetIsClosedByItsOwnCross() {
        // 11/24 20:38 on the phone: the 徒歩で3km sheet an earlier claim left open blocked the scan and the daily ads.
        val ana="us.ana_pocket.ANAPocket"
        val ls=listOf("🏅デイリーチャレンジ（バッジ対象）","徒歩で3km移動しよう！","450","pt","ブースト5回","報酬を受け取る","受取期限：2026/11/25","参加日時：2026/10/25 01:05")
        val ids=setOf("design_bottom_sheet","headerLayout","title","close","text_name","button_receive","text_period","text_attended")
        assertTrue(RewardClaimPolicy.closableDetailSheet(ana,ls,ids,false))
        assertTrue(RewardClaimPolicy.closableDetailSheet(ana,ls-"報酬を受け取る"+"報酬受け取り済み",ids-"button_receive",false))
        assertFalse(RewardClaimPolicy.closableDetailSheet(ana,ls,ids,true))                       // never over an ad
        assertFalse(RewardClaimPolicy.closableDetailSheet("com.android.vending",ls,ids,false))
        assertFalse(RewardClaimPolicy.closableDetailSheet(ana,ls,ids-"close",false))
        assertFalse(RewardClaimPolicy.closableDetailSheet(ana,ls-"受取期限：2026/11/25",ids,false))    // not a reward sheet
        assertFalse(RewardClaimPolicy.closableDetailSheet(ana,ls+"受け取りたい報酬を選んでください",ids,false)) // the choice sheet goes first
    }
    @Test fun anUnconfirmedLoginWhoseTaskWasAlreadyRestartedNoLongerHoldsTheRewardRestart() {
        // 11/25 00:08: the login ad timed out, the startup restart removed its task; at 01:50 every reward restart was refused.
        assertFalse(RewardClaimPolicy.loginHoldsRestart("UNCONFIRMED",true))
        assertTrue(RewardClaimPolicy.loginHoldsRestart("UNCONFIRMED",false))
        assertTrue(RewardClaimPolicy.loginHoldsRestart("AD_PLAYING",true))
        assertTrue(RewardClaimPolicy.loginHoldsRestart("AD_OPENING",true))
        assertFalse(RewardClaimPolicy.loginHoldsRestart("REWARD_CONFIRMED",false))
        assertFalse(RewardClaimPolicy.loginHoldsRestart(null,false))
        assertTrue(RewardClaimPolicy.SHEET_RESTART_LIMIT>=8)
    }
    @Test fun aLateLoginOfferIsHandledOnceBeforeTheScanReruns() {
        // 11/24 00:03: STARTUP NOT_PRESENT at 00:03:23, the ログインボーナス sheet at 00:03:24, every category SCAN_FAILED.
        val seen="挑战执行中止：startup_popup_blocks_category_navigation"
        assertTrue(LateLoginPolicy.retry(seen,"NOT_PRESENT",false,false))
        assertTrue(LateLoginPolicy.retry("category_popup_blocks_navigation",null,false,false))
        assertFalse(LateLoginPolicy.retry(seen,"REWARD_CONFIRMED",false,false))   // the offer is not a login one
        assertFalse(LateLoginPolicy.retry(seen,"UNCONFIRMED",false,false))        // never resubmit an unconfirmed login
        assertFalse(LateLoginPolicy.retry(seen,"NOT_PRESENT",true,false))         // a daily viewing is still open
        assertFalse(LateLoginPolicy.retry(seen,"NOT_PRESENT",false,true))         // travel review only
        assertFalse(LateLoginPolicy.retry("join_not_confirmed_CAR","NOT_PRESENT",false,false))
    }

    private class Port(val blockChallenges:Boolean=false,val adsContinue:Boolean=true,val startupContinue:Boolean=true):RoutinePort {
        val calls=mutableListOf<String>();var blockedSeen:Boolean?=null
        override fun stopped()=false
        override fun sameDate()=true
        override suspend fun progress(stage:String,result:RoutineStepResult){}
        override suspend fun startup():RoutineStepResult{calls.add("startup");return RoutineStepResult(if(startupContinue)"DONE" else "BLOCKED","login",startupContinue)}
        override suspend fun challenges():RoutineStepResult{calls.add("challenges")
            return if(blockChallenges)RoutineStepResult("BLOCKED","x",true) else RoutineStepResult("DONE","")}
        override suspend fun ads():RoutineStepResult{calls.add("ads");return if(adsContinue)RoutineStepResult("DONE","") else RoutineStepResult("BLOCKED","unknown kept",false)}
        override suspend fun rewards(blockedBefore:Boolean):RoutineStepResult{calls.add("rewards");blockedSeen=blockedBefore
            return RoutineStepResult("PARTIALLY_COMPLETED","left",false)}
    }
    @Test fun activeNativeHoldAtActualSendGuardsExistingStartupTomorrowAndRewardActions(){
        val day="2026-12-11"
        val native=mapOf("title" to listOf("受け取りたい報酬を選んでください"),
            "design_bottom_sheet" to listOf(""),"headerLayout" to listOf(""))
        val creative=mapOf("copy_on_ad" to listOf("受け取りたい報酬を選んでください"))
        for(action in listOf("startup_back","tomorrow_launch","reward_semantic_close")){
            var evidence=emptyMap<String,List<String>>()
            var hits=0
            fun retained()=RewardClaimPolicy.retainsNativeScene(day,day,true,evidence){true}
            assertFalse(retained()) // Precheck before log, layout change or owner arbitration.
            evidence=native
            assertFalse(ExistingUiInput.send({!retained()}){hits++;true})
            assertEquals(action,0,hits)
            evidence=creative
            assertTrue(ExistingUiInput.send({!retained()}){hits++;true})
            assertEquals(action,1,hits)
            assertFalse(RewardClaimPolicy.retainsNativeScene(day,"2026-12-12",true,native){true})
            assertFalse(RewardClaimPolicy.retainsNativeScene(day,day,false,native){true})
            assertFalse(RewardClaimPolicy.retainsNativeScene(day,day,true,native){false})
        }
        assertTrue(RewardClaimPolicy.knownRewardAck(mapOf("title_text_view" to listOf("報酬を受け取りました"),
            "close_button" to listOf(""),"close_button_ok" to listOf("OK"),"image_close" to listOf(""))))
        val partialAck=mapOf("title_text_view" to listOf("報酬を受け取りました"),"image_close" to listOf(""),"content" to listOf(""))
        assertFalse(RewardClaimPolicy.knownRewardAck(partialAck))
        assertTrue(RewardClaimPolicy.possiblyCurrentRewardAcknowledgement(partialAck))
        val archive=partialAck+mapOf("close_button" to listOf(""),"close_button_ok" to listOf("OK"))
        fun fallbackEffect(stale:Boolean,roles:Map<String,List<String>>)=ExistingUiInput.send(
            {!RewardClaimPolicy.acknowledgementBlocksGeneric(trustedNative=!stale,staleSdk=stale,labels=roles)}){true}
        assertFalse(fallbackEffect(true,archive)) // actual 11/25 layout with previous Google activity stamp
        assertFalse(fallbackEffect(false,partialAck))
        assertTrue(fallbackEffect(true,mapOf("ad_creative_text" to listOf("報酬を受け取りました"))))
        assertFalse(fallbackEffect(true,partialAck)) // archived native title + image-close + content while bottom controls repaint
        assertTrue(fallbackEffect(true,mapOf("title_text_view" to listOf("報酬を受け取りました")))) // a single label is not enough
        assertFalse(RewardClaimPolicy.possiblyCurrentRewardAcknowledgement(mapOf("image_close" to listOf(""),"content" to listOf(""))))
    }

    @Test fun genericRewardOperationsRecheckTheLateNativeSceneAtTheirActualSendWhileTheOwnedClaimHasItsOwnGuard()=runBlocking{
        val sourceDay="2026-12-11"
        val scene=mapOf("title" to listOf("受け取りたい報酬を選んでください"),
            "design_bottom_sheet" to listOf(""),"headerLayout" to listOf(""))
        var shown=emptyMap<String,List<String>>()
        var actual=0
        val navigation=RewardGenericNavigation{
            !RewardClaimPolicy.retainsNativeScene(sourceDay,sourceDay,true,shown){true}
        }
        val genericActions=listOf("enter","scroll","back","relaunch")
        for(action in genericActions){
            shown=emptyMap()
            assertFalse(navigation.navigate(false){
                assertTrue(navigation.atInput())
                shown=scene // after entering the real navigation scope, before Android action
                ExistingUiInput.send(navigation::atInput){actual++;true}
            })
            assertEquals(action,0,actual)
            assertFalse(navigation.navigate(false){error("late/current held scene cannot start normal navigation")})
        }
        assertTrue(navigation.atInput()) // own claim/receipt does not use the anonymous-navigation fence
        shown=emptyMap()
        assertTrue(navigation.navigate(false){ExistingUiInput.send(navigation::atInput){actual++;true}})
        assertEquals(1,actual)
    }

    @Test fun anOpaqueAckCannotBorrowAnEarlierClaimAndIsOneShotEvenIfAndroidResultIsUnknown(){
        val pkg=StartupPolicy.ANA
        val offer=ForegroundActivityEvent("androidx.activity.ComponentDialog",pkg,40,10,100)
        val sdk=ForegroundActivityEvent("com.mbridge.msdk.reward.player.MBRewardVideoActivity",pkg,41,11,200)
        val ack=ForegroundActivityEvent("androidx.activity.ComponentDialog",pkg,43,14,850)
        val verifier=RewardClaimPolicy.AckEdge(offer,130,true)
        fun eligible(s:ForegroundActivityEvent?=sdk,a:ForegroundActivityEvent?=ack,accepted:Boolean=true,competes:Boolean=false)=
            verifier.allows(s,a,43,1000,accepted,true,competes)
        assertFalse(eligible(competes=true))  // A-old/B-current: structurally genuine ACK is still opaque.
        assertFalse(eligible(s=null));assertFalse(eligible(accepted=false))
        assertFalse(eligible(s=sdk.copy(atUptime=130)))
        assertFalse(eligible(a=ack.copy(atUptime=199)))
        assertFalse(eligible(a=ack.copy(window=44)))
        assertTrue(eligible())
        var emitted=0
        assertFalse(ExistingUiInput.send({verifier.enter(eligible())}){emitted++;false}) // uncertain action
        assertFalse(ExistingUiInput.send({verifier.enter(eligible())}){emitted++;true})
        assertEquals(1,emitted)
        val plain=RewardClaimPolicy.AckEdge(offer,130,false)
        assertTrue(plain.allows(null,ack,43,1000,true,true,false))
        assertFalse(plain.allows(null,ack,43,1000,true,true,true))
        assertFalse(plain.allows(sdk,ack,43,1000,true,true,false))
    }

    @Test fun originalRewardHoldIsNotConvertedIntoAnOrdinaryStageOrCleanup(){
        val typed=RewardClaimPolicy.heldStep()
        assertTrue(RewardClaimPolicy.retainScene(RewardClaimPolicy.PLAIN_UNKNOWN_HOLD))
        assertTrue(RewardClaimPolicy.retainScene("AD_INPUT_UNCERTAIN"))
        assertTrue(RewardClaimPolicy.waiting(typed))
        assertFalse(RewardClaimPolicy.retainScene("verified-clean"))
        runBlocking {
            val p=object:RoutinePort by Port(){
                override suspend fun rewards(blockedBefore:Boolean)=typed
            }
            val result=RoutineSequence(p).run()
            assertEquals("BLOCKED",result.state)
            assertEquals(typed,result.steps["REWARDS"])
            assertTrue(RewardClaimPolicy.waiting(result))
        }
    }

    @Test fun rewardsRunLastAndNeverBlockTheDay() = runBlocking {
        val p=Port();val r=RoutineSequence(p).run()
        assertEquals(listOf("startup","challenges","ads","rewards"),p.calls)
        assertEquals(false,p.blockedSeen)
        assertEquals("PARTIALLY_COMPLETED",r.state)
        assertTrue(r.steps.getValue("REWARDS").continueRun)
    }
    @Test fun anEarlierBlockReachesTheRewardStep() = runBlocking {
        val p=Port(blockChallenges=true);val r=RoutineSequence(p).run()
        assertEquals(true,p.blockedSeen);assertEquals("BLOCKED",r.state)
        // 11/24: the daily-ad stop (UNKNOWN kept) lasted all day; the rewards still run and the day stays BLOCKED.
        val ads=Port(adsContinue=false);val r2=RoutineSequence(ads).run()
        assertEquals(listOf("startup","challenges","ads","rewards"),ads.calls);assertEquals(true,ads.blockedSeen)
        assertEquals("BLOCKED",r2.state);assertEquals("unknown kept",r2.detail)
        // Any earlier stop still ends the run before the rewards.
        val login=Port(startupContinue=false);assertEquals("BLOCKED",RoutineSequence(login).run().state)
        assertEquals(listOf("startup"),login.calls)
    }
}
