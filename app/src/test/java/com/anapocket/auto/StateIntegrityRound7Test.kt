package com.anapocket.auto

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/**
 * Codex review of B7/A7 (608bdee), local synthetic states only: an undated, unverified, uncommitted or stopped state is
 * never reported as done.
 */
class StateIntegrityRound7Test {
    private val date="2026-12-06"
    private val today="2026/12/6まで"
    private val tomorrow="2026/12/7まで"
    private val t="自転車で5km移動しよう！"
    private fun read(vararg e:NativeCardText)=TodayColumnFilter.read(e.toList(),date,Cat.BIKE,5000)
    private fun names(vararg e:NativeCardText)=e.map{Dist.normalize(it.title).trim()}

    /** Codex B7 (2): card A cut (no deadline), the scroll skips it, a same-title today card B is placed frames later: not A. */
    @Test fun aPlacementSeveralFramesLaterDoesNotClearTheCutCard(){
        val cut=NativeCardText(t,null);val whole=NativeCardText(t,today);val other=NativeCardText("自転車で3km移動しよう！",today)
        val tr=ScanInstanceTrace()
        tr.frame(0,read(cut),names(cut));tr.frame(1,read(other),names(other));tr.frame(2,read(other),names(other));tr.frame(3,read(whole),names(whole))
        assertEquals(listOf(t),tr.stillUnclear())
        // Read again in the very next frame (overlapping scroll step): the same card, cleared.
        val tr2=ScanInstanceTrace()
        tr2.frame(0,read(cut),names(cut));tr2.frame(1,read(whole),names(whole))
        assertTrue(tr2.stillUnclear().isEmpty())
    }

    /** Codex B7 (2): tomorrow's twin read in the band while today's card sits below it: the title is not "read". */
    @Test fun aBandReadOfATwinNeverAccountsForTheNodeOutsideTheBand(){
        val twin=NativeCardText(t,tomorrow);val whole=NativeCardText(t,today)
        val tr=ScanInstanceTrace()
        tr.frame(0,read(twin),names(twin),names(twin,whole))
        assertEquals(listOf(t),tr.stillUnclear())
        // A later frame reads both nodes of the title in the band at once: accounted for (no longer never-read).
        val tr2=ScanInstanceTrace()
        tr2.frame(0,read(twin),names(twin),names(twin,whole));tr2.frame(1,read(twin,whole),names(twin,whole))
        assertFalse(tr2.neverRead{true}.contains(t))
        // A later frame reading only one of them again settles nothing.
        val tr3=ScanInstanceTrace()
        tr3.frame(0,read(twin),names(twin),names(twin,whole));tr3.frame(1,read(whole),names(whole))
        assertTrue(tr3.neverRead{true}.contains(t))
    }

    /** Codex B7 (4): a FULL status is reusable only once the same run committed it after the coverage. */
    @Test fun onlyACommittedRunIsAFullSweep(){
        val row=JSONObject().put("sweep","FULL").put("runId","r2").put("state","COMPLETED")
        assertFalse(ChallengeScanStore.fullSweep(row))
        row.put("committedRun","r1");assertFalse(ChallengeScanStore.fullSweep(row))
        row.put("committedRun","r2");assertTrue(ChallengeScanStore.fullSweep(row))
    }

    /** Codex B7: a stop or a date change after the sequence (badge video) never leaves a saved DONE. */
    @Test fun theDayIsDecidedAgainRightBeforeItIsSaved(){
        val done=RoutineOutcome("DONE","今日流程已处理",emptyMap())
        assertEquals("STOPPED",RoutineFinalPolicy.settle(done,true,true).state)
        assertEquals("BLOCKED",RoutineFinalPolicy.settle(done,false,false).state)
        assertEquals("DONE",RoutineFinalPolicy.settle(done,false,true).state)
        assertEquals("STOPPED",RoutineFinalPolicy.settle(done.copy(state="PARTIALLY_COMPLETED"),true,true).state)
        assertEquals("BLOCKED",RoutineFinalPolicy.settle(done.copy(state="BLOCKED"),true,true).state)
    }

    /** Codex B7 (3): an unplaced title carried as absent stays structural (never closed by a same-key ledger proof). */
    @Test fun aCarriedUnplacedTitleStaysStructural(){
        val carried=JSONObject().put("key","BIKE|"+t).put("cat","BIKE").put("outcome","UNCERTAIN").put("reason","column_recheck_not_placed_absent_unverified")
        assertTrue(PreviousPendingPolicy.structural(carried))
        val plain=JSONObject().put("key","BIKE|"+t).put("cat","BIKE").put("outcome","UNCERTAIN").put("reason","absent_from_fresh_joinable_list_state_unverified")
        assertFalse(PreviousPendingPolicy.structural(plain))
    }

    /** Codex B7: tomorrow's otherwise eligible card with an unread period is 待核実, not another day; the evening is not done. */
    @Test fun anUnreadPeriodIsNeverAnotherDay(){
        val s=AppSettings(anaMode="BOTH",catEnabled=Cat.values().associate{it.name to true},catKm=Cat.values().associate{it.name to 5})
        val target="2026-12-07"
        val walk="徒歩で2km移動しよう！"
        val unread=TomorrowCard(Cat.WALK,walk,null)
        assertEquals(TomorrowKind.PERIOD_UNREAD,TomorrowReservePolicy.list(unread,target,s).kind)
        assertEquals(TomorrowKind.WRONG_DAY,TomorrowReservePolicy.list(TomorrowCard(Cat.WALK,walk,"2026/12/6まで"),target,s).kind)
        assertEquals(TomorrowKind.NOT_REGULAR,TomorrowReservePolicy.list(TomorrowCard(Cat.WALK,"ONEコラボ記念！1週間で徒歩7km移動しよう！",null),target,s).kind)
        val sum=TomorrowSummary(true,target,listOf(TomorrowPage(Cat.WALK,"PARTIAL")),
            listOf(TomorrowOutcome(unread,TomorrowReservePolicy.identity(unread),"PERIOD_UNREAD","period_unread")))
        assertFalse(sum.complete)
        val locked=TomorrowSummary(true,target,listOf(TomorrowPage(Cat.WALK,"PERIOD_UNREAD")),emptyList())
        assertFalse(locked.complete)
    }
}
