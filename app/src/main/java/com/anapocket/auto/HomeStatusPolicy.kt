package com.anapocket.auto

import org.json.JSONObject

/** Pure decisions for the home screen, kept out of the Activity so they can be unit tested. */
object HomeStatusPolicy {
    enum class Primary { STOP, SAFETY, DONE, CONTINUE, START }
    enum class Tone { MUTED, WARN, DONE, ACTIVE }

    /** The day is over and nothing is left: the main button reports that instead of offering another run. */
    fun resultsOnly(finished: Boolean, failed: Boolean, incomplete: Boolean, running: Boolean, safetyPending: Boolean) =
        finished && !failed && !incomplete && !running && !safetyPending

    private val MAXED = setOf("BOOST_MAX_CONFIRMED", "BOOST_MAX_OBSERVED")
    /** ANA's check-in was seen through: its reward confirmed, or the run saw ANA's home with no offer at all. */
    val LOGIN_EVIDENCE = setOf("REWARD_CONFIRMED", "NOT_PRESENT")

    /**
     * H14 cross-day (user 12/06 「今日与明日状态不冲突」): one of last evening's reservations, read on its target day [today],
     * counts as done only when its attribution (written by the pass of the day before, recorded under [today]) and its
     * identity (ANA mission and participation IDs) are on the row and ANA confirmed 5/5.
     */
    fun handoverSettled(row: JSONObject, today: String): Boolean {
        val ads=row.optJSONArray("ads")
        val finalBoost=ads?.optJSONObject(ads.length()-1)
        return row.optString("date") == today && row.optString("key").isNotBlank() && row.optString("title").isNotBlank() &&
            runCatching { TomorrowReservePolicy.target(row.optString("reserveRunDay")) == today }.getOrDefault(false) &&
            (ReserveHandoverMax.verified(row, today) != null ||
                row.optBoolean("joined") && row.optInt("boost") == 5 && row.optString("state") == "BOOST_MAX_CONFIRMED" &&
                finalBoost!=null&&finalBoost.optBoolean("confirmed")&&!finalBoost.optBoolean("initialJoin")&&
                finalBoost.optJSONObject("officialBinding")?.optInt("boostBefore")==4&&
                OfficialChallengeBinding.participation(row,finalBoost)!=null)
    }
    /** Last evening's reservations of [today]'s ledger that are not [handoverSettled]: listed and keep the day open. */
    fun handoverOpen(rows: List<JSONObject>, today: String): List<JSONObject> =
        rows.filter { ReserveDay.handedOver(it, today) && !handoverSettled(it, today) }
    /** A travel row of [today]'s ledger counts as done: today's own rows by their max state, last evening's by [handoverSettled]. */
    fun rowDone(row: JSONObject, today: String): Boolean =
        if (ReserveDay.handedOver(row, today)) handoverSettled(row, today) else row.optString("state") in MAXED
    /** One line per open reservation, by name (never hidden behind its column). */
    fun handoverLine(row: JSONObject): String =
        (Cat.ofName(row.optString("cat"))?.title ?: row.optString("cat")) + " · " + row.optString("title") +
            "（昨晚预约，" + (if (row.optBoolean("joined")) "Boost " + row.optInt("boost") + "/5 未确认满5次" else "预约未确认") + "，待核实）"

