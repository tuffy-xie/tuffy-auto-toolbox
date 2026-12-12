package com.anapocket.auto

import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class FixedSweepLoginRefreshTest {
    private val today=FixedSweepPlan.Rail.TODAY
    private val day="2026-12-12"
    private val started=FixedSweepPlan.at(LocalDate.parse(day),30)
    private val fx="FX11111111-2222-3333-4444-555555555555"
    private val original="RT12345678-1234-1234-1234-123456789012"
    private fun pending()=JSONObject().put("date",day).put("runId",original).put("startedAt",started)
        .put("state","UNCONFIRMED").put("dispatchPhase","DISPATCHED").put("adDepartureObserved",true)
        .put("completed",false).put("rewardConfirmed",false)
    private fun confirmed()=pending().put("state","REWARD_CONFIRMED").put("completed",true)
        .put("rewardConfirmed",true).put("historyCheckedAt",started+60000).put("historyPoints",20)
        .put("evidence",LoginHistoryPolicy.SOURCE)

    private fun facts(row:JSONObject=pending()):FixedSweepEvidence.Facts {
        val attempt=FixedSweepEvidence.historyAttempt(day,row)
        return FixedSweepEvidence.Facts(false,attempt!=null,true,FixedSweepEvidence.goodLogin(day,row),
            listOf(Cat.WALK),"source_flags",attempt)
    }

    @Test fun sameFxCanUseTheOriginalLoginOnlyAfterHistoryAndDurableReadback() {
        val f=facts()
        val card=ChallengeCard(Cat.WALK,"walk",5000,"walk")
        assertFalse(FixedPlainGuard.blockKey(null,day,card))
        assertTrue(FixedPlainPolicy.permits(FixedPlainPolicy.Before(day,card.key,19,null,7,true,true,
            false,1,"参加する",false,false)))
        assertTrue(f.historyEligible)
        assertFalse(f.loginDone&&f.adsDone) // the old branch never saw the successful reconciliation
        var reads=0
        assertTrue(f.permitsPlainJoin(today,day,true,{true},{requested->
            assertEquals(day,requested);reads++;confirmed()
        },{error("daily quota already met")}))
        assertEquals(1,reads)
        assertFalse(f.loginDone) // no mutation of the initial snapshot or shared completion state
        assertFalse(f.complete)
    }

    @Test fun absentPromptWrongRailAndFailedLookupCannotRefresh() {
        val absent=facts(pending().put("state","NOT_PRESENT"))
        assertFalse(absent.historyEligible)
        val f=facts()
        for((source,rail,ok) in listOf(Triple(absent,today,true),Triple(f,today,false),
            Triple(f,FixedSweepPlan.Rail.TOMORROW,true),Triple(f.copy(originalLogin=null),today,true))) {
            assertFalse(source.permitsPlainJoin(rail,day,ok,{true},{throw AssertionError("no eligible refresh")},{false}))
        }
    }

    @Test fun missingStaleUnrelatedOrMalformedReceiptDoesNotPromote() {
        val f=facts()
        for(row in listOf(null,pending(),confirmed().put("date","2026-12-13"),
            confirmed().put("runId",fx),confirmed().put("startedAt",started+1),
            confirmed().put("historyCheckedAt",started+86400000L),confirmed().put("historyPoints",0),
            confirmed().put("completed",false),confirmed().put("rewardConfirmed",false),
            confirmed().put("dispatchPhase","RESERVED"),confirmed().put("evidence","unverified"))) {
            assertFalse(f.permitsPlainJoin(today,day,true,{true},{row},{false}))
        }
        assertFalse(f.permitsPlainJoin(today,day,true,{true},{throw java.io.IOException()},{false}))
        assertThrows(CancellationException::class.java){
            f.permitsPlainJoin(today,day,true,{true},{throw CancellationException()},{false})
        }
    }

    @Test fun losingTheOwnerBeforeOrDuringReadFailsClosedAndNoPositiveIsCached() {
        val f=facts()
        var owner=fx
        assertTrue(f.permitsPlainJoin(today,day,true,{owner==fx},{confirmed()},{false}))
        assertFalse(f.permitsPlainJoin(today,day,true,{owner==fx},{null},{false}))
        assertFalse(f.permitsPlainJoin(today,day,true,{owner==fx},{owner="replacement";confirmed()},{false}))
        assertFalse(f.permitsPlainJoin(today,day,true,{owner==fx},{throw AssertionError("lost owner")},{false}))
        owner=fx
        assertFalse(f.copy(adsDone=false).permitsPlainJoin(today,day,true,{owner==fx},{confirmed()},{
            owner="replacement";true
        }))
    }

    @Test fun earlyConfirmedPathAndIndependentAdGateAreUnchanged() {
        val done=facts(confirmed())
        assertTrue(done.permitsPlainJoin(today,day,false,{error("no refresh")},{throw AssertionError("no read")},{false}))
        for(f in listOf(done,facts())) {
            val waiting=f.copy(adsDone=false)
            for(allowed in listOf(false,true))
                assertEquals(allowed,waiting.permitsPlainJoin(today,day,true,{true},{confirmed()},{allowed}))
        }
    }
}
