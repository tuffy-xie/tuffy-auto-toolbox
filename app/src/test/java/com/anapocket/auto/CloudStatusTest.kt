package com.anapocket.auto

import org.junit.Assert.*
import org.junit.Test

class CloudStatusTest {
    private val min=60_000L;private val t0=1_000_000_000L
    private val done=DigestAna(true,8,8,true,"签到已领",0,"")
    private val open=done.copy(done=false,reason="出行未完成")
    private val app=DigestApp("乐天",true,3,3,emptyList(),"",false)
    private fun kinds(connected:Boolean=true,safety:String?=null,busy:Boolean=false,state:String?="DONE",retry:Boolean=false,retries:Int=0,
                      user:Boolean=false,sent:Boolean=true,ana:DigestAna?=done,apps:List<DigestApp> = listOf(app),
                      tasks:List<CloudTask> = emptyList(),now:Long=t0)=
        CloudStatusPolicy.problems(connected,safety,busy,state,"x",retry,retries,user,sent,ana,apps,tasks,now).map{it.kind}

    @Test fun aNormalDayRaisesNothing() {
        assertEquals(emptyList<String>(),kinds())
        assertEquals(emptyList<String>(),kinds(busy=true,state="RUNNING",sent=false,ana=open))
    }
    @Test fun aTaskThatDidNotBeginIsRaisedTenMinutesAfterItsTime() {
        val late=listOf(CloudTask("今日任务",t0,false))
        assertEquals(emptyList<String>(),kinds(tasks=late,now=t0+9*min,state=null,sent=false))
        assertEquals(listOf("NOT_STARTED"),kinds(tasks=late,now=t0+10*min,state=null,sent=false))
        assertEquals("it waits for the running task",emptyList<String>(),kinds(tasks=late,now=t0+30*min,state="RUNNING",busy=true,sent=false))
        assertEquals(emptyList<String>(),kinds(tasks=listOf(CloudTask("今日任务",t0,true)),now=t0+30*min))
    }
    @Test fun anInterruptedRunIsRaised(){assertEquals(listOf("INTERRUPTED"),kinds(state="RUNNING",sent=false,ana=open))}
    @Test fun aStoppedRunCountsWhenItsRetryStoppedTooOrNoneIsLeft() {
        assertEquals("the first retry may still fix it",emptyList<String>(),kinds(state="BLOCKED",ana=open,retry=true,sent=false))
        assertEquals(listOf("ANA_STOPPED"),kinds(state="BLOCKED",ana=open,retry=true,retries=1,sent=false))
        assertEquals(listOf("ANA_STOPPED"),kinds(state="BLOCKED",ana=open,sent=false))
        assertEquals(emptyList<String>(),kinds(state="BLOCKED",ana=open,user=true,sent=false))
        assertEquals(listOf("ANA_UNFINISHED"),kinds(state="PARTIALLY_COMPLETED",ana=open))
    }
    @Test fun whatOnlyAPersonCanFixIsRaisedAtOnce() {
        assertEquals(listOf("ACCESSIBILITY","ACCOUNT_SAFETY","CHECKIN"),
            kinds(connected=false,safety="x",sent=false,apps=listOf(app.copy(hold=true))))
        assertEquals(listOf("CHECKIN"),kinds(apps=listOf(app,app.copy(open=listOf("转盘")))))
    }
    @Test fun thePhoneLooksAgainDuringARunAndRightAfterTheNextStart() {
        assertEquals(t0+20*min,CloudStatusPolicy.nextCheck(t0,true,listOf(t0+5*min)))
        assertEquals(t0+42*min,CloudStatusPolicy.nextCheck(t0,false,listOf(t0+30*min,t0+45*min)))
        assertEquals(t0+180*min,CloudStatusPolicy.nextCheck(t0,false,listOf(t0+500*min)))
        assertEquals("a missed start is not waited for again",t0+180*min,CloudStatusPolicy.nextCheck(t0,false,listOf(t0-11*min)))
        assertEquals(t0+25*min,CloudStatusPolicy.nextReportBy(t0))
    }
    @Test fun sendsOnAChangeOrWhenTheTimeHasCome() {
        assertFalse(CloudStatusPolicy.due("a","a",t0,t0-1));assertTrue(CloudStatusPolicy.due("a","a",t0,t0))
        assertTrue(CloudStatusPolicy.due("b","a",t0,t0-1));assertTrue(CloudStatusPolicy.due("a",null,t0,0))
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