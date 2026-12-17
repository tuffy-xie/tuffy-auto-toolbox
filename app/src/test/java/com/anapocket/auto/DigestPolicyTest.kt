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
    @Test fun waitsForAnaAndEveryEnabledCheckin(){
        assertTrue(DigestPolicy.ready(anaDone,listOf(rakuten,steak)))
        assertFalse(DigestPolicy.ready(anaDone.copy(done=false),listOf(steak)))
        assertFalse(DigestPolicy.ready(anaDone,listOf(steak.copy(finished=false))))
        assertTrue(DigestPolicy.ready(null,listOf(steak)))
        assertFalse(DigestPolicy.ready(null,emptyList()))
    }
    @Test fun deadlineFollowsTheLatestCheckin(){
        assertEquals(10*60,DigestPolicy.deadlineMinutes(listOf(7*60,7*60+15)))
        assertEquals(10*60,DigestPolicy.deadlineMinutes(emptyList()))
        assertEquals(22*60+30,DigestPolicy.deadlineMinutes(listOf(21*60+30)))
        assertEquals(23*60,DigestPolicy.deadlineMinutes(listOf(23*60+30)))
    }
    @Test fun theReportWaitsForTheReservationButNotForever(){
        assertEquals(15*60+30,DigestPolicy.reportMinutes(listOf(10*60),12*60))
        assertEquals(11*60,DigestPolicy.reportMinutes(listOf(10*60),null))
        assertEquals(23*60,DigestPolicy.reportMinutes(listOf(10*60),22*60))
        val now=100*60_000L
        assertTrue(DigestPolicy.todaySettled(true,0,false,now));assertFalse("not run",DigestPolicy.todaySettled(false,0,false,now))
        assertFalse("just ended, a retry may follow",DigestPolicy.todaySettled(false,now-60_000,false,now))
        assertTrue(DigestPolicy.todaySettled(false,now-600_000,false,now));assertFalse(DigestPolicy.todaySettled(false,now-600_000,true,now))
        assertEquals(setOf("tomorrow"),DigestPolicy.closedSince(setOf("today","tomorrow"),setOf("today")))
        assertTrue(DigestPolicy.closedSince(emptySet(),setOf("today")).isEmpty())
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
