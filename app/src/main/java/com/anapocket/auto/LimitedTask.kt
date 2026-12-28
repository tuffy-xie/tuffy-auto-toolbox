package com.anapocket.auto

import android.content.Context
import android.content.SharedPreferences

/**
 * H14 R4e「接限定任务」(default OFF), R4h rule (user 12/03): after the regular travel step, and only when the user ticked it, the
 * user's own enabled category pages are scanned for limited-time cards that are not joined yet. Every such card whose distance is
 * at most that page's km setting, whose distance cannot be read, or (12/29 user) whose deadline is still
 * [LimitedTaskPolicy.FAR_DEADLINE_DAYS] or more days away, is joined with ANA's ordinary free join; 12/06 (user):
 * a card that has only ANA's video join is joined by watching that video; 12/29 (user): so is a card that offers both keys, and it is
 * then boosted until ANA shows it complete ([LimitedBooster]). Conditions are not judged. Nothing is bought, no coupon is used, no reward is claimed, no category is turned on.
 */data class LimitedListCard(val page: Cat, val title: String, val deadline: String?)
data class LimitedDetail(val title: String?, val period: String?, val attended: Boolean, val joinButtons: Int, val joinClickable: Boolean,
                         val joinLabel: String, val boostPresent: Boolean, val conditionText: List<String>,
                         /** 12/06 user: the sheet's single video join key (no 予約 suffix) is usable. */
                         val videoJoinOk: Boolean = false)
enum class LimitedKind { NOT_LIMITED, CANDIDATE, MANUAL, CATEGORY_NOT_ENABLED, OVER_LIMIT, JOIN, JOIN_VIDEO, ALREADY_JOINED }
/** How a video join went: nothing sent (may be tried again), the video ran and ANA is back in front, or it never came back. */
enum class VideoJoinTap { NOT_SENT, RETURNED, STUCK }
data class LimitedVerdict(val kind: LimitedKind, val reason: String, val modes: Set<Cat> = emptySet(), val meters: Int? = null)

/**
 * R4h (user, 12/03): no condition judgment. A limited card found under a category page is joined when its distance is at most
 * that page's own km setting (e.g. 徒歩 5 km → every limited card under 徒歩 up to 5 km), and also when no distance can be read.
 * Only a card whose distance is clearly above the page's setting is skipped. Joining stays ANA's free plain join only.
 * 12/29 (user): the km setting is a one-day distance, so it is not applied to a card with days left to walk it
 * (【5周年限定】徒歩で55km, a month long). A near, same-day or unreadable deadline keeps the km setting.
 */
object LimitedTaskPolicy {
    private val standard = Regex("^(移動手段問わず|自転車|徒歩|車、電車、モノレール|車|新幹線|飛行機)\\s*で?\\s*\\d+(?:,\\d{3})*(?:\\.\\d+)?\\s*(km|m)移動しよう！?$")
    private val dateRe = Regex("(\\d{4})/(\\d{1,2})/(\\d{1,2})")

    /** Travel modes the text names; "車" inside "自転車" is not a car. Recorded for the user only, never a gate. */
    fun modes(text: String): Set<Cat> {
        val t = Dist.normalize(text); val out = linkedSetOf<Cat>()
        if (Regex("移動手段(を)?問わ").containsMatchIn(t)) out.add(Cat.MOV_ANY)
        if (Regex("徒歩|歩こう|歩く|ウォーク").containsMatchIn(t)) out.add(Cat.WALK)
        if (t.contains("自転車")) out.add(Cat.BIKE)
        if (Regex("(?<!転)車|電車|モノレール").containsMatchIn(t)) out.add(Cat.CAR)
        if (t.contains("新幹線")) out.add(Cat.SHINKANSEN)
        if (Regex("飛行機|搭乗|フライト").containsMatchIn(t)) out.add(Cat.FLIGHT)
        return out
    }
    /** "YYYY-MM-DD" of a native "YYYY/M/Dまで" (or a bare date), else null. */
    fun day(native: String?): String? = native?.let { dateRe.find(it) }?.let { m ->
        "%04d-%02d-%02d".format(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt()) }
    /** The card's own identity: title + deadline. Never the distance and never the page it was seen on. */
    fun identity(c: LimitedListCard) = Dist.normalize(c.title).trim() + "|" + (day(c.deadline) ?: "?")
    const val FAR_DEADLINE_DAYS = 3L
    /** [today] is "YYYY-MM-DD". Calendar days: a card ending on the 4th is 3 days away on the 1st. */
    fun farDeadline(c: LimitedListCard, today: String): Boolean = runCatching {
        !java.time.LocalDate.parse(day(c.deadline)!!).isBefore(java.time.LocalDate.parse(today).plusDays(FAR_DEADLINE_DAYS)) }.getOrDefault(false)
    private fun over(meters: Int?, c: LimitedListCard, today: String, limitKm: (Cat) -> Int) =
        meters != null && meters > limitKm(c.page).toLong() * 1000 && !farDeadline(c, today)

