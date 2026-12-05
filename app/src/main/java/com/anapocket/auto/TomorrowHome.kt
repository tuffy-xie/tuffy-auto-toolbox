package com.anapocket.auto

import org.json.JSONObject
import java.util.Locale

/**
 * H14 R5b UI (user 12/05: 「明日任务和今日任务的 UI 怎么摆放」; Codex UI research a1): the home 「明日预约」 card and the
 * records page section. Display only: reads the ledger rows and [TomorrowReserveLog]; never writes, never schedules, never
 * changes the user's settings.
 */
object TomorrowHome {
    data class Counts(val reserved: Int, val maxed: Int, val open: Int)

    private fun maxed(r: JSONObject) = r.optBoolean("joined") && r.optInt("boost") >= 5 && r.optString("state") == "BOOST_MAX_CONFIRMED"

    /** Pure: the rows an evening pass wrote for [target]: reserved (joined), confirmed 5/5, and not yet at a confirmed 5/5. */
    fun counts(rows: List<JSONObject>, target: String): Counts {
        val res = rows.filter { it.optString("reserveSource") == ReserveDay.SOURCE && it.optString("date", target) == target }
        return Counts(res.count { it.optBoolean("joined") }, res.count { maxed(it) }, res.count { !maxed(it) })
    }

    private fun hm(m: Int) = String.format(Locale.US, "%02d:%02d", m / 60, m % 60)

    /** Pure: the evening slots for the user's start time, e.g. 「19:00 / 22:30（23:30 截止）」. */
    fun slots(hour: Int, minute: Int) =
        TomorrowWindowPolicy.slots(TomorrowWindowPolicy.start(hour, minute)).joinToString(" / ") { hm(it) } + "（" + hm(TomorrowWindowPolicy.STOP_MINUTE) + " 截止）"

    /** Pure: the next planned slot from [now] (JST minutes): 「今晚 22:30」 or 「明晚 19:00」. A plan, not a promise (today's work wins). */
    fun next(now: Int, hour: Int, minute: Int): String {
        val start = TomorrowWindowPolicy.start(hour, minute)
        return TomorrowWindowPolicy.nextSlot(now, start)?.let { "今晚 " + hm(it) } ?: ("明晚 " + hm(start))
    }

    /** Pure: the card's right-hand value. */
    fun value(mode: AnaMode, c: Counts): String = when {
        c.reserved == 0 && c.open == 0 -> if (mode.tomorrow) "尚未预约" else "未开启"
        else -> "已约 ${c.reserved} · 5/5 ${c.maxed}" + if (c.open > 0) " · 未结 ${c.open}" else ""
    }

    /** Pure: the card's detail lines. [lastToday]/[lastYesterday] are [TomorrowReserveLog] lines of the run days. */
    fun detail(mode: AnaMode, now: Int, hour: Int, minute: Int, lastToday: String?, lastYesterday: String?): String {
        val plan = if (mode.tomorrow) "下次计划：" + next(now, hour, minute) + "　时段 " + slots(hour, minute)
            else "未开启：在「ANA 任务」选「今日+明日」或「只做明日」后，晚间自动预约"
        val last = lastToday?.let { "今晚：$it" } ?: lastYesterday?.let { "昨晚：$it" } ?: "暂无预约记录"
        return plan + "\n" + last
    }

    /** Pure: the records page section: run day → target day, then that pass's line; newest first. */
    fun record(entries: List<Triple<String, String?, String?>>): String =
        entries.filter { it.third != null }.joinToString("\n\n") { (day, target, line) ->
            day.substring(5).replace('-', '/') + " 晚 → 目标 " + (target?.substring(5)?.replace('-', '/') ?: "—") + "\n" + line
        }.ifBlank { "暂无明日预约记录" }
}
