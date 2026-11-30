package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

/**
 * H14 review round 3 (synthetic state and local simulated ports only; no device, no real app, no account).
 * The press tests drive CheckinPressPolicy.press, the function CheckinController.reserveAndClick and the darts entry call
 * on the device, so the wiring itself (not a copy of it) runs here.
 */
class H14Round3DefensiveTest {
    private fun l(t:String,left:Int,top:Int,right:Int,bottom:Int)=CheckinLine(t,left,top,right,bottom)

    // ---- simulated persistent store, same rules as CheckinStore.reserve/submitted (one write per commit) ----
    private class Store {
        val rows=mutableMapOf<String,Map<String,Any>>();var failCommit=false;var failSubmitted=false;var commits=0
        fun reserve(task:String,run:String):Boolean{
            val r=rows[task];val st=(r?.get("state") as String?)?.let{CheckinState.valueOf(it)}
            if(!CheckinReceiptPolicy.maySubmit(st,r?.get("reserved")==true))return false
            val next=(r?:emptyMap())+("state" to "RUNNING")+CheckinReservation.entryFields(run)
            check(!failCommit){"commit_failed"};rows[task]=next;commits++;return true
        }
        fun submitted(task:String):Boolean{
            val r=rows[task]?:return false
            if(failSubmitted||r["reserved"]!=true||r["phase"]!="ENTRY_RESERVED")return false
            rows[task]=r+("phase" to "START_SUBMITTED");commits++;return true
        }
        /** CheckinStore.recover: a RUNNING row of a dead process becomes UNCONFIRMED; nothing else changes. */
        fun recover(){for((k,v) in rows.toMap())if(v["state"]=="RUNNING")rows[k]=v+("state" to "UNCONFIRMED")}
        fun reserved(task:String)=rows[task]?.get("reserved")==true
    }
    /** Simulated CheckinUi.click: foreground and pixel check, then the pre-dispatch step, then the tap. */
    private class ClickPort(val foreground:Boolean=true,val stable:Boolean=true,val tapWithoutGate:Boolean=false){
        var taps=0
        suspend fun click(before:suspend()->Boolean):Boolean{
            if(tapWithoutGate){taps++;return true}
            if(!foreground||!stable)return false
            if(!before())return false
            taps++;return true
        }
    }
    private fun press(s:Store,p:ClickPort,task:String="claim",age:Long=800,run:String="R1",log:MutableList<String> = mutableListOf())=runBlocking{
        CheckinPressPolicy.press(task,{g->p.click(g)},{age},{s.reserve(task,run)},{s.submitted(task)},{s.reserved(task)},{log.add(it)})
    }