    fun list(c: LimitedListCard, today: String, limitKm: (Cat) -> Int): LimitedVerdict {
        val t = Dist.normalize(c.title).trim()
        if (standard.matches(t)) return LimitedVerdict(LimitedKind.NOT_LIMITED, "regular_card")
        if (Regex("毎週").containsMatchIn(t)) return LimitedVerdict(LimitedKind.NOT_LIMITED, "recurring_weekly")
        if (Regex("1日\\s*\\d").containsMatchIn(t)) return LimitedVerdict(LimitedKind.NOT_LIMITED, "daily_card")
        val end = day(c.deadline)
        if (end != null && end <= today) return LimitedVerdict(LimitedKind.NOT_LIMITED, "same_day_card")
        val m = modes(t); val meters = Dist.parse(t)?.meters
        if (over(meters, c, today, limitKm)) return LimitedVerdict(LimitedKind.OVER_LIMIT, "over_page_km:" + limitKm(c.page), m, meters)
        return LimitedVerdict(LimitedKind.CANDIDATE, if (meters == null) "distance_unread_join" else if (meters > limitKm(c.page).toLong() * 1000) "far_deadline_any_km" else "within_page_km", m, meters)
    }

    fun detail(c: LimitedListCard, d: LimitedDetail, today: String, limitKm: (Cat) -> Int): LimitedVerdict {
        // Same-card checks only (the sheet must be this card), not conditions.
        if (d.title?.let { Dist.normalize(it).trim() } != Dist.normalize(c.title).trim()) return LimitedVerdict(LimitedKind.MANUAL, "detail_title_mismatch")
        val want = day(c.deadline); val seen = day(d.period)
        if (want != null && seen != null && want != seen) return LimitedVerdict(LimitedKind.MANUAL, "detail_period_mismatch")
        if (d.attended) return LimitedVerdict(LimitedKind.ALREADY_JOINED, "detail_shows_joined")
        val m = modes((listOf(c.title) + d.conditionText).joinToString(" "))
        val meters = Dist.parse(c.title)?.meters ?: d.conditionText.firstNotNullOfOrNull { Dist.parse(it)?.meters }
        if (over(meters, c, today, limitKm)) return LimitedVerdict(LimitedKind.OVER_LIMIT, "over_page_km:" + limitKm(c.page), m, meters)
        // 12/06, 12/29 user: ANA's video join whenever it is offered (no purchase, no coupon). The plain key next to it gives a fraction
        // of the points and ends the offer for good, so it is never the fallback for a video key that cannot be used right now.
        if (d.boostPresent && d.videoJoinOk) return LimitedVerdict(LimitedKind.JOIN_VIDEO, "video_join", m, meters)
        if (d.boostPresent && d.joinButtons > 0) return LimitedVerdict(LimitedKind.MANUAL, "video_join_unusable", m, meters)
        if (d.joinButtons != 1 || !d.joinClickable || Regex("動画|広告|ＣＭ").containsMatchIn(d.joinLabel))
            return LimitedVerdict(LimitedKind.MANUAL, if (d.joinButtons == 0 && d.boostPresent) "ad_join_only" else "join_control_unclear")
        return LimitedVerdict(LimitedKind.JOIN, "plain_join", m, meters)
    }
}
/** One row per card identity. RESERVED is written before the tap; RESERVED, JOINED and UNCONFIRMED are not tapped again, except [mayRetryVideo]. */
class LimitedTaskStore(private val p: SharedPreferences) {
    companion object { const val MAX_VIDEOS = 3; fun of(c: Context) = LimitedTaskStore(c.getSharedPreferences("limited_tasks_v1", Context.MODE_PRIVATE)) }
    private fun k(id: String) = "L|$id"
    fun state(id: String): String? = p.getString(k(id), null)?.substringBefore('|')
    fun blocks(id: String) = state(id) in setOf("RESERVED", "JOINED", "UNCONFIRMED")
    /**
     * 12/29: a video join that stayed unproven, or was cut off, may be tried again by a later run, three videos per card at most.
     * The runner still asks ANA first: the card is back in the joinable list and its sheet shows it not joined.
     */
    fun mayRetryVideo(id: String, run: String): Boolean {
        val v = p.getString(k(id), null)?.split('|') ?: return false
        return v.size >= 2 && v[0] in setOf("RESERVED", "UNCONFIRMED") && v[1] != run && p.getInt("V|$id", 0) in 1 until MAX_VIDEOS
    }
    @Synchronized fun countVideo(id: String) = p.edit().putInt("V|$id", p.getInt("V|$id", 0) + 1).commit()
    @Synchronized fun reserve(id: String, run: String, retry: Boolean = false): Boolean {
        if (blocks(id) && !(retry && mayRetryVideo(id, run))) return false
        return p.edit().putString(k(id), "RESERVED|$run|" + System.currentTimeMillis()).commit()
    }
    @Synchronized fun finish(id: String, run: String, state: String, reason: String) {
        check(p.edit().putString(k(id), "$state|$run|" + System.currentTimeMillis() + "|" + reason).commit()) { "limited_state_write_failed" }
    }
    @Synchronized fun note(id: String, run: String, state: String, reason: String) {
        if (!blocks(id)) p.edit().putString(k(id), "$state|$run|" + System.currentTimeMillis() + "|" + reason).commit()
    }
}

