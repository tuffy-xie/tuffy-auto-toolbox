package com.anapocket.auto

import android.content.Context
import kotlinx.coroutines.delay
import org.json.JSONObject

/**
 * 12/29 user「看视频并加满」: a limited card is joined by ANA's video key and then boosted for as long as ANA offers it
 * (one Boost or five: ANA's own page decides when it is complete). A limited card has no row in the
 * day's travel ledger (its deadline is another day), so ANA's own dialog is the only record: every video is judged by the
 * count ANA shows for the same participation. Watching, closing, restarting ANA and 「再開する」 are the travel flow's own code.
 */
data class LimitedBoostView(val missionId: Long, val participationId: Long, val count: Int, val max: Boolean) {
    fun sameTask(o: LimitedBoostView) = missionId == o.missionId && participationId == o.participationId
}
/** PANEL: ANA's Boost dialog is back. NO_PROMPT: ANA was restarted, its clean page is in front and it offers nothing to resume. */
enum class LimitedResume { PANEL, NO_PROMPT, FAILED }
/**
 * DONE: ANA shows the maximum, or has counted a Boost and offers no further one. NO_PANEL: it never offered one. CLOSED: put down unfinished. These leave ANA
 * on its own page; OPEN leaves the dialog, the prompt or an ad behind.
 */
enum class LimitedBoostEnd { DONE, CLOSED, OPEN, NO_PANEL }
data class LimitedBoostResult(val end: LimitedBoostEnd, val count: Int, val reason: String)

interface LimitedBoostPort {
    fun stopped(): Boolean
    /** ANA's Boost dialog now; after a video, waits a little for a count above [before]. */
    suspend fun view(before: Int? = null): LimitedBoostView?
    suspend fun watch(next: Int): VideoJoinTap
    suspend fun resume(restart: Boolean): LimitedResume
    /** The dialog's own bottom button: OK at the maximum, otherwise 「ブーストをやめる」. True once the dialog is gone. */
    suspend fun leave(max: Boolean): Boolean
    /** ANA's own page with no dialog, prompt or ad over it. */
    suspend fun clean(): Boolean
    /** After the last resume attempt: ANA's 「やめる」. True when ANA's own clean page is in front. */
    suspend fun decline(): Boolean
    fun arm(v: LimitedBoostView): Boolean
    fun clear()
    fun log(line: String)
}

class LimitedBooster(private val port: LimitedBoostPort) {
    companion object {
        /** Five Boosts and two replacements, like the travel flow's cap for one card. */
        const val MAX_VIDEOS = 7
        /** 12/06 user rule: 「再開する」 at most five times, ANA restarted in between; only then 「やめる」. */
        const val MAX_RESUMES = 5
        /** The Boost key could not be tapped this often in a row: ANA is restarted. */
        const val MAX_UNSENT = 3
    }
    private sealed class Step { class Shown(val v: LimitedBoostView) : Step(); class End(val r: LimitedBoostResult) : Step() }
    /** [leftover]: an earlier run or the user left ANA's dialog or its 「再開する」 prompt open; it is resumed first. */
    suspend fun run(leftover: Boolean = false): LimitedBoostResult {
        var count = 0; var videos = 0; var resumes = 0; var unsent = 0; var own: LimitedBoostView? = null
        fun end(e: LimitedBoostEnd, why: String) = LimitedBoostResult(e, count, why).also { port.log("limited_boost end=$e count=$count videos=$videos resumes=$resumes reason=$why") }
        suspend fun look(before: Int? = null) = port.view(before)?.takeIf { v -> own?.sameTask(v) != false }
        suspend fun recover(restartFirst: Boolean): Step {
            var restart = restartFirst
            while (resumes < MAX_RESUMES) {
                if (port.stopped()) return Step.End(end(LimitedBoostEnd.OPEN, "stopped"))
                resumes++
                when (port.resume(restart)) {
                    LimitedResume.PANEL -> look()?.let { return Step.Shown(it) }
                    LimitedResume.NO_PROMPT -> { port.clear(); return Step.End(end(if (count > 0) LimitedBoostEnd.DONE else LimitedBoostEnd.CLOSED, "no_further_offer")) }
                    LimitedResume.FAILED -> {}
                }
                restart = true
            }
            if (port.stopped() || !port.decline()) return Step.End(end(LimitedBoostEnd.OPEN, "resume_limit_not_left"))
            port.clear(); return Step.End(end(LimitedBoostEnd.CLOSED, "resume_limit"))
        }
        var v: LimitedBoostView = look() ?: run {
            if (port.stopped()) return end(LimitedBoostEnd.OPEN, "stopped")
            if (!leftover && port.clean()) return end(LimitedBoostEnd.NO_PANEL, "not_offered")
            when (val s = recover(!leftover)) { is Step.End -> return s.r; is Step.Shown -> s.v }
        }
        own = v
        while (true) {
            count = v.count
            if (port.stopped()) return end(LimitedBoostEnd.OPEN, "stopped")
            if (v.max || videos >= MAX_VIDEOS) {
                val done = if (v.max) LimitedBoostEnd.DONE to "official_max" else LimitedBoostEnd.CLOSED to "video_limit"
                if (port.leave(v.max)) return end(done.first, done.second)
                // A dialog that does not close: ANA is restarted, so that it holds nothing else up.
                when (val s = recover(true)) {
                    is Step.End -> return if (s.r.end == LimitedBoostEnd.OPEN) s.r else end(done.first, done.second)
                    is Step.Shown -> { v = s.v; continue }
                }
            }
            if (!port.arm(v)) return end(LimitedBoostEnd.OPEN, "hold_not_saved")
            val tap = port.watch(count + 1)
            if (tap == VideoJoinTap.NOT_SENT) unsent++ else { unsent = 0; videos++ }
            // Judged by ANA's own count only: the same count again is a video that gave nothing, and its offer is still open.
            val next = when {
                tap == VideoJoinTap.NOT_SENT && unsent < MAX_UNSENT -> look()
                tap == VideoJoinTap.RETURNED -> look(count)
                else -> null
            } ?: when (val s = recover(true)) { is Step.End -> return s.r; is Step.Shown -> s.v.also { unsent = 0 } }
            port.clear()
            port.log("limited_boost video=$videos tap=$tap before=$count after=${next.count} max=${next.max}")
            v = next
        }
    }
}

