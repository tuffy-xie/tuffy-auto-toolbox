package com.anapocket.auto
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class OfficialLoadFailureRegressionTest {
    private val date="2026-10-31"
    private fun good(i:Int)=AdAttempt("r",date,i,i.toLong(),AdState.REWARD_CONFIRMED,true,true,100,officialBefore=i-1,officialAfter=i)
    private fun fail(i:Int,before:Int)=AdAttempt("r",date,i,i.toLong(),AdState.FAILED,false,false,100,"official_error_dialog",before)
    @Test fun explicitNativeFailureAndFreshSameCounterCanBeReviewed(){
        assertTrue(OfficialLoadFailurePolicy.mayReview(listOf(good(1),fail(2,1)),date,date,1,true,30000,emptySet()))
    }
    @Test fun unknownGenericErrorAndMissingProofNeverQualify(){
        val a=fail(1,0)
        for(b in listOf(a.copy(state=AdState.UNCONFIRMED),a.copy(failureReason="network_error"),a.copy(finishedAt=0)))
            assertFalse(OfficialLoadFailurePolicy.mayReview(listOf(b),date,date,0,true,30000,emptySet()))
        assertFalse(OfficialLoadFailurePolicy.mayReview(listOf(a),date,date,0,false,30000,emptySet()))
    }
    @Test fun otherDateChangedCounterAndCooldownReject(){
        val r=listOf(fail(1,0))
        assertFalse(OfficialLoadFailurePolicy.mayReview(r,date,"2026-11-01",0,true,30000,emptySet()))
        assertFalse(OfficialLoadFailurePolicy.mayReview(r,date,date,1,true,30000,emptySet()))
        assertFalse(OfficialLoadFailurePolicy.mayReview(r,date,date,0,true,29999,emptySet()))
    }
    @Test fun priorUnknownRemainsBlocking(){
        assertFalse(OfficialLoadFailurePolicy.mayReview(listOf(fail(1,0).copy(state=AdState.UNCONFIRMED),fail(2,0)),date,date,0,true,30000,emptySet()))
    }
    @Test fun sameFailureAndReplacementPastTheDailyLimitNeverQualify(){
        val r=(1..5).map{fail(it,0)};val keys=r.map{OfficialLoadFailurePolicy.key(it)}
        assertFalse(OfficialLoadFailurePolicy.mayReview(listOf(r[0]),date,date,0,true,30000,setOf(keys[0])))
        // 11/19: the third review is now allowed (limit 4), the fifth still is not.
        assertTrue(OfficialLoadFailurePolicy.mayReview(r.take(3),date,date,0,true,30000,keys.take(2).toSet()))
        assertTrue(OfficialLoadFailurePolicy.mayReview(r.take(4),date,date,0,true,30000,keys.take(3).toSet()))
        assertFalse(OfficialLoadFailurePolicy.mayReview(r,date,date,0,true,30000,keys.take(4).toSet()))
    }
}