    // ---- R3-A wiring: the device's own press function, against a simulated port ----
    @Test fun wiredPressSendsOnceWritesReservationAndSubmittedTogether(){
        val s=Store();val p=ClickPort();val log=mutableListOf<String>()
        val r=press(s,p,log=log)
        assertTrue(r.sent);assertEquals(CheckinPressGate.DISPATCH,r.gate);assertNull(r.stop("claim_button_changed"))
        assertEquals(1,p.taps);assertTrue(log.isEmpty())
        assertEquals(mapOf("state" to "RUNNING","reserved" to true,"phase" to "START_SUBMITTED","entryRunId" to "R1"),s.rows["claim"])
    }
    @Test fun everyRefusalIsNamedSendsNothingAndStopsTheTask(){
        // Pixels moved (N1): click refuses before the gate, nothing reserved.
        run{val s=Store();val p=ClickPort(stable=false);val log=mutableListOf<String>()
            val r=press(s,p,log=log);assertFalse(r.sent);assertNull(r.gate);assertEquals("claim_button_changed",r.stop("claim_button_changed"))
            assertEquals(0,p.taps);assertFalse(s.reserved("claim"))
            assertEquals(listOf("CHECKIN_DISPATCH_SKIPPED task=claim reason=foreground_or_pixels_changed_before_gate reserved=false"),log)}
        // Another app in front: same, nothing reserved.
        run{val s=Store();val p=ClickPort(foreground=false);val r=press(s,p);assertFalse(r.sent);assertEquals(0,p.taps);assertFalse(s.reserved("claim"))}
        // Stale evidence: gate refuses before the reservation.
        run{val s=Store();val p=ClickPort();val log=mutableListOf<String>()
            val r=press(s,p,age=CheckinPressPolicy.MAX_FRAME_AGE_MS+1,log=log)
            assertEquals(CheckinPressGate.STALE_FRAME,r.gate);assertEquals(0,p.taps);assertFalse(s.reserved("claim"))
            assertTrue(log.single().contains("reason=stale_frame reserved=false"))}
        // Submitted mark fails: no tap, reservation kept (unknown-but-unsent), its own stop reason.
        run{val s=Store().apply{failSubmitted=true};val p=ClickPort();val log=mutableListOf<String>()
            val r=press(s,p,log=log)
            assertEquals(CheckinPressGate.SUBMIT_MARK_FAILED,r.gate);assertEquals("submitted_mark_failed_not_sent",r.stop("x"));assertEquals(0,p.taps)
            assertTrue(s.reserved("claim"));assertEquals("ENTRY_RESERVED",s.rows["claim"]!!["phase"])
            assertTrue(log.single().endsWith("reason=submit_mark_failed reserved=true"))}
    }
    @Test fun noSamePressAfterRetryRestartOrProcessDeath(){
        val s=Store()
        assertTrue(press(s,ClickPort(),run="R1").sent)
        s.recover() // process died after the tap: RUNNING -> UNCONFIRMED, reservation kept
        assertEquals("UNCONFIRMED",s.rows["claim"]!!["state"])
        for(run in listOf("R2_retry","R3_restart","R4_manual")){
            val p=ClickPort();val r=press(s,p,run=run)
            assertFalse(r.sent);assertEquals(CheckinPressGate.ALREADY_RESERVED,r.gate);assertEquals("already_reserved",r.stop("x"));assertEquals(0,p.taps)
        }
        // A reservation whose submitted mark failed is just as final for the day.
        val t=Store().apply{failSubmitted=true};press(t,ClickPort());t.failSubmitted=false;t.recover()
        val again=ClickPort();assertFalse(press(t,again,run="R2").sent);assertEquals(0,again.taps)
    }
    @Test fun aFailedCommitStopsBeforeAnyTapAndLeavesNoHalfReservation(){
        val s=Store().apply{failCommit=true};val p=ClickPort()
        val e=runCatching{press(s,p)}.exceptionOrNull()
        assertTrue(e is IllegalStateException);assertEquals("commit_failed",e!!.message)
        assertEquals(0,p.taps);assertNull(s.rows["claim"]);assertEquals(0,s.commits)
        // The single commit carries reserved, phase and run together: there is no reserved row without its phase.
        assertEquals(listOf("reserved","phase","entryRunId"),CheckinReservation.entryFields("R").keys.toList())
    }
    @Test fun aPortThatTapsWithoutTheGateIsAWiringFaultNotAPress(){
        val s=Store();val p=ClickPort(tapWithoutGate=true)
        val e=runCatching{press(s,p)}.exceptionOrNull()
        assertEquals("press_sent_without_gate",e?.message)
    }
    @Test fun dartsEntryReviewNavigatesWithoutANewReservation(){
        // The darts entry (navigation only; START has its own phase guard) passes reserve={reviewing||...}, submitted={true}.
        val s=Store();s.reserve("darts","R1")
        fun entry(p:ClickPort,reviewing:Boolean)=runBlocking{CheckinPressPolicy.press("darts_entry",{g->p.click(g)},{500},
            {reviewing||s.reserve("darts","R2")},{true},{s.reserved("darts")},{})}
        val p=ClickPort()
        val r=entry(p,reviewing=true)
        assertTrue(r.sent);assertEquals("R1",s.rows["darts"]!!["entryRunId"])
        val q=ClickPort()
        val n=entry(q,reviewing=false)
        assertEquals("darts_already_reserved",n.stop("x","darts_already_reserved"));assertEquals(0,q.taps)
    }

