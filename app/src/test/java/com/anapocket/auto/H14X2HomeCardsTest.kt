package com.anapocket.auto

import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

internal fun JSONObject.withConfirmedFinalBoost():JSONObject {
    val official=OfficialChallengeIdentity(11L,22L,4)
    val ad=JSONObject().put("runId","CH_test").put("index",6).put("startedAt",1000L)
        .put("confirmed",true).put("offeredBefore",100)
        .put("officialBinding",OfficialChallengeBinding.reserve(official,getString("date"),getString("key"),
            "CH_test",6,1000L,"TM_test",4,100,false,999L))
    return put("ads",JSONArray().put(ad))
}

/**
 * H14 X2 (user 12/06 「一页三选一 + 两张带日期的状态卡」): pure display functions of the two dated cards. Synthetic states only;
 * nothing here reads or writes a store.
 */
class H14X2HomeCardsTest {
    private val d1 = "2026-12-06"; private val d0 = "2026-12-05"; private val d2 = "2026-12-07"
    private fun row(title: String, state: String, boost: Int, runDay: String? = null, joined: Boolean = true) = JSONObject()
        .put("date", d1).put("cat", "WALK").put("key", "k-$title").put("title", title).put("state", state).put("boost", boost).put("joined", joined)
        .apply {
            if (runDay != null) put("reserveRunDay", runDay).put("reserveSource", ReserveDay.SOURCE)
            if (runDay != null && boost == 5) withConfirmedFinalBoost()
        }

    @Test fun todayLineKeepsCheckinAndTravelBeforeTheAdvertisingResult() {
        for(login in listOf("REWARD_CONFIRMED","NOT_PRESENT")){
            val line=HomeStatusPolicy.todayLine(login,false,emptyList(),true,true)
            assertTrue(line.startsWith("签到"))
            assertTrue(line.contains("出行 ✓"))
            assertTrue(line.indexOf("出行 ✓") < line.indexOf("每日广告已完成"))
            assertTrue(line.endsWith("每日广告已完成"))
        }
        val open=HomeStatusPolicy.todayLine("REWARD_CONFIRMED", true, listOf("步行（栏目未扫完）"), true, false)
        assertTrue(open.contains("出行 未完成"));assertTrue(open.contains("每日广告未完成"));assertTrue(open.contains("步行（栏目未扫完）"))
        assertTrue(HomeStatusPolicy.todayLine("",false,emptyList(),true,true).startsWith("签到 未确认"))
        assertTrue(HomeStatusPolicy.todayLine("UNCONFIRMED",false,emptyList(),true,true).startsWith("签到 待核实"))
        assertTrue(HomeStatusPolicy.todayLine("REWARD_CONFIRMED",false,listOf("x"),true,true).contains("出行 未完成"))
    }

    @Test fun adRingShowsOnlyTheOfficialLimitResult() {
        assertEquals("未开启",HomeStatusPolicy.adsRing(false,true))
        assertEquals("已完成",HomeStatusPolicy.adsRing(true,true))
        assertEquals("未完成",HomeStatusPolicy.adsRing(true,false))
    }
    @Test fun todayOpenListsColumnsOwnCardsAndUnsettledReservationsByName() {
        val rows = listOf(
            row("A", "BOOST_MAX_CONFIRMED", 5),                 // today's own, done
            row("B", "BOOST_PARTIAL", 3),                       // today's own, open
            row("C", "BOOST_MAX_CONFIRMED", 5, runDay = d0),    // last evening's, settled
            row("C", "BOOST_PARTIAL", 3, runDay = d0),          // same name, last evening's, open
            row("D", "RESERVED", 0, runDay = d0, joined = false), // last evening's, unconfirmed
        )
        val open = HomeStatusPolicy.todayOpen(rows, d1, listOf("自行车"))
        assertEquals(4, open.size)
        assertEquals("自行车（栏目未扫完）", open[0])
        assertTrue(open[1], open[1].endsWith("B（Boost 3/5）"))
        assertTrue(open[2], open[2].contains("C（昨晚预约，Boost 3/5 未确认满5次，待核实）"))
        assertTrue(open[3], open[3].contains("D（昨晚预约，预约未确认，待核实）"))
        assertTrue(HomeStatusPolicy.todayOpen(rows.take(1) + rows[2], d1, emptyList()).isEmpty())
    }

    @Test fun homeDetailShowsOnlyTonightsPassForTheDatedTarget() {
        val tonight = TomorrowHome.Pass(false, "新约 2", d2, false)
        val lastEvening = TomorrowHome.Pass(false, "新约 1", d1, true)
        assertTrue(TomorrowHome.homeDetail(AnaMode.BOTH, true, 20 * 60, 19, 0, d2, tonight).endsWith("今天：新约 2"))
        // Last evening's pass (target = today) is never shown under tomorrow's date; there is no yesterday fallback.
        val other = TomorrowHome.homeDetail(AnaMode.BOTH, true, 60, 19, 0, d2, lastEvening)
        assertTrue(other, other.endsWith("今天尚无目标 12/07 的预约记录（往日记录见「记录」页）"))
        assertFalse(other.contains("新约 1"))
        assertTrue(TomorrowHome.homeDetail(AnaMode.BOTH, true, 60, 19, 0, d2, TomorrowHome.Pass.FAILED).endsWith("今天记录读取失败"))
        assertTrue(TomorrowHome.homeDetail(AnaMode.TODAY, true, 60, 19, 0, d2, TomorrowHome.Pass.NONE).startsWith("未开启"))
    }

    @Test fun homeModeSelectorOnlySavesTheModeAndNeverStartsARun() {
        val src = java.io.File("src/main/java/com/anapocket/auto/MainActivity.kt").readText()
        val bind = src.lines().first { it.contains("btn(id).setOnClickListener") && it.contains("anaMode=m.name") }
        assertTrue(bind.contains("fromForm=false"))
        assertFalse(bind.contains("startRoutine") || bind.contains("Scheduler.") || bind.contains("ManualRun"))
        assertFalse(src.contains("btnHomeAnaMode"))
    }
}