object LimitedBoostPolicy {
    const val HOLD = "BOOST|"
    /** ANA's own dialog: its participation, how many Boosts it counts, and either the next offer or the maximum's text. */
    fun view(id: OfficialChallengeIdentity?, labels: List<String>): LimitedBoostView? {
        val part = id?.participationId ?: return null; val count = id.boostCount ?: return null
        val max = MaxBoostDialogPolicy.hasCopy(labels)
        val offered = ChallengeSignals.nextBoost(labels) == count + 1 && labels.any { it.contains("動画を見て報酬をブースト") }
        return if (max || offered) LimitedBoostView(id.missionId, part, count, max) else null
    }
    /** ANA's prompt names no card. Without this step's own mark it is taken only when no travel card or reservation could own it. */
    fun noLedgerOwner(rows: List<JSONObject>, today: String, routed: (JSONObject) -> Boolean) = rows.none {
        if (ReserveDay.handedOver(it, today)) ReserveDay.mayOwnAnonymousResume(it, today, routed(it))
        else it.optString("state") in setOf("AD_OPENING", "UNCONFIRMED", "JOINED") || it.optBoolean("joined") && (it.optInt("boost") < 5 || !routed(it))
    }
    fun ledgerOwns(rows: List<JSONObject>, shown: LimitedBoostView) = rows.any { r ->
        val ads = r.optJSONArray("ads")
        (0 until (ads?.length() ?: 0)).mapNotNull { ads!!.optJSONObject(it) }
            .flatMap { listOfNotNull(it.optJSONObject("officialReceiptIdentity"), it.optJSONObject("officialBinding")) }
            .any { it.optLong("missionId") == shown.missionId && it.optLong("participationId", -1L) == shown.participationId }
    }
}

