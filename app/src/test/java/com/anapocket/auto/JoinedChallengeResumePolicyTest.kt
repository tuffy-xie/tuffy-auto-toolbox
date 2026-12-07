package com.anapocket.auto
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class JoinedChallengeResumePolicyTest {
    @Test fun onlyConfirmedOrOfficialNoGainFailureIsResolved() { assertTrue(JoinedChallengeResumePolicy.resolved(true,false,"REWARD_CONFIRMED"));assertTrue(JoinedChallengeResumePolicy.resolved(false,true,"FAILED"));assertFalse(JoinedChallengeResumePolicy.resolved(false,false,"FAILED"));assertFalse(JoinedChallengeResumePolicy.resolved(false,true,"UNCONFIRMED")) }
    private val steps=listOf(50,50,50,100,100)
    private val labels=listOf("3回目のブーストをしますか？","現在のチャレンジ達成後の報酬：200pt")+steps.map{"+$it"}
    @Test fun confirmedPriorAdResumesOnlyTheNextUnstartedBoost() { assertTrue(JoinedChallengeResumePolicy.matches(true,3,3,2,200,steps,labels)) }
    @Test fun aReservationBetweenAdsUsesItsLastConfirmedOfficialReceipt() {
        val identity=JSONObject().put("missionId",42).put("participationId",87)
        val last=JSONObject().put("confirmed",true).put("index",3).put("offeredAfter",60).put("officialReceiptIdentity",identity)
        val ads=JSONArray().put(JSONObject()).put(JSONObject()).put(last)
        val row=JSONObject().put("state","JOINED").put("joined",true).put("boost",2).put("offeredReward",60).put("ads",ads)
        assertSame(identity, JoinedChallengeResumePolicy.confirmedOffer(row,last))
        row.put("offeredReward",80)
        assertNull(JoinedChallengeResumePolicy.confirmedOffer(row,last))
        row.put("offeredReward",60)
        ads.put(JSONObject())
        assertNull(JoinedChallengeResumePolicy.confirmedOffer(row,last))
        ads.remove(3)
        identity.remove("participationId")
        assertNull(JoinedChallengeResumePolicy.confirmedOffer(row,last))
    }
    @Test fun unknownPriorAdCannotBeResubmitted() { assertFalse(JoinedChallengeResumePolicy.matches(false,3,3,2,200,steps,labels)) }
    @Test fun changedOrdinalRewardOrTableCannotBeAdopted() { assertFalse(JoinedChallengeResumePolicy.matches(true,3,3,1,200,steps,labels));assertFalse(JoinedChallengeResumePolicy.matches(true,3,3,2,250,steps,labels));assertFalse(JoinedChallengeResumePolicy.matches(true,3,3,2,200,listOf(50,50,100,100,100),labels)) }
    @Test fun olderAttemptOrAlreadyMaxTaskCannotResume() { assertFalse(JoinedChallengeResumePolicy.matches(true,2,3,2,200,steps,labels));assertFalse(JoinedChallengeResumePolicy.matches(true,3,3,5,200,steps,labels)) }
}
