package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class RecoveryNavigationBoundaryTest {
    /** 12/06 01:54 CAR 80km Boost 3: 「広告表示に失敗しました」, no ad window, restart, ANA's interrupted-Boost prompt. */
    private fun loadFailed(state:String="FAILED",reason:String="official_error_dialog",
        trigger:String="official_ad_display_failed_restart_requested",phase:String="DISPATCHED",initial:Boolean=false,confirmed:Boolean=false)=
        ChallengeRecoveryPolicy.recordedLoadFailure(state,reason,trigger,phase,initial,confirmed)
    @Test fun recordedLoadFailureIsOnlyTheOfficialDisplayFailureAfterItsOwnRestartRequest(){
        assertTrue(loadFailed())
        assertFalse(loadFailed(state="UNCONFIRMED"));assertFalse(loadFailed(state="AD_PLAYING"))
        assertFalse(loadFailed(reason="ad_timeout_95s"));assertFalse(loadFailed(reason="completion_not_confirmed"))
        assertFalse(loadFailed(trigger="opaque_canvas_timeout"));assertFalse(loadFailed(trigger=""))
        assertFalse(loadFailed(phase="RESERVED"));assertFalse(loadFailed(phase=""))
        assertFalse(loadFailed(initial=true));assertFalse(loadFailed(confirmed=true))
    }
    @Test fun loadFailureRestartAllowsOneResumeRequestForTheRemovedTaskOnly(){
        fun r(rec:Boolean=true,stage:String="REMOVE_ONLY_OBSERVED_ANA_TASK",same:Boolean=true,req:Int=0,removed:Boolean=true)=
            ChallengeRecoveryPolicy.loadFailureRestart(rec,stage,same,req,removed)
        assertTrue(r())
        assertFalse(r(rec=false));assertFalse(r(stage=""));assertFalse(r(stage="OFFICIAL_RESUME_OBSERVED"))
        assertFalse(r(stage="REMOVED_AND_RELAUNCHED_REVIEW_REQUIRED"));assertFalse(r(same=false));assertFalse(r(req=1))
        // The stage is written before the swipe: without the confirmed removal it proves nothing.
        assertFalse(r(removed=false))
    }
    @Test fun removalBelongsToItsOwnRecoveryWindowOnly(){
        // 12/06 01:54: recovery started 1796489647264, removal evidence 1796489650774.
        assertTrue(ChallengeRecoveryPolicy.removalWithin(1796489647264,1796489650774))
        assertTrue(ChallengeRecoveryPolicy.removalWithin(1000,61000))
        assertFalse(ChallengeRecoveryPolicy.removalWithin(1000,61001))
        // 01:47 removal of an earlier card's recovery, before this one started.
        assertFalse(ChallengeRecoveryPolicy.removalWithin(1796489647264,1796489236439))
        assertFalse(ChallengeRecoveryPolicy.removalWithin(0,5));assertFalse(ChallengeRecoveryPolicy.removalWithin(1000,999))
    }
    @Test fun usedLoadFailureRequestMayOnlyBeReadFromTheOfficialPanel(){
        assertTrue(ChallengeRecoveryPolicy.loadFailureAwaitingPanel(true,true,1))
        assertFalse(ChallengeRecoveryPolicy.loadFailureAwaitingPanel(true,true,0))
        assertFalse(ChallengeRecoveryPolicy.loadFailureAwaitingPanel(true,true,2))
        assertFalse(ChallengeRecoveryPolicy.loadFailureAwaitingPanel(false,true,1))
        assertFalse(ChallengeRecoveryPolicy.loadFailureAwaitingPanel(true,false,1))
        fun settle(waiting:Boolean,ad:String="FAILED",surface:Boolean=false,outcome:String?="NO_GAIN",prior:Boolean=false,
            task:String="UNCONFIRMED",index:Int=3,pending:Int=1)=ChallengeRecoveryPolicy.panelMaySettle(task,ad,"official_error_dialog",
            false,false,index,3,pending,true,true,"DISPATCHED",surface,prior,outcome,waiting)
        assertFalse(settle(false)) // a2ef11e: the used request left the FAILED attempt unsettled.
        assertTrue(settle(true));assertTrue(settle(true,outcome="ADVANCED"))
        assertFalse(settle(true,surface=true));assertFalse(settle(true,outcome=null));assertFalse(settle(true,prior=true))
        assertFalse(settle(true,ad="UNCONFIRMED"));assertFalse(settle(true,task="JOINED"));assertFalse(settle(true,index=2))
        assertFalse(settle(true,pending=2))
    }
    /** 12/06 02:30 user rule: up to five 「再開する」 taps per interrupted attempt, then close or move on. */
    @Test fun resumeTapLimitIsFiveThenSetAside(){
        assertEquals(5,ChallengeRecoveryPolicy.RESUME_TAP_LIMIT)
        (0..4).forEach{assertTrue("tap ${it+1}",ChallengeRecoveryPolicy.mayTapResume(it))}
        assertFalse(ChallengeRecoveryPolicy.mayTapResume(5));assertFalse(ChallengeRecoveryPolicy.mayTapResume(6))
        assertFalse(ChallengeRecoveryPolicy.mayTapResume(-1))
        (1..5).forEach{assertTrue(ChallengeRecoveryPolicy.resumedAwaitingPanel(it,false))}
        assertFalse(ChallengeRecoveryPolicy.resumedAwaitingPanel(0,false))
        assertFalse(ChallengeRecoveryPolicy.resumedAwaitingPanel(3,true))
        assertFalse(ChallengeRecoveryPolicy.resumedAwaitingPanel(6,false))
        assertTrue(ChallengeRecoveryPolicy.resumeCloseLabel("やめる"));assertTrue(ChallengeRecoveryPolicy.resumeCloseLabel(" キャンセル "))
        assertFalse(ChallengeRecoveryPolicy.resumeCloseLabel("再開する"));assertFalse(ChallengeRecoveryPolicy.resumeCloseLabel(""))
    }
    @Test fun closeRecognitionThenStallProbeHonoursApiGapAndPersistsOnlyUnknown()=runBlocking{
        var time=0L;var lastImage=0L;var proof="";var probes=0;var tooSoon=0;var receipt=false
        val port=object:AdInteractionPort{
            override fun now()=time
            override fun stopped()=false
            override suspend fun pause(ms:Long){time+=ms}
            override suspend fun frame():AdFrame{lastImage=time;return AdFrame(true,false,adSurface=true)}
            override suspend fun close()=false
            override suspend fun dismissReceipt(){fail("unknown is not a receipt")}
            override suspend fun state(state:AdState){}
            override suspend fun receiptObserved(frame:AdFrame,before:Int){receipt=true}
            override suspend fun stallProgressKey():String?{
                probes++;time+=OpaqueRecoveryPolicy.stallCaptureDelay(lastImage,time)
                if(time-lastImage<=333){tooSoon++;return null};return "same-window:static"
            }
            override suspend fun stallReviewed(quietMs:Long,key:String){assertTrue(quietMs>=30000);proof="CH-original|6|1793834260580|DISPATCHED|UNKNOWN"}
        }
        val r=AdInteraction(port).awaitReceipt(5)
        assertTrue(probes>0);assertEquals(0,tooSoon);assertFalse(receipt||r.reward||r.completed)
        assertEquals(AdState.UNCONFIRMED,r.state);assertTrue(time>=95000&&time<98000)
        assertEquals("CH-original|6|1793834260580|DISPATCHED|UNKNOWN",proof)
        assertEquals(0L,OpaqueRecoveryPolicy.stallCaptureDelay(0,95000))
        assertEquals(0L,OpaqueRecoveryPolicy.stallCaptureDelay(94000,95000))
    }
}