/**
 * Codex B18 gate (1): a limited video join is not in any challenge or daily-ad ledger. From right before its tap until the
 * join is proven, the day carries this hold: no challenge recovery may claim ANA's anonymous 「再開する」 as its own, and the
 * run that left it unproven goes no further (no daily ads, no rewards, no restart loop) so a leftover ad is never taken over.
 */
object LimitedVideoHold {
    private const val NAME = "limited_video_hold_v1"
    private fun sp(c: Context) = c.getSharedPreferences(NAME, Context.MODE_PRIVATE)
    /** Codex B18b gate (3): never written over an earlier unproven hold: while one is set, no further video join that day. */
    fun arm(c: Context, date: String, id: String, run: String) = arm(sp(c), date, id, run)
    @Synchronized fun arm(p: SharedPreferences, date: String, id: String, run: String): Boolean =
        p.getString(date, null) == null && p.edit().putString(date, "$run|$id|" + System.currentTimeMillis()).commit()
    /** Only the hold this run armed for this very card. */
    fun clear(c: Context, date: String, run: String, id: String) = clear(sp(c), date, run, id)
    @Synchronized fun clear(p: SharedPreferences, date: String, run: String, id: String) {
        val v = p.getString(date, null) ?: return
        if (v.substringBefore('|') == run && v.substringAfter('|').substringBeforeLast('|') == id) p.edit().remove(date).commit()
    }
    fun active(c: Context, date: String) = sp(c).getString(date, null) != null
    /** The hold is a limited Boost's (12/29), not a join's: ANA's unfinished dialog or prompt is that card's. */
    fun boostLeft(c: Context, date: String) = boostLeft(sp(c), date)
    fun boostLeft(p: SharedPreferences, date: String) = p.getString(date, null)?.substringAfter('|')?.startsWith(LimitedBoostPolicy.HOLD) == true
    /** The resume of what an earlier hold stands for, its card just read from ANA: one write, the day is never without a hold in between. */
    fun takeOver(c: Context, date: String, id: String, run: String) = takeOver(sp(c), date, id, run)
    @Synchronized fun takeOver(p: SharedPreferences, date: String, id: String, run: String) =
        p.edit().putString(date, "$run|$id|" + System.currentTimeMillis()).commit()
    /** Only another run's hold, and only after [clean] held on every read: anything else keeps it. */
    suspend fun releaseEarlier(c: Context, date: String, run: String, clean: () -> Boolean) = releaseEarlier(sp(c), date, run, { kotlinx.coroutines.delay(1_500L) }, clean)
    suspend fun releaseEarlier(p: SharedPreferences, date: String, run: String, pause: suspend () -> Unit, clean: () -> Boolean): Boolean {
        val held = p.getString(date, null) ?: return false
        if (held.substringBefore('|') == run) return false
        repeat(11) { if (it > 0) pause(); if (!clean()) return false }
        return synchronized(this) { p.getString(date, null) == held && p.edit().remove(date).commit() }
    }
    /** ANA's own clean page showed that nothing of it is left. */
    fun release(c: Context, date: String) { sp(c).edit().remove(date).commit() }
    fun byRun(c: Context, date: String, run: String) = sp(c).getString(date, null)?.substringBefore('|') == run
    fun owner(p: SharedPreferences, date: String) = p.getString(date, null)
}

