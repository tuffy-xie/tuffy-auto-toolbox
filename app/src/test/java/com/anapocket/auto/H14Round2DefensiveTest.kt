package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/**
 * H14 review round 2 (synthetic state and local simulated ports only; no device, no real app, no account).
 * Each block names the review theme it covers.
 */
class H14Round2DefensiveTest {
    private fun l(t:String,left:Int,top:Int,right:Int,bottom:Int)=CheckinLine(t,left,top,right,bottom)

    // ---- R2-A: ambiguous targets name nothing ----
    private val streak=l("14日間連続チェックインで獲",66,745,460,780)
    private val streakReceive=l("受け取る",522,752,625,790)
    @Test fun twoStreakTitlesOrTwoCandidateButtonsNameNoCheckinTarget(){
        assertEquals(streakReceive,TikTokCheckinPolicy.checkinButton(listOf(streak,streakReceive)))
        // A second full title anywhere (e.g. a popup copy of the card) makes the card ambiguous.
        assertNull(TikTokCheckinPolicy.checkinButton(listOf(streak,streakReceive,l("14日間連続チェックインで獲",66,1300,460,1335))))
        // Two receive controls beside one title.
        assertNull(TikTokCheckinPolicy.checkinButton(listOf(streak,streakReceive,l("受け取る",522,800,625,835))))
        // A チェックイン under the title AND a 受け取る beside it: two candidates, none chosen.
        assertNull(TikTokCheckinPolicy.checkinButton(listOf(streak,streakReceive,l("チェックイン",270,980,450,1020))))
    }
    private val claimT=l("今日の報酬を受け取ろう",66,1203,395,1238)
    private val claimR=l("受け取る",522,1210,625,1248)
    @Test fun claimNeedsExactlyOneCardAndOneControl(){
        assertEquals(claimR,TikTokCheckinPolicy.claimButton(listOf(claimT,claimR)))
        assertNull(TikTokCheckinPolicy.claimButton(listOf(claimT,claimR,l("今日の報酬を受け取る",66,400,395,440),l("獲得する",300,560,420,600))))
        assertNull(TikTokCheckinPolicy.claimButton(listOf(claimT,claimR,l("獲得する",300,1300,420,1340))))
        // Covered title: two 報酬 lines are two cards.
        assertNull(TikTokCheckinPolicy.claimButton(listOf(l("報酬 607",153,1241,330,1280),l("獲得する",284,1351,436,1390),l("報酬 600",153,600,330,640))))
    }
    @Test fun unlockNeedsExactlyOneTitleAndOneButton(){
        val t=l("翌日報酬が受け取れます",60,840,505,885);val tag=l("アンロック",105,935,220,975);val b=l("アンロック",285,1200,435,1245)
        assertEquals(b,TikTokCheckinPolicy.unlockButton(listOf(t,tag,b)))
        assertNull(TikTokCheckinPolicy.unlockButton(listOf(t,tag,b,l("アンロック",285,1300,435,1340))))
        assertNull(TikTokCheckinPolicy.unlockButton(listOf(t,tag,b,l("報酬をアンロックして、明日",66,1175,450,1210))))
    }
    @Test fun twoCountedBonusCardsNameNeitherCountNorButton(){
        val a=listOf(l("報酬を受け取ろう",66,1390,305,1425),l("受け取る",522,1398,625,1435),l("0/10回 受け取り済み",66,1490,270,1518))
        assertEquals(0,TikTokCheckinPolicy.bonusCount(a));assertNotNull(TikTokCheckinPolicy.bonusButton(a,720))
        val two=a+listOf(l("ボーナス報酬を",60,420,345,465),l("受け取る",500,440,620,485),l("3/10回 受け取り済み",60,635,305,665))
        assertNull("which card's counter is unknown",TikTokCheckinPolicy.bonusCount(two))
        assertNull(TikTokCheckinPolicy.bonusButton(two,720))
        assertNull(TikTokCheckinPolicy.bonusButton(a+l("受け取る",522,1440,625,1470),720))
    }
    @Test fun popupOkAndGiftTabMustBeUnique(){
        assertNotNull(TikTokCheckinPolicy.okButton(listOf(l("OK",300,900,420,940))))
        assertNull(TikTokCheckinPolicy.okButton(listOf(l("OK",300,900,420,940),l("ok",300,1200,420,1240))))
        assertNull(TikTokCheckinPolicy.giftTab(listOf(l("ギフト",185,1515,245,1540),l("ギフト",400,1515,460,1540)),1650))
    }