class EngineLimitedBoostPort(private val svc: AutoAccessibilityService, private val e: AutomationEngine, private val controller: ChallengeTaskController,
                             private val date: String, private val run: String, private val mission: Long?, private val leftover: Boolean = false) : LimitedBoostPort {
    private val ui = Ui(svc)
    private var hold = ""
    override fun stopped() = AutoAccessibilityService.stopRequested || !AutoAccessibilityService.isConnected() || TokyoDate.of() != date ||
        AutoAccessibilityService.currentRunId != run || AccountSafetyStore.pending(svc) != null
    override suspend fun view(before: Int?): LimitedBoostView? {
        var last: LimitedBoostView? = null
        repeat(14) {
            if (stopped()) return last
            ui.refreshCache()
            val labels = if (ui.currentPackage() == StartupPolicy.ANA) ui.foregroundNodes().filter { it.isVisibleToUser }.map { ui.label(it) } else emptyList()
            val shown = if (ChallengeSignals.nextBoost(labels) == null && !MaxBoostDialogPolicy.hasCopy(labels)) null
                else LimitedBoostPolicy.view(ui.officialChallengeIdentity(), labels)
            if (shown != null && (mission != null && shown.missionId != mission || controller.ledgerOwns(date, shown))) {
                Logger.w("LIMITED", "limited_boost other_task mission=${shown.missionId}"); return null
            }
            if (shown != null) { last = shown; if (before == null || shown.max || shown.count > before) return shown }
            delay(700)
        }
        return last
    }
    override suspend fun watch(next: Int) = e.watchLimitedBoost(next) { !stopped() }
    override suspend fun resume(restart: Boolean) = controller.resumeLimitedBoost(run, date, restart, mission).also { if (it != LimitedResume.FAILED) e.limitedVideoRecovered() }
    override suspend fun leave(max: Boolean) = e.leaveLimitedBoost(max) { !stopped() }.also { if (it && leftover && hold.isEmpty()) LimitedVideoHold.release(svc, date) }
    override suspend fun clean() = controller.limitedCleanPage()
    override suspend fun decline() = controller.declineLimitedResume(date)
    override fun arm(v: LimitedBoostView): Boolean {
        val first = leftover && hold.isEmpty(); hold = LimitedBoostPolicy.HOLD + v.missionId
        return if (first) LimitedVideoHold.takeOver(svc, date, hold, run) else LimitedVideoHold.arm(svc, date, hold, run)
    }
    override fun clear() { if (hold.isNotEmpty()) LimitedVideoHold.clear(svc, date, run, hold) else if (leftover) LimitedVideoHold.release(svc, date) }
    override fun log(line: String) = Logger.i("LIMITED", line)
}

object LimitedBoostStep {
    /**
     * Before the day's work: ANA still shows an unfinished limited Boost (a killed run, or the user joined by hand and left it).
     * True when it was dealt with and ANA is on its own page again.
     */
    suspend fun resumeLeftover(svc: AutoAccessibilityService, run: String, date: String): Boolean {
        val settings = Prefs.loadBlocking(svc)
        if (!settings.limitedEnabled || CardIdentityAccess.missing(svc).isNotEmpty()) return false
        val controller = ChallengeTaskController(svc)
        if (!controller.limitedBoostLeft(date, LimitedVideoHold.boostLeft(svc, date))) return false
        val p = svc.getSharedPreferences("limited_boost_v1", Context.MODE_PRIVATE); val tries = p.getInt("leftover|$date", 0)
        if (tries >= 3 || !p.edit().putInt("leftover|$date", tries + 1).commit()) return false
        Logger.i("LIMITED", "run=$run limited_boost_leftover try=${tries + 1}")
        val r = LimitedBooster(EngineLimitedBoostPort(svc, AutomationEngine(svc, settings), controller, date, run, null, leftover = true)).run(leftover = true)
        return r.end == LimitedBoostEnd.DONE || r.end == LimitedBoostEnd.CLOSED
    }
    /**
     * An earlier run's hold, kept by a video it could not settle or by a killed process, would keep the daily ads and the travel
     * recovery off all day. It ends once ANA's own clean page stays for 15 s (its resume prompt comes late) with no prompt, Boost dialog
     * or ad: nothing on the screen is left of it. This says nothing about the card, which is still read from ANA itself.
     */
    suspend fun releaseEarlier(svc: AutoAccessibilityService, run: String, date: String) {
        if (!LimitedVideoHold.active(svc, date) || LimitedVideoHold.byRun(svc, date, run)) return
        val controller = ChallengeTaskController(svc)
        val done = LimitedVideoHold.releaseEarlier(svc, date, run) { controller.limitedCleanPage() }
        Logger.i("LIMITED", "run=$run earlier_hold released=$done")
    }
    /** The step was cut off with a video still out: ANA is restarted and its hold ends only once no ad or dialog of it is left. */
    suspend fun putDown(svc: AutoAccessibilityService, run: String, date: String) {
        if (LimitedVideoHold.byRun(svc, date, run) && ChallengeTaskController(svc).restartLimited(run, date)) LimitedVideoHold.release(svc, date)
    }
}