/** When the limited step may start (R4h: right after travel): ticked, travel settled (not blocked), not stopping, same business day. */
object LimitedStepGate {
    /** #27 ① (12/19): a travel step BLOCKED only by attempts isolated on ANA's clean native page this run lets it go on. */
    fun mayRun(travelState: String, stopRequested: Boolean, sameDay: Boolean, ticked: Boolean, travelIsolated: Boolean = false) =
        ticked && !stopRequested && sameDay &&
            (travelState in setOf("DONE", "PARTIALLY_COMPLETED", "ALREADY_DONE") || travelIsolated && travelState == "BLOCKED")
}

interface LimitedPort {
    fun stopped(): Boolean
    suspend fun prepare(cat: Cat): Boolean
    suspend fun scan(cat: Cat): List<LimitedListCard>
    /** False when the last [scan] failed or stopped before the end of the list: its cards count, the page does not. */
    fun scanComplete(): Boolean = true
    suspend fun open(card: LimitedListCard): Boolean
    suspend fun detail(): LimitedDetail
    /** ANA's ordinary join control only (never the video-boost join). True when the gesture completed. */
    suspend fun tapPlainJoin(): Boolean
    /** 12/06 user: ANA's video join key on the open sheet, the video watched and closed, ANA back in front. */
    suspend fun tapVideoJoin(): VideoJoinTap = VideoJoinTap.NOT_SENT
    /** 12/29: a join video that never came back: ANA restarted, up to five times; PANEL = this card is joined, its Boost dialog resumed. */
    suspend fun recoverVideo(): LimitedResume = LimitedResume.FAILED
    /** 12/29 user: the just joined card's Boost dialog, until ANA shows it complete. */
    suspend fun boost(): LimitedBoostResult? = null
    /** No further card is opened; one already joined is still finished. */
    fun expired(): Boolean = false
    /** Codex B18 gate (1): the day's hold, written before the video tap ([arm] false = nothing is tapped), cleared once joined. */
    fun armVideoHold(id: String): Boolean = true
    fun clearVideoHold(id: String) {}
    suspend fun joinedObserved(card: LimitedListCard): Boolean
    suspend fun close()
    fun log(line: String)
}
data class LimitedOutcome(val card: LimitedListCard, val identity: String, val result: String, val reason: String, val modes: Set<Cat>,
                          val boost: LimitedBoostResult? = null)
/**
 * 12/03 review: how much of the step was actually looked at. "Nothing joined" alone cannot tell a full check that found
 * nothing from a check that never started, opened no page, or stopped half way; each keeps its own step state.
 */
enum class LimitedCoverage { NOTHING_TO_CHECK, NOT_STARTED, NONE_OPENED, PARTIAL, COMPLETE }
data class LimitedSummary(val ran: Boolean, val outcomes: List<LimitedOutcome>, val pagesTried: Int = 0, val pagesPrepared: Int = 0,
                          val pagesExpected: Int = pagesTried, val cardsUnvisited: Int = 0) {
    /** 12/03 review: every page failed to open (12/03 03:13 a leftover popup) — nothing was looked at, so this is not "0 joined". */
    val noPageOpened get() = ran && pagesTried > 0 && pagesPrepared == 0
    val joined get() = outcomes.count { it.result == "JOINED" }
    val manual get() = outcomes.filter { it.result in setOf("MANUAL", "CATEGORY_NOT_ENABLED", "UNCONFIRMED", "OPEN_FAILED") }
    /** Joined, with a Boost ANA still offered left undone. The join itself counts (user 12/29): this is only said, never a failure. */
    val boostShort get() = outcomes.count { it.boost?.end in setOf(LimitedBoostEnd.CLOSED, LimitedBoostEnd.OPEN) }
    val coverage get() = when {
        pagesExpected == 0 -> LimitedCoverage.NOTHING_TO_CHECK
        pagesTried == 0 -> LimitedCoverage.NOT_STARTED
        pagesPrepared == 0 -> LimitedCoverage.NONE_OPENED
        pagesPrepared < pagesExpected || cardsUnvisited > 0 || outcomes.any { it.result in setOf("OPEN_FAILED", "DEFERRED") } -> LimitedCoverage.PARTIAL
        else -> LimitedCoverage.COMPLETE
    }
}