    // ---- R2-C: no receipt without an owner ----
    @Test fun claimGoneIsNotAReceiptButTheClaimedButtonIs(){
        val page=listOf(l("あなたのポイント",68,480,273,503),l("換金可能",67,689,154,711))
        // R3: after-tap readers also take the frame the tap was decided on.
        val before=listOf(claimT,claimR)
        val gone=TikTokCheckinPolicy.claimAfterTap(before,page+l("14日間連続チェックインで獲",66,745,460,780))!!
        assertFalse(gone.confirmed);assertEquals("claim_card_gone_no_official_receipt",gone.reason)
        val claimed=TikTokCheckinPolicy.claimAfterTap(before,listOf(claimT,l("受け取り済み",500,1210,650,1248)))!!
        assertTrue(claimed.confirmed)
        // The card still there with its button: keep waiting, record nothing.
        assertNull(TikTokCheckinPolicy.claimAfterTap(before,listOf(claimT,claimR)))
        // Card gone but no known page around it either: nothing is recorded from that frame.
        assertNull(TikTokCheckinPolicy.claimAfterTap(before,listOf(l("動画を見る",515,1451,631,1480))))
    }
    @Test fun unlockOnlyOfficialTextConfirms(){
        // R3: a bare リマインドする no longer confirms (it is not the unlock's own text); see H14Round3DefensiveTest.
        assertNull(TikTokCheckinPolicy.unlockAfterTap(emptyList(),listOf(l("リマインドする",255,940,465,985))))
        assertTrue(TikTokCheckinPolicy.unlockAfterTap(emptyList(),listOf(l("報酬が明日再度受け取りに来てください!",90,415,630,500),l("リマインドする",255,940,465,985)))!!.confirmed)
        assertTrue(TikTokCheckinPolicy.unlockAfterTap(emptyList(),listOf(l("明日受け取りに来てください",160,820,550,860)))!!.confirmed)
        val absent=TikTokCheckinPolicy.unlockAfterTap(emptyList(),listOf(l("報酬をアンロックして、明日",66,1175,450,1210),l("988",100,1258,160,1290)))!!
        assertFalse(absent.confirmed);assertEquals("unlock_button_gone_no_official_receipt",absent.reason)
        assertNull(TikTokCheckinPolicy.unlockAfterTap(emptyList(),listOf(l("報酬をアンロックして、明日",66,1175,450,1210),l("988",100,1258,160,1290),l("アンロック",515,1185,632,1218))))
    }

    // ---- R2-B / N1: persistent per-day reservation across runs, retries and restarts (simulated port + ledger) ----
    /** Same rules as CheckinStore.reserve/submitted for one task and day, held outside any "process". */
    private class Ledger { var reserved=false;var submitted=false;var failSubmitted=false
        fun reserve():Boolean{if(reserved)return false;reserved=true;return true}
        fun submitted():Boolean{if(!reserved||submitted||failSubmitted)return false;submitted=true;return true}
    }
    /** Simulated click: foreground/pixel check first (beforeDispatch is never reached when it fails), then the tap. */
    private class Port(val ledger:Ledger,val stable:Boolean=true,val frameAge:Long=1_000){
        var taps=0;var gate:CheckinPressGate?=null
        fun click()=runBlocking{
            if(!stable)return@runBlocking false
            gate=CheckinPressPolicy.beforeTap(frameAge,{ledger.reserve()},{ledger.submitted()})
            if(gate!=CheckinPressGate.DISPATCH)return@runBlocking false
            taps++;true
        }
    }
    @Test fun unstableTargetLeavesNoReservation(){ // N1 kept
        val l=Ledger();val p=Port(l,stable=false)
        assertFalse(p.click());assertNull(p.gate);assertFalse(l.reserved);assertEquals(0,p.taps)
        assertEquals("CHECKIN_DISPATCH_SKIPPED task=unlock reason=foreground_or_pixels_changed_before_gate reserved=false",
            CheckinPressPolicy.skipped("unlock",false,null,l.reserved))
    }
    @Test fun staleFrameLeavesNoReservation(){
        for(age in listOf(CheckinPressPolicy.MAX_FRAME_AGE_MS+1,-1L)){
            val l=Ledger();val p=Port(l,frameAge=age)
            assertFalse(p.click());assertEquals(CheckinPressGate.STALE_FRAME,p.gate);assertFalse(l.reserved);assertEquals(0,p.taps)
        }
    }
    @Test fun aSentPressIsNeverSentAgainByARetryOrRestart(){
        val l=Ledger()
        val first=Port(l);assertTrue(first.click());assertEquals(1,first.taps);assertTrue(l.reserved&&l.submitted)
        // A new run (retry, manual run, or after a process death) uses the same persisted ledger.
        repeat(3){val again=Port(l);assertFalse(again.click());assertEquals(CheckinPressGate.ALREADY_RESERVED,again.gate);assertEquals(0,again.taps)}
    }
    @Test fun submittedMarkFailureSendsNothingAndKeepsTheReservation(){
        val l=Ledger().apply{failSubmitted=true}
        val p=Port(l);assertFalse(p.click());assertEquals(CheckinPressGate.SUBMIT_MARK_FAILED,p.gate);assertEquals(0,p.taps)
        assertTrue("kept as unknown, not cleared",l.reserved)
        l.failSubmitted=false
        val next=Port(l);assertFalse(next.click());assertEquals(CheckinPressGate.ALREADY_RESERVED,next.gate);assertEquals(0,next.taps)
    }

