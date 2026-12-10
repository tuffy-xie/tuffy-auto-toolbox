package com.anapocket.auto

import org.json.JSONObject

/**
 * H14 R5b (user 12/05: "第二天预约的卡是可以走完 boost 的"; real device 12/05 12:51–13:02).
 *
 * Tomorrow's card is reserved with ANA's own video key 「動画を見てNpt〜に参加予約」, which answers on the spot with
 * 「参加予約ができました！ 1回目のブーストをしますか？」; the five Boosts follow in the same official dialog, exactly like a
 * today card. The video join, its receipt checks and the Boost loop are the same code as today's (ChallengeTaskController).
 *
 * Two days are involved and are kept apart:
 *  - [Pass.runDay]  the phone's JST day the pass runs on: it gates every action (and 23:30 ends the pass);
 *  - [Pass.target]  the card's own day: the ledger row, its ads and its official binding are recorded under it.
 *
 * With no pass active every check below is exactly the old "phone JST day == ledger day" rule.
 */
object ReserveDay {
    data class Pass(val runDay: String, val target: String, val run: String,val manualUnit:(suspend ()->Boolean)?=null,val gridQuick:(()->Boolean)?=null,val gridContinue:(()->Boolean)?=null)

    @Volatile var active: Pass? = null; private set

    fun begin(runDay: String, run: String, manualUnit:(suspend ()->Boolean)?=null,gridQuick:(()->Boolean)?=null,gridContinue:(()->Boolean)?=null): Pass = synchronized(this) {
        check(active == null) { "reserve_pass_already_active" }
        Pass(runDay, TomorrowReservePolicy.target(runDay), run,manualUnit,gridQuick,gridContinue).also { active = it }
    }
    suspend fun beforeNewUnit(target:String):Boolean{
        val p=active?:return true
        val guard=p.manualUnit?:return true
        return target==p.target&&guard()&&active===p&&live(target)
    }
    fun end(p: Pass) = synchronized(this) { if (active == p) active = null }

    /** Pure rule, tested. */
    fun live(p: Pass?, ledgerDate: String, phoneDay: String, minute: Int, currentRun: String?): Boolean =
        if (p != null && ledgerDate == p.target)
            phoneDay == p.runDay && minute < TomorrowWindowPolicy.STOP_MINUTE && currentRun == p.run
        else phoneDay == ledgerDate
    /** May work recorded under [ledgerDate] continue right now? Replaces "TokyoDate.of() == date" in the challenge flow. */
    fun live(ledgerDate: String): Boolean = live(active, ledgerDate, TokyoDate.of(), TomorrowClock.nowMinute(), AutoAccessibilityService.currentRunId)
    /** Last minute a reservation / Boost ad may start: 7 min before 23:30 (300 s observation cap plus the receipt read). */
    const val LAST_DISPATCH_MINUTE = TomorrowWindowPolicy.STOP_MINUTE - 7
    fun mayDispatch(minute: Int) = active?.gridQuick?.let{DayFirstGrid.newUnitRoom(minute)&&it()}?: (if(active!=null)DayFirstGrid.newUnitRoom(minute) else minute < LAST_DISPATCH_MINUTE)
    /** The ledger day the running flow works on: the target during a pass, else today. */
    fun ledgerDay(): String = active?.target ?: TokyoDate.of()
    /** True only while a pass is active and [ledgerDate] is its target. */
    fun reserving(ledgerDate: String) = active?.target == ledgerDate

