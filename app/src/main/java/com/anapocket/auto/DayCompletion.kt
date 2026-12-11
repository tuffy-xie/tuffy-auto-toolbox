package com.anapocket.auto

import org.json.JSONArray
import org.json.JSONObject

/**
 * H14 X5 (user 12/06 「首页、记录和日报对相同合成输入给同一个完成结论」): the one evidence verdict for 「ANA 今日完成」.
 * Pure: the caller reads the stores once and passes the facts; the home page, the routine summary (records / Telegram) and
 * the 11:00 digest all decide 「完成」 from [judge] and nothing else. Each item needs its own evidence:
 * check-in [HomeStatusPolicy.LOGIN_EVIDENCE]; travel = every enabled column complete, every ledger row in scope done
 * ([HomeStatusPolicy.rowDone]; last evening's reservations by date + identity + 5/5, of any category), and no open journal
 * entry; the counter = ANA's official 25 when ads are on; rewards / the limited step when ticked; no account-safety hold.
 * Whether a run is still going or has written its final row is the caller's (when to show or send), not part of the verdict.
 */
object DayCompletion {
    data class Facts(
        val today: String,
        /** Enabled travel categories (by [Cat.name]) → that column is complete ([ChallengeScanStore.complete]). */
        val columns: Map<String, Boolean>,
        /** Today's ledger rows (all categories; filtered here). */
        val rows: List<JSONObject>,
        /** Today's open journal titles in the current scope ([ChallengeScanStore.journalOpenTitles]). */
        val journalOpen: List<String>,
        val adsOn: Boolean, val official: Int?,
        val login: String,
        val rewardOn: Boolean, val rewardDone: Boolean,
        val limitedHold: Boolean,
        val safetyHold: Boolean,
        val officialSourceVerified: Boolean = false,
        val loginReceiptVerified: Boolean = false,
        val officialTodayMenu: Boolean = false,
    )
    data class Verdict(val checkin: Boolean, val travel: Boolean, val counter: Boolean, val reward: Boolean,
                       val limited: Boolean, val safety: Boolean, val travelOpen: List<String>) {
        val complete get() = checkin && travel && counter && reward && limited && safety
    }

    /** The rows that count for today: enabled categories, plus every reservation handed over from last evening. */
    fun inScope(f: Facts): List<JSONObject> =
        f.rows.filter { ReserveDay.handedOver(it, f.today) || it.optString("cat") in f.columns.keys }

    const val JOURNAL_UNREADABLE = "接取记录无法读取，状态待核实"
    /** Pure: an unreadable journal holds the day only when travel is in scope; real open titles are always kept. */
    fun journalInScope(lines: List<String>, travelInScope: Boolean): List<String> =
        if (travelInScope) lines else lines.filter { it != JOURNAL_UNREADABLE }

    /** The stores read once for [judge] (same reads the three callers made before; no write of its own). */
    fun facts(c: android.content.Context,date:String,s:AppSettings,
        a:JSONArray=ReliableLedger.challengesForDisplay(c,date),
        loginRecord:JSONObject?=LoginBonusStore.readForDisplay(c,date)): Facts {
        val routine = RoutineStore.read(c, date)
        val count=DayReceiptFacts.counter(c,date)
        val receipt=DayReceiptFacts.login(date,loginRecord)
        return Facts(
            today = date,
            columns = Cat.values().filter { s.catOn(it) }.associate { it.name to ChallengeScanStore.todayMenuComplete(c,date,it,s.kmOf(it)*1000) },
            rows = (0 until a.length()).map { a.getJSONObject(it) },
            // Codex X5 review b1: an unreadable journal holds the day only when travel is in scope (a column on, or a
            // reservation handed over to today); with no travel at all it is not evidence any item needs.
            // Codex X6 review b1: journalOpenTitles already turns a read failure into this one line, so it is filtered here.
            journalOpen = (runCatching { ChallengeScanStore.journalOpenTitles(c, date) }.getOrElse { listOf(JOURNAL_UNREADABLE) }).let { l ->
                val handover = (0 until a.length()).any { i -> ReserveDay.handedOver(a.getJSONObject(i), date) }
                journalInScope(l, Cat.values().any { s.catOn(it) } || handover) },
            adsOn = s.adEnabled, official = count.observed, officialSourceVerified = count.official!=null,
            login=receipt.displayState, loginReceiptVerified=receipt==DayReceiptFacts.LoginSource.CONFIRMED_NATIVE_OR_HISTORY,
            rewardOn = s.rewardEnabled, rewardDone = s.rewardEnabled && RewardClaimStore.done(c, date, RewardRange.of(s.rewardRange)),
            limitedHold = LimitedStepReport.dayHold(s.limitedEnabled, LimitedStepReport.rowsNewestFirst(routine, RoutineStore.history(c)), date) != null,
            safetyHold = AccountSafetyStore.pending(c) != null,
            officialTodayMenu = true,
        )
    }

    /**
     * H14 X6 (Codex X5 review a3): the one threshold all three user-visible places show as 「今日完成」: the evidence verdict,
     * plus this day's own final DONE fully written and no run going. A PARTIALLY_COMPLETED / STOPPED / BLOCKED day is
     * never shown complete anywhere, whatever its evidence.
     */
    fun shownComplete(evidenceComplete: Boolean, routineState: String?, finished: Boolean, running: Boolean): Boolean =
        evidenceComplete && !running && finished && routineState == "DONE"

    fun judge(f: Facts): Verdict {
        val openCats = f.columns.filterValues { !it }.keys.mapNotNull { Cat.ofName(it)?.title ?: it }
        val open = (if(f.officialTodayMenu)HomeStatusPolicy.todayOpen(emptyList(),f.today,openCats)
            else HomeStatusPolicy.todayOpen(inScope(f), f.today, openCats) + f.journalOpen).distinct()
        return Verdict(
            checkin = f.loginReceiptVerified&&f.login=="REWARD_CONFIRMED",
            travel = open.isEmpty(),
            counter = !f.adsOn || f.officialSourceVerified && f.official == DAILY_AD_LIMIT,
            reward = !f.rewardOn || f.rewardDone,
            limited = !f.limitedHold,
            safety = !f.safetyHold,
            travelOpen = open,
        )
    }
}
