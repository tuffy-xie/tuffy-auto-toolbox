package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class TodayMaxPhysicalRouteTest {
    @Test fun exactMaxPhysicalEdgeIsSharedAcrossCanonicalAliasAndContinuation() {
        val day="2026-12-12"
        val keys=mutableSetOf<TodayMaxInput.Key>();var inputs=0
        fun press(m:Long,p:Long,ack:Boolean)=TodayMaxInput.fire(TodayMaxInput.Key.of(day,Cat.WALK,"ウォーキング 5km",5000,m,p)!!,
            {true},keys::add,keys::remove){inputs++;ack}
        // An actual false receiver is uncertain, not a license for the next route to send.
        assertEquals(TodayMaxInput.Result.OWN_ENTERED_UNCERTAIN,press(41,52,false))
        assertEquals(TodayMaxInput.Result.HELD_OR_UNCERTAIN,press(41,52,true))
        assertEquals(1,inputs)
        assertEquals(TodayMaxInput.Result.ACCEPTED,press(41,53,true))
        assertEquals(2,inputs)
    }
    @Test fun exactKnownAndNearbyAnonymousOwnedMaxShareOnlyThePossiblePhysicalEffect(){
        fun key(title:String,m:Long?=null,p:Long?=null)=TodayMaxInput.Key.of("2026-12-12",Cat.WALK,title,5000,m,p)!!
        val known=key("Walk 5km",41,52)
        val unnamed=key("Walk 5km")
        assertTrue(TodayMaxInput.blocks(unnamed,known,"EDGE"))
        assertTrue(TodayMaxInput.blocks(known,unnamed,"EDGE"))
        assertTrue(TodayMaxInput.blocks(key("Renamed walk 5km",41,52),known,"EDGE"))
        assertFalse(TodayMaxInput.blocks(key("Walk 5km",42,53),known,"EDGE"))
        assertFalse(TodayMaxInput.blocks(key("Other walk 5km"),known,"EDGE"))
        assertFalse(TodayMaxInput.blocks(unnamed,known,"ROUTED"))
        assertFalse(TodayMaxInput.blocks(known,known,"ROUTED"))
        assertTrue(TodayMaxInput.blocks(key("Renamed walk 5km",41),known,"EDGE"))
        repeat(513){assertFalse(TodayMaxInput.blocks(known,known,"ROUTED"))}
        assertFalse(MaxBoostEdge.HELD_OR_UNCERTAIN.postProved(true,true,true))
        assertFalse(MaxBoostEdge.OWN_ENTERED_UNCERTAIN.postProved(true,true,false))
        assertFalse(MaxBoostEdge.OWN_ENTERED_UNCERTAIN.postProved(true,false,true))
        assertTrue(MaxBoostEdge.OWN_ENTERED_UNCERTAIN.postProved(true,true,true))
        val expected=OfficialChallengeIdentity(41,52,5)
        val own=MaxBoostEdge.OWN_ENTERED_UNCERTAIN
        assertTrue(own.exactReturnedDetail(expected,expected.copy(boostCount=null),true))
        assertFalse(own.exactReturnedDetail(expected,expected,false))
        assertFalse(own.exactReturnedDetail(expected,expected.copy(boostCount=4),true))
        assertFalse(own.exactReturnedDetail(expected,expected.copy(participationId=53),true))
        assertFalse(own.exactReturnedDetail(expected,expected.copy(participationId=null),true))
        assertFalse(own.exactReturnedDetail(expected.copy(participationId=null),expected,true))
    }
    @Test fun sameNonceProvenZeroCanBeSafelyReconsideredButOnlyOnceInRealFlow()=runBlocking {
        val key=TodayMaxInput.Key.of("2026-12-12",Cat.WALK,"ウォーキング 5km",5000,41,52)!!
        val keys=mutableSetOf<TodayMaxInput.Key>();var checks=0;var sends=0;var now=0L;var attempts=0
        var reconsiderations=0;var cycles=0;var completed=false;var handedBack=false
        val port=object:MaxBoostCompletionPort {
            override fun now()=now
            override fun allowed()=true
            override suspend fun ensureDurableBinding(){}
            override fun persistedAttempts()=attempts
            override suspend fun frame()=if(completed)MaxBoostFrame(MaxBoostPage.LIST,7,"list",controls=0)
                else MaxBoostFrame(MaxBoostPage.MAX_DIALOG,7,"max",reward=500)
            override suspend fun reserveAttempt(number:Int){assertEquals(1,number);attempts=number}
            override suspend fun click(frame:MaxBoostFrame,number:Int):MaxBoostClick {
                val absent=cycles++==0
                val actual=TodayMaxInput.fire(key,{!absent||++checks==1},keys::add,keys::remove){
                    sends++;completed=true;true
                }
                return when(actual){
                    TodayMaxInput.Result.KNOWN_ZERO->MaxBoostEdge.KNOWN_ZERO
                    TodayMaxInput.Result.HELD_OR_UNCERTAIN->MaxBoostEdge.HELD_OR_UNCERTAIN
                    TodayMaxInput.Result.OWN_ENTERED_UNCERTAIN->MaxBoostEdge.OWN_ENTERED_UNCERTAIN
                    TodayMaxInput.Result.ACCEPTED->MaxBoostEdge.ACCEPTED
                }.asClick()
            }
            override suspend fun actionResult(number:Int,result:MaxBoostClick){}
            override suspend fun reconsiderUnsent(number:Int,result:MaxBoostClick):Boolean {
                if(result.method!="NONE")return false
                reconsiderations++;attempts=0;return true
            }
            override suspend fun dismissed(page:MaxBoostPage){}
            override suspend fun restoreCategory(cat:String,page:MaxBoostPage):Boolean {
                handedBack=cat=="WALK"&&page==MaxBoostPage.LIST;return handedBack
            }
            override suspend fun routed(){}
            override suspend fun failure(code:String,detail:String){fail("$code: $detail")}
            override suspend fun pause(ms:Long){now+=ms}
        }
        MaxBoostCompletionFlow(500,"WALK",port).run()
        assertEquals(1,sends);assertEquals(1,reconsiderations);assertTrue(handedBack)
    }
}