/** The routine step a limited pass leaves (persisted in the day's steps) and the daily report line read back from it. */
object LimitedStepReport {
    fun step(s: LimitedSummary): RoutineStepResult {
        val rest = s.outcomes.size - s.joined
        val short = if (s.boostShort > 0) " · 加成未满 " + s.boostShort else ""
        return when (s.coverage) {
            LimitedCoverage.NOTHING_TO_CHECK -> RoutineStepResult("UNCHANGED", "没有开启的出行分类，限定任务无需检查")
            LimitedCoverage.NOT_STARTED -> RoutineStepResult("NOT_STARTED", "限定任务未开始检查（已停止）")
            LimitedCoverage.NONE_OPENED -> RoutineStepResult("UNCONFIRMED", "限定任务页面未打开（" + s.pagesTried + " 个分类），本次未检查")
            LimitedCoverage.PARTIAL -> RoutineStepResult("PARTIAL", "限定任务只查了 " + s.pagesPrepared + "/" + s.pagesExpected + " 个分类" +
                (if (s.cardsUnvisited > 0) "，" + s.cardsUnvisited + " 张卡未处理" else "") + "：接取 " + s.joined + " · 其余 " + rest + short)
            LimitedCoverage.COMPLETE -> RoutineStepResult("DONE", if (s.outcomes.isEmpty()) "限定任务已查完 " + s.pagesExpected + " 个分类：没有限定卡"
                else "限定任务已查完 " + s.pagesExpected + " 个分类：接取 " + s.joined + " · 其余 " + rest + short)
        }
    }
    /** Ticked but not started this pass (travel not settled, stop, date change): recorded, never silently absent. */
    fun notStarted(travelState: String) = RoutineStepResult("NOT_STARTED", "出行步骤为 " + travelState.ifBlank { "未执行" } + "，限定任务本次未开始")
    /** A travel-only rescan does not run the limited step; it stays for the next full run. */
    fun deferredRescan() = RoutineStepResult("DEFERRED", "本次仅处理出行；限定任务留到下次")
    /** Its own state, never "DONE": a skipped pass is not a new check. */
    fun alreadyChecked() = RoutineStepResult("ALREADY_DONE", "限定任务今天已查完，本次不重查")
    /** The latest real check of [date] covered every category. */
    fun checkedToday(rowsNewestFirst: List<org.json.JSONObject>, date: String): Boolean {
        val last = rowsNewestFirst.filter { it.optString("date") == date }
            .mapNotNull { it.optJSONObject("steps")?.optJSONObject("LIMITED") }
            .firstOrNull { it.optString("state") !in setOf("NOT_STARTED", "DEFERRED", "ALREADY_DONE") } ?: return false
        return last.optString("state") == "DONE"
    }
    /** This run's persisted LIMITED step state from the day row; a row of another run says nothing about this one. */
    fun persistedState(row: org.json.JSONObject?, runId: String): String? =
        row?.takeIf { it.optString("runId") == runId }?.optJSONObject("steps")?.optJSONObject("LIMITED")?.optString("state")
    /** The day row first, then the finished-run history newest first (it may repeat the day row; that is harmless). */
    fun rowsNewestFirst(current: org.json.JSONObject?, history: org.json.JSONArray): List<org.json.JSONObject> =
        listOfNotNull(current) + (history.length() - 1 downTo 0).mapNotNull { history.optJSONObject(it) }
    /**
     * 12/04 review: the day's limited result for the daily digest and the home page. The latest run of [date] that actually
     * checked decides; a later pass that did not start (or a travel-only rescan) does not undo it. No run of that date with a
     * limited step at all = not started, never "nothing to do".
     */
    fun dayState(rowsNewestFirst: List<org.json.JSONObject>, date: String): String? {
        val states = rowsNewestFirst.filter { it.optString("date") == date }
            .map { it.optJSONObject("steps")?.optJSONObject("LIMITED")?.optString("state").orEmpty() }.filter { it.isNotEmpty() }
        return states.firstOrNull { it !in setOf("NOT_STARTED", "DEFERRED") } ?: states.firstOrNull()
    }
    /** The day-level hold: the report label while the limited step is not started, partial or unconfirmed; null when it is settled. */
    fun dayHold(ticked: Boolean, rowsNewestFirst: List<org.json.JSONObject>, date: String): String? =
        line(ticked, dayState(rowsNewestFirst, date))?.takeIf { it.first == Bucket.PENDING || it.first == Bucket.UNKNOWN }?.second
    enum class Bucket { DONE, PENDING, UNKNOWN, DISABLED }
    /** The daily report's line, from the persisted step only; null when the switch is off. */
    fun line(ticked: Boolean, state: String?): Pair<Bucket, String>? = if (!ticked) null else when (state) {
        "DONE", "ALREADY_DONE" -> Bucket.DONE to "限定任务"
        "UNCHANGED" -> Bucket.DISABLED to "限定任务（无开启分类）"
        "PARTIAL" -> Bucket.PENDING to "限定任务（部分检查）"
        "LIMIT_REACHED" -> Bucket.PENDING to "限定任务（时间上限）"
        "DEFERRED" -> Bucket.PENDING to "限定任务（本次仅出行）"
        "NOT_STARTED", null, "" -> Bucket.PENDING to "限定任务（未开始）"
        else -> Bucket.UNKNOWN to "限定任务"   // UNCONFIRMED, or RUNNING left by an interrupted process
    }
}

