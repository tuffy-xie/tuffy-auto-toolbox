package com.anapocket.auto

import org.junit.Assert.*
import org.junit.Test

/** 11/11 CAR 5km: the join ad timed out, 参加中 did not list it, 参加可能 still did; the user then joined it by hand. */
class InitialRejoinPolicyTest {
    private val t="2026-11-11"
    private fun may(rowDate:String=t,joined:Boolean=false,ads:Int=1,initial:Boolean=true,confirmed:Boolean=false,noGain:Boolean=false,
        absent:Boolean=true,joinable:Boolean=true,already:Boolean=false)=
        InitialRejoinPolicy.mayRejoin(rowDate,t,joined,ads,initial,confirmed,noGain,absent,joinable,already)
    @Test fun officiallyAbsentAndStillJoinableMayRejoinOnce(){
        assertTrue(may())
        assertFalse("never twice",may(already=true))
        assertFalse("a second ad already exists",may(ads=2))
    }
    @Test fun withoutBothOfficialProofsNoRejoin(){
        assertFalse("not in fresh 参加可能 list",may(joinable=false))
        assertFalse("参加中 scan did not prove it absent",may(absent=false))
        assertFalse("other day",may(rowDate="2026-11-10"))
    }
    /** 12/16 12:35 BIKE 3km: the reserve ad hung 95 s; on 12/17 the card was not in 参加中 and still joinable. */
    private fun reservation(isolation:String?)=org.json.JSONObject().put("key","BIKE|a").put("date",t).put("cat","BIKE").put("title","a")
        .put("meters",3000).put("joined",false).put("boost",0).put("state","UNCONFIRMED")
        .put("reserveSource",ReserveDay.SOURCE).put("reserveRunDay","2026-11-10").put("reserveRun","TM_1")
        .put("ads",org.json.JSONArray().put(org.json.JSONObject().put("runId","CH1").put("index",1).put("startedAt",5L).put("initialJoin",true)
            .put("state","UNCONFIRMED").put("confirmed",false).put("dispatchPhase","DISPATCHED").put("adDepartureObserved",true).put("reason","ad_timeout_95s")))
        .apply{if(isolation!=null)put("submittedUnknownIsolation",org.json.JSONObject().put("date",t).put("key","BIKE|a").put("runId","CH1")
            .put("startedAt",5L).put("index",1).put("count",1).put("observedAt",9L).put("officialKey","BIKE|a").put("kind",isolation).put("receiptState","UNKNOWN"))}
    @Test fun aReservationStaysHistoryUntilAnaShowsItWasNeverMade(){
        assertTrue("no proof yet",InitialRejoinPolicy.heldReservation(reservation(null),t))
        assertTrue("ANA lists it in 参加中",InitialRejoinPolicy.heldReservation(reservation(SubmittedUnknownIsolationPolicy.KIND),t))
        assertTrue("it was made",InitialRejoinPolicy.heldReservation(reservation(SubmittedUnknownIsolationPolicy.KIND_ABSENT).put("joined",true),t))
        assertFalse(InitialRejoinPolicy.heldReservation(reservation(SubmittedUnknownIsolationPolicy.KIND_ABSENT),t))
    }
    @Test fun theRejoinedReservationIsTodaysCardAndGetsNoThirdAttempt(){
        val row=InitialRejoinPolicy.prepare(reservation(SubmittedUnknownIsolationPolicy.KIND_ABSENT),"CH2",10L)
        assertFalse(ReserveDay.handedOver(row,t));assertEquals("2026-11-10",row.getString("failedReserveRunDay"))
        assertEquals("the old attempt is kept",1,row.getJSONArray("ads").length())
        assertFalse(InitialRejoinPolicy.mayRejoin(row,t,true));assertFalse(HomeStatusPolicy.rowDone(row,t))
    }
    @Test fun joinedConfirmedOrBoostAttemptsAreNeverRejoined(){
        assertFalse(may(joined=true))
        assertFalse(may(confirmed=true))
        assertFalse(may(noGain=true))
        assertFalse("a Boost ad, not a join ad",may(initial=false))
    }
}