    /**
     * H14 X2 (user 12/06 「一页三选一 + 两张带日期的状态卡」): today's card line, in the run's own order — check-in, then
     * travel (open items listed by name, never skipped), then the official 25 counter. Display only.
     */
    data class LoginDisplay(val ordered:String,val ringLabel:String,val detail:String,val fraction:Float)
    /** No-offer is not a claimed reward, including the visual completion arc. */
    fun loginDisplay(login:String):LoginDisplay=when(login){
        "REWARD_CONFIRMED"->LoginDisplay("签到 ✓","已领取","已领取",1f)
        "NOT_PRESENT"->LoginDisplay("本次无签到弹窗","无弹窗","未出现弹窗",0f)
        "UNCONFIRMED","FAILED"->LoginDisplay("签到 待核实","需核对","需核对",0f)
        else->LoginDisplay("签到 未确认","待检查","待检查",0f)
    }
    fun todayLine(login: String, travelIncomplete: Boolean, travelOpen: List<String>, adsOn: Boolean, official: Int?): String {
        val checkin = loginDisplay(login).ordered
        val travel = if (!travelIncomplete && travelOpen.isEmpty()) "出行 ✓" else "出行 未完成"
        val count = if (!adsOn) "25次 未开启" else if (official == 25) "25次 ✓" else "25次 " + (official?.let { "官方 $it/25" } ?: "官方未核对")
        return listOf(checkin, travel, count).joinToString(" → ") + travelOpen.joinToString("") { "\n· $it" }
    }
    /**
     * H14 X2: every open travel item of [today]'s ledger [rows] by name — columns not yet fully scanned ([openCats] titles),
     * today's own cards below 5/5, and last evening's reservations not [handoverSettled]. Display only; order kept.
     */
    fun todayOpen(rows: List<JSONObject>, today: String, openCats: List<String>): List<String> =
        openCats.map { "$it（栏目未扫完）" } + rows.filter { !rowDone(it, today) }.map {
            if (ReserveDay.handedOver(it, today)) handoverLine(it)
            else (Cat.ofName(it.optString("cat"))?.title ?: it.optString("cat")) + " · " + it.optString("title") + "（Boost " + it.optInt("boost") + "/5）"
        }
    /** The ad ring's text: ANA's official count only; a local count is never shown as 「N/25」. */
    fun adsRing(adsOn: Boolean, official: Int?, local: Int): String =
        if (!adsOn) "关闭" else official?.let { "$it/25" } ?: "本机$local"

    /**
     * The day still has work: every required item needs its own evidence before the home page may say 「全部完成」.
     * [travelIncomplete] some enabled column is not complete; [handoverOpen] reservations of last evening not settled;
     * ads need ANA's 25/25 when on; check-in needs [LOGIN_EVIDENCE]; rewards and the limited step need their own result.
     */
    fun incomplete(hasTodayWork: Boolean, travelIncomplete: Boolean, handoverOpen: Int, adsOn: Boolean, official: Int?,
                   login: String, rewardPending: Boolean, limitedHold: Boolean): Boolean =
        hasTodayWork && (travelIncomplete || handoverOpen > 0 || (adsOn && official != 25) || login !in LOGIN_EVIDENCE ||
            rewardPending || limitedHold)

    fun primary(running: Boolean, safetyPending: Boolean, resultsOnly: Boolean, hasTodayWork: Boolean) = when {
        running -> Primary.STOP
        safetyPending -> Primary.SAFETY
        resultsOnly -> Primary.DONE
        hasTodayWork -> Primary.CONTINUE
        else -> Primary.START
    }

    /** A row that is not yet maxed is progress while a run is active and unfinished once it has stopped. */
    fun tile(enabled: Boolean, km: Int, covered: Boolean, unknown: Boolean, total: Int, done: Int, running: Boolean, scanLabel: String): Pair<String, Tone> = when {
        !enabled -> "未选中" to Tone.MUTED
        km == 0 -> "需设公里" to Tone.WARN
        covered && total == 0 -> "官方暂无" to Tone.MUTED
        covered -> "已完成 $done 项" to Tone.DONE
        unknown && running -> "进行中 $done/$total" to Tone.ACTIVE
        unknown -> "未完成 $done/$total" to Tone.WARN
        total > 0 -> "待扫描 $done/$total" to Tone.MUTED
        else -> scanLabel to Tone.MUTED
    }

    /** Fraction of the enabled travel scope that is confirmed; a fully covered scope is complete even with no rows. */
    fun travelProgress(cats: Int, covered: Int, total: Int, done: Int): Float = when {
        cats == 0 -> 0f
        covered == cats -> 1f
        total > 0 -> (done.toFloat() / total).coerceIn(0f, 1f)
        else -> 0f
    }
}