    private val dateRe = Regex("^(\\d{4})/(\\d{1,2})/(\\d{1,2})$")
    /**
     * The open detail's 期限 for this ledger day. Today: the old strict 「YYYY/M/D」. Pass target: 「明日からYYYY/M/D」 as one
     * label, or the strict date with ANA's separate 「明日から」 label on the same sheet; the date must be the target and the
     * target must be the day after the run day. Anything else (empty, other date, two dates) is a mismatch.
     */
    fun detailDate(textDate: String?, sheetLabels: List<String>, ledgerDate: String, p: Pass? = active): Boolean {
        // R5b review 4: a today detail never carries ANA's 「明日から」 (a stale tomorrow sheet after midnight is not today's).
        if (p == null || ledgerDate != p.target) return AnaCalendarDate.same(textDate, ledgerDate) &&
            sheetLabels.none { Dist.normalize(it).contains("明日から") }
        if (TomorrowReservePolicy.target(p.runDay) != p.target) return false
        val raw = Dist.normalize(textDate.orEmpty()).trim()
        val prefixed = raw.startsWith("明日から")
        // Third layout: text_date is only 「明日から」 and the date is exactly one other strict-date label on the sheet.
        val rest = if (raw == "明日から") sheetLabels.map { Dist.normalize(it).trim() }.filter { dateRe.matchEntire(it) != null }.singleOrNull() ?: return false
            else raw.removePrefix("明日から").trim()
        if (dateRe.matchEntire(rest) == null) return false
        val separate = sheetLabels.count { Dist.normalize(it).trim() == "明日から" } == 1
        return (prefixed || separate) && AnaCalendarDate.same(rest, p.target)
    }
    /** A list card's period on the 明日 page: 「YYYY/M/Dまで」 for the target (an optional leading 「明日から」 is allowed). */
    fun listPeriod(period: String?, target: String): Boolean =
        DailyCardDeadline.matches(Dist.normalize(period.orEmpty()).trim().removePrefix("明日から").trim(), target)

    /**
     * The reserve pass is over (its run day has passed): the row's facts stay recorded, but an unconfirmed attempt left by
     * the 23:30 stop or a crash no longer holds the next day's own navigation (review 12/05 D). Only rows the pass wrote.
     */
    fun handedOver(row: JSONObject, today: String = TokyoDate.of()): Boolean {
        val run = row.optString("reserveRunDay")
        return run.isNotBlank() && run != today && row.optString("reserveSource") == SOURCE
    }
    const val SOURCE = "tomorrow_video_reserve"
    /**
     * H14 X5 (user 12/06 「缺稳定身份就保持待核实，不能把两条不确定记录合并」): the ledger row of a key proves TODAY's card
     * joined only when it is today's own row. A row handed over from last evening proves last evening's instance; the key
     * (category|title) cannot tell it from a same-name card today, so it never closes today's open journal entry.
     */
    fun provesTodayJoin(row: JSONObject?, today: String): Boolean =
        row != null && !handedOver(row, today) &&
            (row.optBoolean("joined") || row.optString("state") in setOf("BOOST_MAX_CONFIRMED", "BOOST_MAX_OBSERVED"))
    /**
     * R5b review 5: a reservation's key is fully re-verified (ANA ids, page, deadline) BEFORE its attempt is written; at
     * the tap only the cheap checks remain, with one more minute of margin (an ad started by 23:23:59 still has its 300 s
     * cap before 23:30), so a written-but-untapped reservation needs the page to change within milliseconds.
     */
    fun mayTap(minute: Int) = active?.gridQuick?.let{DayFirstGrid.newUnitRoom(minute)&&it()}?: (if(active!=null)DayFirstGrid.newUnitRoom(minute) else minute < LAST_DISPATCH_MINUTE + 1)
    /** A handed-over reservation still mid-Boost could own an anonymous 「再開する」 prompt: it keeps counting there. */
    /** R5b review 6: also a 5/5 one whose final dialog close was never verified ([maxRouted] false): a restarted ANA has
     *  shown an anonymous 「再開する」 after 5/5 on the real device. */
    fun mayOwnAnonymousResume(row: JSONObject, today: String = TokyoDate.of(), maxRouted: Boolean = false) =
        handedOver(row, today) && ReserveHandoverMax.verified(row, today) == null &&
            row.optBoolean("joined") && (row.optInt("boost") < 5 || !maxRouted)
}