    // ---- R3-A: ambiguous targets ----
    @Test fun aPressTargetIsExactlyOneLineOrOneControl(){
        val a=l("そこまでにする",100,900,300,940)
        assertEquals(a,CheckinTargetPolicy.line(listOf(a,l("次へ",400,900,500,940))){it.text.contains("そこまで")})
        assertNull(CheckinTargetPolicy.line(listOf(a,l("そこまでにする",100,1200,300,1240))){it.text.contains("そこまで")})
        assertNull(CheckinTargetPolicy.line(emptyList()){true})
        // Image inside its own Button (same place) is one control; two places are two controls.
        val start=l("start",300,1200,420,1260)
        assertEquals(start,CheckinTargetPolicy.control(listOf(start,l("start",305,1205,415,1255))))
        assertNull(CheckinTargetPolicy.control(listOf(start,l("start",300,400,420,460))))
        assertNull(CheckinTargetPolicy.control(emptyList()))
    }
    @Test fun rewardSheetControlsAndCardIdentitiesMustBeUnique(){
        assertTrue(RewardClaimPolicy.ambiguousControls(mapOf("button_receive" to 1)).isEmpty())
        assertEquals(listOf("button_reward_ad"),RewardClaimPolicy.ambiguousControls(mapOf("button_reward_ad" to 2,"button_reward" to 1)))
        assertTrue(RewardClaimPolicy.ambiguousControls(mapOf("button_reward_ad" to 0,"button_reward" to 1)).isEmpty())
        assertEquals(setOf("A|p|2026-11-24"),RewardClaimPolicy.ambiguousKeys(listOf("A|p|2026-11-24","B|p|2026-11-24","A|p|2026-11-24")))
        assertTrue(RewardClaimPolicy.ambiguousKeys(listOf("A","B")).isEmpty())
    }