    // ---- R2-D: atomic retry state ----
    @Test fun retryCommitNeverLeavesANoFillMarkWithoutItsPendingRetry(){
        for(delay in listOf<Int?>(null,45))for(noFill in listOf(false,true))for(maint in listOf(false,true)){
            if(noFill&&delay==null)continue // a no-fill delay is the delay
            val c=RoutineRetryPolicy.afterRunCommit("RT1",maint,"fp",2,delay,noFill)
            assertEquals(delay!=null,c.pendingRun=="RT1")
            assertTrue(!c.noFillMark||c.pendingRun!=null)
            assertEquals(if(noFill)0 else 2,c.stalls);assertEquals(maint,c.maintenance);assertEquals("fp",c.fingerprint)
            val w=RoutineRetryPolicy.withdrawn(c)
            assertNull(w.pendingRun);assertFalse(w.noFillMark)
            assertEquals(c.copy(noFillMark=false,pendingRun=null),w) // nothing else is touched
        }
    }

    // ---- R2-D / G1: stall Back refusals are named, ordered, and never ask account safety needlessly ----
    @Test fun stallBackRefusalOrderAndNames(){
        var asked=0;val auth={asked++;true}
        fun r(stopped:Boolean=false,blocked:Boolean=false,confirmed:Boolean=false,ana:Boolean=true,sdk:Boolean=true,req:Boolean=false,anim:Boolean=false,shape:Boolean=true)=
            OpaqueRecoveryPolicy.stallBackRefusal(stopped,blocked,confirmed,ana,sdk,req,anim,shape,auth)
        assertEquals("stopped",r(stopped=true));assertEquals("blocked",r(blocked=true));assertEquals("attempt_confirmed",r(confirmed=true))
        assertEquals("foreground_not_ana",r(ana=false));assertEquals("not_an_ad_sdk_window",r(sdk=false))
        assertEquals("back_already_requested",r(req=true));assertEquals("animated_shape_gone",r(anim=true,shape=false))
        assertEquals(0,asked)
        assertNull(r());assertEquals(1,asked)
        assertEquals("account_safety",OpaqueRecoveryPolicy.stallBackRefusal(false,false,false,true,true,false,false,true){false})
    }

    // ---- R2-B: reward ad dispatched with no recorded outcome is held for the day ----
    @Test fun aDatedRewardAliasCannotReplayTheSameParticipation(){
        val due=java.time.LocalDate.parse("2026-12-26")
        val title="ウォーキング"
        val old="$title|参加日：２０２６/１２/０２|$due"
        fun key(label:String)=RewardClaimPolicy.cardKey(title,RewardClaimPolicy.participation(label)!!,due)
        val a=key("参加日時:2026/12/2 7:01")
        val same=key("参加日時：２０２６/１２/０２ ０７：０１")
        val otherTime=key("参加日時：2026/12/2 07:02")
        val otherDay=key("参加日時：2026/12/3 07:01")
        assertEquals(a,same)
        assertTrue(RewardClaimPolicy.mayBeSameCard(old,a));assertFalse(RewardClaimPolicy.mayBeSameCard(old,otherDay))
        assertFalse(RewardClaimPolicy.mayBeSameCard(a,otherTime))
        assertNull(RewardClaimPolicy.nativeParticipation(listOf("参加日時：2026/12/2 7:01","参加日時：2026/12/2 7:02")))
        assertEquals(RewardClaimPolicy.participation("参加日時：2026/12/2 7:01"),
            RewardClaimPolicy.nativeParticipation(listOf("参加日：2026/12/2","参加日時：2026/12/2 7:01")))
    }

