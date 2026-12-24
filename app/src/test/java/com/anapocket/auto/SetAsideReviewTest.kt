package com.anapocket.auto

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** User 12/24: a card set aside today is read once on ANA's own list; it is never watched, resumed or credited here. */
class SetAsideReviewTest {
    private val day="2026-12-25"
    private val key="CAR|車で40km移動しよう！"
    private val same=OfficialChallengeIdentity(7001L,9001L,null)
    private fun ad(index:Int,participation:Long=9001L,mission:Long=7001L):JSONObject {
        val started=1_000_000L*index
        return JSONObject().put("runId","CH1").put("index",index).put("startedAt",started).put("initialJoin",false).put("offeredBefore",100)
            .put("state","REWARD_CONFIRMED").put("confirmed",true)
            .put("officialBinding",JSONObject().put("source",OfficialChallengeBinding.SOURCE).put("date",day).put("key",key).put("runId","CH1")
                .put("index",index).put("startedAt",started).put("controllerRun","RT1").put("missionId",mission).put("participationId",participation)
                .put("boostBefore",index-1).put("offeredBefore",100).put("initialJoin",false).put("observedAt",started-1000))
    }
    /** Three confirmed Boosts, the fourth viewing set aside with its result unknown. */
    private fun aside(vararg ads:JSONObject=arrayOf(ad(1),ad(2),ad(3),
        ad(4).put("state","UNCONFIRMED").put("confirmed",false).put("resumeAbandoned",true).put("resumeAbandonReason",HeldTravelAdPolicy.REASON)))=
        JSONObject().put("date",day).put("key",key).put("cat","CAR").put("title","車で40km移動しよう！").put("meters",40_000).put("joined",true)
            .put("boost",3).put("offeredReward",130).put("state","AD_BUDGET_REACHED").put("error","x").put("ads",JSONArray().apply{ads.forEach{put(it)}})

    @Test fun onlyTodaysJoinedSetAsideCardIsRead() {
        assertTrue(SetAsideReviewPolicy.due(aside(),day))
        assertFalse("another day",SetAsideReviewPolicy.due(aside(),"2026-12-26"))
        assertFalse("not joined",SetAsideReviewPolicy.due(aside().put("joined",false),day))
        assertFalse("still being recovered",SetAsideReviewPolicy.due(aside().put("state","JOINED"),day))
        assertFalse("already at max",SetAsideReviewPolicy.due(aside().put("boost",5).put("state","BOOST_MAX_CONFIRMED"),day))
        assertFalse("budget reached without a set-aside viewing",SetAsideReviewPolicy.due(aside(ad(1),ad(2),ad(3)),day))
        assertFalse("last evening's reservation has its own check",
            SetAsideReviewPolicy.due(aside().put("reserveRunDay","2026-12-24").put("reserveSource",ReserveDay.SOURCE),day))
    }

    @Test fun officialMaxOfTheSameParticipationSettlesTheCardButNotTheViewing() {
        val r=aside();val before=r.getJSONArray("ads").toString()
        assertTrue(SetAsideReviewPolicy.settleMax(r,day,same,180,"RT2",5L))
        assertEquals("BOOST_MAX_OBSERVED",r.getString("state"));assertEquals(5,r.getInt("boost"));assertEquals(3,r.getInt("setAsideBoostBefore"))
        assertFalse(r.has("error"))
        assertEquals("the unknown viewing never becomes a receipt",before,r.getJSONArray("ads").toString())
        assertTrue(ChallengeStore.officialMaxSettled(r));assertTrue(HomeStatusPolicy.rowDone(r,day))
        assertFalse("once",SetAsideReviewPolicy.settleMax(r,day,same,180,"RT3",6L))
    }

    @Test fun aSameTitleCardWithOtherIdsNeverSettlesIt() {
        for(seen in listOf(same.copy(participationId=9002L),same.copy(missionId=7002L),same.copy(participationId=null))){
            val r=aside();val before=r.toString()
            assertFalse(SetAsideReviewPolicy.settleMax(r,day,seen,180,"RT2",5L));assertEquals(before,r.toString())
        }
        val unbound=aside().also{r->(0 until 4).forEach{r.getJSONArray("ads").getJSONObject(it).remove("officialBinding")}}
        assertFalse("no ids recorded, nothing to compare",SetAsideReviewPolicy.settleMax(unbound,day,same,180,"RT2",5L))
        val mixed=aside(ad(1),ad(2,participation=9002L),ad(3).put("confirmed",false).put("resumeAbandoned",true))
        assertFalse("two participations on one record",SetAsideReviewPolicy.settleMax(mixed,day,same,180,"RT2",5L))
    }

    @Test fun belowMaxIsOnlyANoteOnceADay() {
        val r=aside();val ads=r.getJSONArray("ads").toString()
        assertTrue(SetAsideReviewPolicy.note(r,day,4,"RT2",5L))
        assertEquals(3,r.getInt("boost"));assertEquals("AD_BUDGET_REACHED",r.getString("state"));assertEquals(ads,r.getJSONArray("ads").toString())
        assertFalse("read once a day",SetAsideReviewPolicy.due(r,day))
        assertFalse(HomeStatusPolicy.rowDone(r,day))
        assertTrue(HomeStatusPolicy.todayOpen(listOf(r),day,emptyList()).single().endsWith("（Boost 3/5，官方显示 4/5）"))
        assertTrue(HomeStatusPolicy.todayOpen(listOf(aside()),day,emptyList()).single().endsWith("（Boost 3/5）"))
    }

    @Test fun aCountThatCannotBeThisCardsIsNotNoted() {
        assertFalse("fewer than already confirmed",SetAsideReviewPolicy.note(aside(),day,2,"RT2",5L))
        assertFalse("5 needs the card's own detail",SetAsideReviewPolicy.note(aside(),day,5,"RT2",5L))
        assertEquals(4,SetAsideReviewPolicy.soleCount(setOf("4")))
        assertNull("two cards of one title",SetAsideReviewPolicy.soleCount(setOf("4","5")))
        assertNull(SetAsideReviewPolicy.soleCount(null))
        for(l in listOf(null,"","6","ブースト","45"))assertNull(l,SetAsideReviewPolicy.count(l))
    }

    @Test fun itRunsOnlyAfterATravelStepThatEndedWithoutAStop() {
        for(s in listOf("DONE","ALREADY_DONE","PARTIALLY_COMPLETED"))assertTrue(s,SetAsideReviewPolicy.mayRun(s,false))
        for(s in listOf("BLOCKED","DEFERRED","DISABLED_BY_USER",null))assertFalse(s,SetAsideReviewPolicy.mayRun(s,false))
        assertFalse("travel-only run",SetAsideReviewPolicy.mayRun("DONE",true))
    }
}