package com.anapocket.auto

import org.junit.Assert.*
import org.junit.Test

class DigestPolicyTest {
    private val anaDone=DigestAna(true,24,24,true,"签到已领",0,"",officialLimit=true)
    private val steak=DigestApp("いきなり！ステーキ",true,1,1,emptyList(),"5 肉マネークーポン（円）（次日入账）",false)
    private val rakuten=DigestApp("楽天PointClub",true,5,6,listOf("三项达成额外抽奖待核对"),"",false)

    @Test fun nov8ReadsAsOneShortReport(){
        val t=DigestPolicy.render("2026-11-08",anaDone,listOf(rakuten,steak),null)
        assertEquals("""
            Tuffy｜11/08 日报
            ✅ ANA：挑战 24/24 · 每日广告已完成 · 签到已领
            ⚠️ 楽天PointClub：5/6 完成 · 三项达成额外抽奖待核对
            ✅ いきなり！ステーキ：1/1 完成 · 5 肉マネークーポン（円）（次日入账）
            无需处理
        """.trimIndent(),t)
        assertFalse(t.contains("RUN_ID"));assertFalse(t.contains("manual"));assertFalse(Regex("[A-Z]{4,}_[A-Z]").containsMatchIn(t))
        assertTrue(t.length<1000)
    }
    @Test fun deadlineFollowsTheLatestCheckin(){
        assertEquals(10*60,DigestPolicy.deadlineMinutes(listOf(7*60,7*60+15)))
        assertEquals(10*60,DigestPolicy.deadlineMinutes(emptyList()))
        assertEquals(22*60+30,DigestPolicy.deadlineMinutes(listOf(21*60+30)))
        assertEquals(23*60,DigestPolicy.deadlineMinutes(listOf(23*60+30)))
    }
    @Test fun aDeferredReservationKeepsItsTimeAfterAReconnect(){
        fun at(h:Int,m:Int)=java.time.LocalDateTime.of(2026,12,17,h,m).atZone(java.time.ZoneId.of("Asia/Tokyo")).toInstant().toEpochMilli()
        val noon=12*60
        assertEquals(at(22,45),TomorrowAlarm.againAt(at(22,33),noon,null,at(22,45)))
        assertEquals("missed while off",at(22,51),TomorrowAlarm.againAt(at(22,50),noon,null,at(22,45)))
        assertEquals("no recheck",at(22,30),TomorrowAlarm.againAt(at(12,5),noon,null))
        assertEquals("yesterday's",at(12,0),TomorrowAlarm.againAt(at(9,0),noon,null,at(22,45)-86_400_000L))
        assertEquals("no room left",at(12,0)+86_400_000L,TomorrowAlarm.againAt(at(23,28),noon,null,at(23,20)))
    }
    @Test fun onlyADailyRoutineTakesOverAQueuedRetry(){
        assertTrue(RoutineRetryPolicy.leftToRun("RT1"));for(r in listOf("AD1","TM1","WAKE1","REVIEW1",""))assertFalse(RoutineRetryPolicy.leftToRun(r))
    }
    @Test fun oneReportADayAtEight(){
        assertFalse(DigestPolicy.due(7*60+59,false,false));assertTrue(DigestPolicy.due(8*60,false,false))
        assertFalse("waits for the run",DigestPolicy.due(8*60,false,true));assertTrue("late is still sent",DigestPolicy.due(9*60+20,false,false))
        assertFalse("once",DigestPolicy.due(9*60,true,false))
    }
    @Test fun unfinishedDayAsksForActionOnce(){
        val stuck=anaDone.copy(done=false,challengesDone=10,officialLimit=false,reason="出行分类页未能打开，进度已保存")
        val t=DigestPolicy.render("2026-11-08",stuck,listOf(steak.copy(finished=false)),null)
        assertTrue(t.contains("⚠️ ANA：挑战 10/24 · 每日广告未完成"))
        assertTrue(t.contains("出行分类页未能打开"))
        assertTrue(t.contains("➖ いきなり！ステーキ：今天还没执行"))
        assertTrue(t.endsWith("需要你处理：ANA未完成，打开Tuffy查看"))
    }
    @Test fun adsOnlyReportCompletionButTravelUnknownRemainsVisible(){
        assertTrue(DigestPolicy.anaLine(anaDone).contains("每日广告已完成"))
        assertTrue(DigestPolicy.anaLine(anaDone.copy(done=false,officialLimit=false)).contains("每日广告未完成"))
        assertTrue(DigestPolicy.anaLine(anaDone.copy(travelUnknown=2)).contains("出行 2 次结果未确认"))
        assertFalse(DigestPolicy.anaLine(anaDone).contains("25/25"))
    }
    @Test fun safetyAndHoldsAreNamed(){
        val t=DigestPolicy.render("2026-11-08",anaDone.copy(done=false),listOf(rakuten.copy(hold=true)),"登录提示")
        assertTrue(t.endsWith("需要你处理：ANA账号保护（登录提示）；楽天PointClub需要人工验证"))
    }
    @Test fun loginLabels(){
        assertEquals("签到已领",DigestPolicy.loginLabel("REWARD_CONFIRMED"))
        assertEquals("签到待核对",DigestPolicy.loginLabel("FAILED"))
        assertEquals("签到未检查",DigestPolicy.loginLabel(""))
    }
}