    @Test fun aRealChoiceEventMustFollowTheSameRunOwnedDetailOpen(){
        val time=1_000L;val before=7L
        fun event(at:Long=time+1,window:Int=33,seq:Long=before+1,pkg:String=StartupPolicy.ANA)=
            ForegroundActivityEvent("androidx.activity.ComponentDialog",pkg,window,seq,at)
        fun eligible(e:ForegroundActivityEvent?)=RewardClaimPolicy.choiceFollowsOwnedOpen(before,time,e,33,time+500)
        assertTrue(eligible(event()));assertFalse(eligible(event(at=time)));assertFalse(eligible(event(window=32)))
        assertFalse(eligible(event(seq=before)));assertFalse(eligible(event(pkg="com.android.vending")));assertFalse(eligible(null))
    }

    @Test fun aCardWithAnUnknownOfferAtMidnightRemainsSealedOnlyWhileInRange(){
        val day=java.time.LocalDate.parse("2026-12-11")
        val next=day.plusDays(1);val due=day.plusDays(3)
        val joined=RewardClaimPolicy.participation("参加日時：2026/12/2 08:00")!!
        val one=RewardClaimPolicy.cardKey("同カード",joined,due)
        val other=RewardClaimPolicy.cardKey("別カード",joined,due)
        val raw=RewardClaimPolicy.unresolvedAdDispatch(listOf(one to "PLAIN_DISPATCHED",one to "FAILED"))
        val review=listOf(day to raw,next to emptySet())
        assertEquals(setOf(one),RewardClaimPolicy.pendingAcrossDays(review,next,RewardRange.WEEK))
        assertFalse(RewardClaimPolicy.mayBeSameCard(one,other))
        assertEquals(emptySet<String>(),RewardClaimPolicy.pendingAcrossDays(review,next,RewardRange.TODAY))
        assertEquals(emptySet<String>(),RewardClaimPolicy.pendingAcrossDays(review,due.plusDays(1),RewardRange.ALL))
        // Earlier unknown can still produce an opaque native acknowledgement; no expiry or arbitrary age grants ownership.
        assertEquals(setOf(one),RewardClaimPolicy.possibleSceneOrigins(review,due.plusDays(1)))
        val originallyDue=RewardClaimPolicy.cardKey("昨日期限",joined,day)
        val heldAtMidnight=listOf(day to setOf(originallyDue))
        assertEquals(emptySet<String>(),RewardClaimPolicy.pendingAcrossDays(heldAtMidnight,next,RewardRange.ALL))
        assertEquals(setOf(originallyDue),RewardClaimPolicy.possibleSceneOrigins(heldAtMidnight,next))
        assertEquals(emptySet<String>(),RewardClaimPolicy.pendingAcrossDays(listOf(next to raw),day,RewardRange.ALL))
        assertTrue(RewardClaimPolicy.unresolvedAdDispatch(listOf(one to "PLAIN_INPUT_NOT_SENT"),raw).isEmpty())
        assertTrue(RewardClaimPolicy.unresolvedAdDispatch(listOf(one to "CLAIMED_PLAIN"),raw).isEmpty())
    }

    @Test fun unresolvedRewardAdDispatchIsHeld(){
        val items=listOf("A" to "AD_DISPATCHED","A" to "CLAIMED_AD","B" to "AD_DISPATCHED","C" to "AD_DISPATCHED","C" to "AD_NOT_CONFIRMED","D" to "AD_DISPATCHED")
        assertEquals(setOf("B","C","D"),RewardClaimPolicy.unresolvedAdDispatch(items))
        // Seeing the same choice or restarting the app never settles an entered watch.
        assertEquals(setOf("B","C","D"),RewardClaimPolicy.unresolvedAdDispatch(items+listOf("B" to "FAILED","D" to "AD_STUCK_RESTARTED")))
        assertEquals(setOf("C"),RewardClaimPolicy.unresolvedAdDispatch(emptyList(),setOf("C"))) // log rollover, not credit
        assertTrue(RewardClaimPolicy.unresolvedAdDispatch(listOf("C" to "CLAIMED_AD"),setOf("C")).isEmpty())
        assertTrue(RewardClaimPolicy.unresolvedAdDispatch(listOf("N" to "AD_DISPATCHED","N" to "AD_INPUT_NOT_SENT")).isEmpty())
        assertTrue(RewardClaimPolicy.unresolvedAdDispatch(emptyList()).isEmpty())
        // A later outcome for the same card resolves it; a later dispatch reopens the question.
        assertEquals(setOf("A"),RewardClaimPolicy.unresolvedAdDispatch(listOf("A" to "FAILED","A" to "AD_DISPATCHED")))
    }
}
