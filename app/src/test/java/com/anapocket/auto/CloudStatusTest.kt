package com.anapocket.auto

import org.junit.Assert.*
import org.junit.Test

class CloudStatusTest {
    private val done=DigestAna(true,8,8,true,"签到已领",0,"")
    private val open=done.copy(done=false,reason="出行未完成")
    private val app=DigestApp("乐天",true,3,3,emptyList(),"",false)
    private fun kinds(connected:Boolean=true,safety:String?=null,running:Boolean=false,state:String?="DONE",retry:Boolean=false,
                      user:Boolean=false,sent:Boolean=true,ana:DigestAna?=done,apps:List<DigestApp> = listOf(app))=
        CloudStatusPolicy.problems(connected,safety,running,state,"x",retry,user,sent,ana,apps).map{it.kind}

    @Test fun aNormalDayRaisesNothing() {
        assertEquals(emptyList<String>(),kinds())
        assertEquals(emptyList<String>(),kinds(running=true,state="RUNNING",sent=false,ana=open,apps=listOf(app.copy(finished=false))))
    }
    @Test fun aStoppedRunCountsOnlyWhenNothingWillRetryIt() {
        assertEquals(listOf("ANA_STOPPED"),kinds(state="BLOCKED",ana=open))
        assertEquals(emptyList<String>(),kinds(state="BLOCKED",ana=open,retry=true,sent=false))
        assertEquals(emptyList<String>(),kinds(state="BLOCKED",ana=open,user=true,sent=false))
        assertEquals(listOf("ANA_UNFINISHED"),kinds(state="PARTIALLY_COMPLETED",ana=open))
    }
    @Test fun whatOnlyAPersonCanFixIsRaisedAtOnce() {
        assertEquals(listOf("ACCESSIBILITY","ACCOUNT_SAFETY","CHECKIN"),
            kinds(connected=false,safety="x",sent=false,apps=listOf(app.copy(hold=true))))
        assertEquals(listOf("CHECKIN"),kinds(apps=listOf(app,app.copy(open=listOf("转盘")))))
    }
    @Test fun sendsOnAChangeOrAfterFiveHours() {
        val h=CloudStatusPolicy.HEARTBEAT_MS
        assertFalse(CloudStatusPolicy.due("a","a",100,100+h-1))
        assertTrue(CloudStatusPolicy.due("a","a",100,100+h));assertTrue(CloudStatusPolicy.due("b","a",100,101));assertTrue(CloudStatusPolicy.due("a",null,0,1))
    }
    @Test fun onlyAFineGrainedTokenIsAccepted() {
        assertTrue(CloudStatusPolicy.tokenValid("github_pat_"+"A".repeat(40)))
        assertFalse(CloudStatusPolicy.tokenValid("ghp_"+"A".repeat(36)));assertFalse(CloudStatusPolicy.tokenValid(""))
    }
    @Test fun theLogTailDropsTheCutFirstLine() {
        assertEquals(listOf("12-17 00:45 I/ROUTINE a"),CloudStatusPolicy.tail("cut\n\n12-17 00:45 I/ROUTINE a\n"))
        assertEquals(250,CloudStatusPolicy.tail("x\n".repeat(400)).size)
    }
}