    // ---- R3-C: no success or completion without this item's own, new confirmation ----
    private val streak=l("14日間連続チェックインで獲",66,745,460,780)
    private val streakReceive=l("受け取る",522,752,625,790)
    private val streakDone=l("明日チェックインしてP2,880を獲得",100,975,620,1015)
    private val receipt=listOf(l("おめでとうございます!獲",140,500,585,545),l("得しました:",250,545,450,590),l("P 1,440",235,610,485,675))
    @Test fun checkinAfterTapNeedsANewOwnedReceiptOrOneCardTurnedDone(){
        val before=listOf(streak,streakReceive)
        assertEquals(TikTokCheckinPolicy.CHECKIN_RECEIPT,TikTokCheckinPolicy.checkinAfterTap(before,receipt)?.reason)
        assertEquals(TikTokCheckinPolicy.CHECKIN_CARD_DONE,TikTokCheckinPolicy.checkinAfterTap(before,listOf(streak,streakDone))?.reason)
        // Already on screen before the tap: not this tap's receipt.
        assertNull(TikTokCheckinPolicy.checkinAfterTap(before+receipt,before+receipt))
        assertNull(TikTokCheckinPolicy.checkinAfterTap(listOf(streak,streakDone),listOf(streak,streakDone)))
        // Two 14-day cards: whose done state it is is unknown.
        assertNull(TikTokCheckinPolicy.checkinAfterTap(before,listOf(streak,streakDone,l("14日間連",66,1300,200,1335))))
        // おめでとう in one place and the claimed claim card's 獲得しました elsewhere are not one receipt.
        val scattered=listOf(l("おめでとう",250,300,470,340),l("今日の報酬を受け取る",60,425,465,475),l("報酬 830",155,520,325,560),l("獲得しました",270,630,450,670))
        assertFalse(TikTokCheckinPolicy.checkinReceipt(scattered))
        assertNull(TikTokCheckinPolicy.checkinAfterTap(before,scattered))
        assertTrue(TikTokCheckinPolicy.checkinReceipt(receipt))
    }
    private val claimT=l("今日の報酬を受け取ろう",66,1203,395,1238)
    private val claimR=l("受け取る",522,1210,625,1248)
    private val claimedMark=l("受け取り済み",500,1210,650,1248)
    @Test fun claimedStateCountsOnlyNewAndOnAOneCardPage(){
        assertTrue(TikTokCheckinPolicy.claimAfterTap(listOf(claimT,claimR),listOf(claimT,claimedMark))!!.confirmed)
        // Claimed already before the tap (stale state): nothing recorded from it.
        assertNull(TikTokCheckinPolicy.claimAfterTap(listOf(claimT,claimedMark),listOf(claimT,claimedMark)))
        // Two claim cards: claimed state unknown, so neither ALREADY_DONE nor a receipt.
        val two=listOf(claimT,claimedMark,l("今日の報酬を受け取る",60,425,465,475),l("獲得しました",270,520,450,560))
        assertFalse(TikTokCheckinPolicy.claimClaimed(two))
        assertNull(TikTokCheckinPolicy.claimAfterTap(listOf(claimT,claimR),two))
        // Title covered: exactly one 報酬 line still anchors one card; two do not.
        val covered=listOf(l("報酬 607",153,1241,330,1280),l("獲得しました",284,1351,436,1390))
        assertTrue(TikTokCheckinPolicy.claimClaimed(covered))
        assertFalse(TikTokCheckinPolicy.claimClaimed(covered+l("報酬 600",153,600,330,640)))
    }
    @Test fun unlockNeedsItsOwnNewText(){
        val popup=l("報酬が明日再度受け取りに来てください!",90,415,630,500)
        assertNull("a reminder button alone belongs to no particular popup",TikTokCheckinPolicy.unlockAfterTap(emptyList(),listOf(l("リマインドする",255,940,465,985))))
        assertTrue(TikTokCheckinPolicy.unlockAfterTap(emptyList(),listOf(popup))!!.confirmed)
        assertNull("the same popup before the tap is not this tap's receipt",TikTokCheckinPolicy.unlockAfterTap(listOf(popup),listOf(popup)))
        val done=l("明日受け取りに来てください",160,820,550,860)
        // Already there before the tap: never a success; the card's done look is kept as UNCONFIRMED (no receipt of this tap).
        val stale=TikTokCheckinPolicy.unlockAfterTap(listOf(done),listOf(done))!!
        assertFalse(stale.confirmed);assertEquals("unlock_button_gone_no_official_receipt",stale.reason)
    }
    @Test fun inferredAbsenceIsNotCalledOfficialOrDone(){
        // The controller records these UNCONFIRMED (待核对); their reasons no longer claim an official state.
        assertFalse(TikTokCheckinPolicy.UNLOCK_NOT_OFFERED.startsWith("official"))
        assertFalse(TikTokCheckinPolicy.CLAIM_ABSENT.startsWith("official"))
        assertNotEquals(TikTokCheckinPolicy.UNLOCK_NOT_OFFERED,TikTokCheckinPolicy.CLAIM_ABSENT)
    }
    @Test fun rewardReceiptIsOnlyTheCardsOwnSheet(){
        val d=LocalDate.of(2026,11,24)
        assertTrue(RewardClaimPolicy.ownedReceipt("報酬受け取り済み","動物園 ","受取期限：2026/11/24","動物園",d))
        assertFalse("another card's sheet",RewardClaimPolicy.ownedReceipt("報酬受け取り済み","水族館","受取期限：2026/11/24","動物園",d))
        assertFalse("another deadline",RewardClaimPolicy.ownedReceipt("報酬受け取り済み","動物園","受取期限：2026/11/25","動物園",d))
        assertFalse("no deadline read",RewardClaimPolicy.ownedReceipt("報酬受け取り済み","動物園",null,"動物園",d))
        assertFalse("not claimed",RewardClaimPolicy.ownedReceipt("11/24まで報酬を受け取りましょう！","動物園","受取期限：2026/11/24","動物園",d))
        assertFalse(RewardClaimPolicy.ownedReceipt(null,"動物園","受取期限：2026/11/24","動物園",d))
    }
}