class LimitedTaskRunner(private val port: LimitedPort, private val store: LimitedTaskStore, private val settings: AppSettings,
                        private val today: String, private val run: String, private val maxJoins: Int = 20, private val maxVideoJoins: Int = MAX_VIDEO_JOINS) {
    companion object { const val MAX_VIDEO_JOINS = 5 }
    suspend fun run(): LimitedSummary {
        if (!settings.limitedEnabled) { port.log("LIMITED switch=off nothing_scanned"); return LimitedSummary(false, emptyList()) }
        val enabled: (Cat) -> Boolean = { settings.catOn(it) }
        val limitKm: (Cat) -> Int = { settings.kmOf(it) }
        val seen = linkedMapOf<String, Pair<LimitedListCard, LimitedVerdict>>()
        var tried = 0; var prepared = 0
        val pages = Cat.values().filter(enabled)
        for (cat in pages) {
            if (port.stopped() || port.expired()) break
            tried++
            if (!port.prepare(cat)) { port.log("LIMITED page=$cat not_prepared"); continue }
            val listed = port.scan(cat)
            if (port.scanComplete()) prepared++ else port.log("LIMITED page=$cat scan_incomplete cards=${listed.size}")
            for (c in listed) {
                val v = LimitedTaskPolicy.list(c, today, limitKm)
                if (v.kind == LimitedKind.NOT_LIMITED) continue
                // 12/03 review: one card listed under several pages is judged by a page whose km setting admits it
                // (e.g. over 徒歩 5 km but within 車 150 km), not only by the first page it happened to be seen on.
                val id = LimitedTaskPolicy.identity(c)
                val had = seen[id]
                if (had == null || (had.second.kind == LimitedKind.OVER_LIMIT && v.kind == LimitedKind.CANDIDATE)) seen[id] = c to v
            }
        }
        val out = mutableListOf<LimitedOutcome>(); var joins = 0; var videoJoins = 0
        for ((id, pair) in seen) {
            val (card, listed) = pair
            fun record(result: String, reason: String, modes: Set<Cat> = listed.modes, boost: LimitedBoostResult? = null) {
                out.add(LimitedOutcome(card, id, result, reason, modes, boost))
                port.log("LIMITED result=$result reason=$reason page=${card.page} deadline=${card.deadline.orEmpty()} title=${card.title}")
            }
            if (port.stopped() || port.expired()) break
            val retry = store.mayRetryVideo(id, run)
            if (store.blocks(id) && !retry) { record("ALREADY_HANDLED", "state=" + store.state(id)); continue }
            if (listed.kind != LimitedKind.CANDIDATE) { store.note(id, run, listed.kind.name, listed.reason); record(listed.kind.name, listed.reason); continue }
            if (joins >= maxJoins) { record("DEFERRED", "join_budget"); continue }
            // 12/03 review: a tap that opened some other sheet is closed too, so the next card's page is not blocked by it.
            if (!port.prepare(card.page) || !port.open(card)) { record("OPEN_FAILED", "card_not_opened"); port.close(); continue }
            val d = LimitedTaskPolicy.detail(card, port.detail(), today, limitKm)
            when (d.kind) {
                LimitedKind.ALREADY_JOINED -> { store.finish(id, run, "JOINED", "observed_joined_before"); record("ALREADY_JOINED", d.reason, d.modes) }
                LimitedKind.JOIN -> {
                    if (retry || !store.reserve(id, run)) { record("ALREADY_HANDLED", "reservation_refused") }
                    else {
                        joins++
                        val tapped = port.tapPlainJoin()
                        val joined = tapped && port.joinedObserved(card)
                        store.finish(id, run, if (joined) "JOINED" else "UNCONFIRMED", if (!tapped) "join_gesture_not_completed" else if (joined) "join_observed" else "join_not_observed")
                        record(if (joined) "JOINED" else "UNCONFIRMED", if (joined) "join_observed" else if (!tapped) "join_gesture_not_completed" else "join_not_observed", d.modes)
                    }
                }
                LimitedKind.JOIN_VIDEO -> {
                    if (videoJoins >= maxVideoJoins) record("DEFERRED", "video_join_budget", d.modes)
                    else if (!store.reserve(id, run, retry)) record("ALREADY_HANDLED", "reservation_refused")
                    else if (!port.armVideoHold(id)) {
                        store.finish(id, run, "MANUAL", "video_hold_not_saved"); record("MANUAL", "video_hold_not_saved", d.modes)
                    }
                    else {
                        joins++; videoJoins++; store.countVideo(id)
                        val tap = port.tapVideoJoin()
                        var joined = tap == VideoJoinTap.RETURNED && port.joinedObserved(card)
                        // The sheet may be gone after the video: the card itself is opened again and read.
                        if (tap == VideoJoinTap.RETURNED && !joined && !port.stopped()) {
                            port.close()
                            joined = port.prepare(card.page) && port.open(card) && port.detail().attended
                        }
                        // 12/29: still unproven, or the video never came back: ANA is restarted and itself says whether the card is joined.
                        val back = if (!joined && tap != VideoJoinTap.NOT_SENT) port.recoverVideo() else LimitedResume.FAILED
                        if (back == LimitedResume.PANEL) joined = true
                        if (back == LimitedResume.NO_PROMPT) joined = port.prepare(card.page) && port.open(card) && port.detail().attended
                        val settled = joined || tap == VideoJoinTap.NOT_SENT || back == LimitedResume.NO_PROMPT
                        val why = when { joined -> "video_join_observed"; tap == VideoJoinTap.NOT_SENT -> "video_join_not_sent"
                            tap == VideoJoinTap.STUCK -> "video_not_returned"; else -> "video_join_not_observed" }
                        // Nothing sent: free to try again next run. Anything sent and unproven: only by [LimitedTaskStore.mayRetryVideo].
                        store.finish(id, run, if (joined) "JOINED" else if (tap == VideoJoinTap.NOT_SENT) "MANUAL" else "UNCONFIRMED", why)
                        if (settled) port.clearVideoHold(id)
                        val boost = if (joined) port.boost() else null
                        val note = if (boost == null) why else why + ";boost=" + boost.count + ":" + boost.reason
                        if (boost != null) store.finish(id, run, "JOINED", note)
                        record(if (joined) "JOINED" else if (tap == VideoJoinTap.NOT_SENT) "MANUAL" else "UNCONFIRMED", note, d.modes, boost)
                        // An unproven video ends the whole limited step here: nothing more is opened or tapped over it.
                        if (!settled || boost?.end == LimitedBoostEnd.OPEN) break
                    }
                }
                else -> { store.note(id, run, d.kind.name, d.reason); record(d.kind.name, d.reason, d.modes) }
            }
            port.close()
        }
        return LimitedSummary(true, out, tried, prepared, pages.size, seen.size - out.size)
    }
}
