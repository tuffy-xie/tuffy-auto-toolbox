package com.anapocket.auto

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class DailyAdPendingReceiptIncidentTest {
    private val base by lazy { File(requireNotNull(System.getProperty("b18j.ads.archive"))) }
    private data class Case(val path:String,val child:String,val index:Int,val before:Int,val day:String)
    private val cases = listOf(
        Case("cmd019-live-1797354317/terminal-rtbd3fa5fc-1797356728","AD41805e2c-1ca3-4003-9b67-6638754e0207",9,8,"2026-12-16"),
        Case("device-receipts-1797328456","ADc1738e32-a19e-4ada-b0f8-b95d9ac877fe",6,5,"2026-12-15"),
        Case("device-receipts-1797328456","AD8a26dcf6-79b1-43a1-8c71-b89385f8559e",11,10,"2026-12-15"),
        Case("device-receipts-1797329712","ADda094b92-6352-4d20-85a0-39d70acb0dd7",15,14,"2026-12-15")
    )
    private fun file(c:Case,suffix:String):File = File(base,c.path).walkTopDown()
        .single { it.name=="ad_"+c.child+"_"+suffix+".txt" }
    private fun pending(c:Case):AdAttempt {
        val header=file(c,c.index.toString()+"_result").useLines { it.first() }
        assertEquals("state=AdReceipt(state=UNCONFIRMED, completed=false, reward=true, after=-1, reason=completion_not_confirmed)",header)
        // Lease/dispatch below are replay inputs, not credentials or claims of durable device journal proof.
        return AdAttempt(c.child,c.day,c.index,1000,state=AdState.UNCONFIRMED,
            rewardConfirmed=true,finishedAt=2000,failureReason="completion_not_confirmed",officialBefore=c.before,
            dispatchPhase="DISPATCHED",adDepartureObserved=true)
    }
    @Test fun actualNineAndHistoricalSixElevenFifteenAreRewardSeenNotCountedNotLoadFailure(){
        for(c in cases){
            val a=pending(c)
            val actual=file(c,"counter_after_refresh").readText()
            assertTrue(actual.startsWith("state=officialBeforeRefresh="+c.before+";officialAfterRefresh="+c.before+";"))
            assertTrue(actual.contains("'"+c.before+"/25'"))
            assertTrue(OfficialLoadFailurePolicy.receiptUncounted(a))
            assertFalse(OfficialLoadFailurePolicy.failedLoad(a))
            assertFalse(OfficialLoadFailurePolicy.quietReturn(a))
            assertFalse(OfficialAdQuota.canReserve(c.before,c.before,true,false,listOf(a)))
            assertFalse(OfficialLoadFailurePolicy.canReserve(c.before,c.before,true,false,listOf(a),emptySet()))
            assertEquals("BLOCKED",DailyAdRoutineStage.state(false,false,"",a.failureReason,
                OfficialLoadFailurePolicy.routineAllowed(false,"",listOf(a),emptySet())))
        }
    }
    @Test fun onlySameBoundBoundedReviewMakesANewSlotWithoutReclassifyingOriginal(){
        val c=cases.first()
        val old=pending(c)
        val min=OfficialLoadFailurePolicy.UNCOUNTED_MIN_AGE_MS
        val rows=(1..8).map { k->old.copy(index=k,state=AdState.REWARD_CONFIRMED,completed=true,failureReason="") }+old
        fun review(now:String=c.day,elapsed:Long=min,authReceipt:Boolean=true,closed:Boolean=true,relaunched:Boolean=true,
            first:Int?=8,second:Int?=8,count:Int=0,prior:List<AdAttempt> = rows):Boolean =
            OfficialLoadFailurePolicy.mayReviewUncounted(prior,c.day,now,authReceipt,relaunched,closed,
                first,second,elapsed,emptySet(),count)
        assertFalse(review(elapsed=min-1))
        assertFalse(review(authReceipt=false))
        assertFalse(review(closed=false))
        assertFalse(review(relaunched=false))
        assertFalse(review(now="2026-12-17"))
        assertFalse(review(second=null))
        assertFalse(review(second=9))
        assertFalse(review(second=25))
        assertFalse(review(count=OfficialLoadFailurePolicy.MAX_UNCOUNTED))
        assertFalse(review(prior=rows+old.copy(index=10,runId="other",rewardConfirmed=false)))
        assertTrue(review()) // successful restart and independent fresh reads are simulated, not field-certified.
        val exactKey=OfficialLoadFailurePolicy.key(old)
        assertFalse(OfficialLoadFailurePolicy.canReserve(8,8,true,false,rows,setOf(exactKey+"wrong")))
        assertFalse(OfficialLoadFailurePolicy.canReserve(8,8,true,true,rows,setOf(exactKey)))
        assertTrue(OfficialLoadFailurePolicy.canReserve(8,8,true,false,rows,setOf(exactKey)))
        assertEquals(10,rows.size+1)
        assertEquals(AdState.UNCONFIRMED,rows.last().state)
        assertFalse(rows.last().completed)
        assertTrue(rows.last().rewardConfirmed)
        assertEquals(DailyAdReceiptReviewCount.QUOTA_ONLY,DailyAdReceiptReviewCount.fromStableOfficial(25,8))
    }
}
