package com.anapocket.auto

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DailyReportTextTest {
    private fun col(t:String,n:Int)=DailyReportText.column(t,n,n,true,true)
    private val travel=ReportTravel(listOf(col("移动不限",6),col("步行",6),col("自行车",6),col("汽车/电车",8)),26,26,26)
    private val stopped=DailyViewing.Day(flat=3,reopened=true,stopped=true,observed=3)
    private val input=ReportInput("2026-12-17","15:30",
        ReportSection("2026-12-17",listOf(ReportLine("✅","ANA签到","已领取")),travel,listOf(DailyReportText.ads(stopped,true)),listOf("每日广告连续两轮3次未增长\n已按3+3规则停止今日执行")),
        ReportSection("2026-12-18",emptyList(),travel,emptyList(),emptyList(),"🎉 明日任务已全部预约完成"),
        listOf(ReportLine("✅","楽天","已领取")),emptyList(),listOf("🔋 电量 86% · 充电中"))

    @Test fun followsTheUsersLayout(){
        val t=DailyReportText.render(input);val lines=t.lines()
        assertEquals("🐈\u200D⬛ <b>Tuffy · 每日任务简报</b>",lines[0])
        assertEquals("📅 12月17日（周四） 15:30",lines[2])
        assertEquals("<b>☀️ 今日任务 · 12/17</b>",lines[4])
        assertTrue(t.contains("🔴 每日广告\u3000\u30003/25"));assertTrue(t.contains("🎯 出行完成 <b>26/26</b> 张\n⚡ Boost 满级 <b>26/26</b> 张"))
        assertTrue(t.contains("<b>📅 明日预约 · 12/18</b>"));assertTrue(t.contains("🎉 明日任务已全部预约完成"))
        assertEquals(3+1,lines.count{it==DailyReportText.RULE});assertTrue(t.length<TelegramPolicy.MAX_TEXT)
    }
    @Test fun todayAloneIsAWholeReport(){
        val t=DailyReportText.render(input.copy(tomorrow=null,apps=emptyList(),device=emptyList()))
        assertTrue(t.contains("今日任务"));assertFalse(t.contains("明日预约"));assertFalse(t.contains("每日签到"));assertFalse(t.contains("设备状态"))
        assertEquals(1,t.lines().count{it==DailyReportText.RULE});assertEquals(t.trim(),t)
    }
    @Test fun neverClaimsMoreThanTheRecords(){
        assertEquals(ReportLine("🔴","自行车","3/3 张，未查完"),DailyReportText.column("自行车",3,3,false,true))
        assertEquals(ReportLine("🔴","汽车/电车","5/6 张"),DailyReportText.column("汽车/电车",5,6,true,true))
        assertEquals(ReportLine("⚪","步行","未开始"),DailyReportText.column("步行",0,0,false,false))
        assertEquals("—/25",DailyReportText.ads(DailyViewing.Day(),true).value)
        assertEquals("已达上限",DailyReportText.ads(DailyViewing.Day(done=true,observed=8),true).value)
        val app=DigestApp("x",true,3,4,listOf("y"),"",false)
        assertEquals(ReportLine("🟡","TikTok Lite","3/4 项"),DailyReportText.app("TikTok Lite",app))
        assertEquals("未执行",DailyReportText.app("牛排",app.copy(finished=false)).value)
    }
    @Test fun limitedReadsTheLatestRealCheck(){
        fun row(state:String,detail:String)=JSONObject().put("date","2026-12-17").put("steps",JSONObject().put("LIMITED",JSONObject().put("state",state).put("detail",detail)))
        val none=row("DONE","限定任务已查完 4 个分类：没有限定卡")
        assertEquals("今日无任务",DailyReportText.limited(listOf(row("ALREADY_DONE","本次不重查"),none),"2026-12-17").value)
        assertEquals("已接取 2 张",DailyReportText.limited(listOf(row("DONE","限定任务已查完 4 个分类：接取 2 · 其余 1")),"2026-12-17").value)
        assertEquals("🔴",DailyReportText.limited(listOf(row("PARTIAL","")),"2026-12-17").mark)
        assertEquals("未开始",DailyReportText.limited(emptyList(),"2026-12-17").value)
    }
    @Test fun textFromTheAppCannotBreakTheMessage(){
        val t=DailyReportText.render(input.copy(appNotes=listOf("a<b>&c")))
        assertTrue(t.contains("a&lt;b&gt;&amp;c"));assertEquals(Regex("<b>").findAll(t).count(),Regex("</b>").findAll(t).count())
    }
}
