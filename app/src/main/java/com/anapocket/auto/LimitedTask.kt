package com.anapocket.auto

import android.content.Context
import android.content.SharedPreferences

/**
 * H14 R4e「接限定任务」(default OFF), R4h rule (user 12/03): after the regular travel step, and only when the user ticked it, the
 * user's own enabled category pages are scanned for limited-time cards that are not joined yet. Every such card whose distance is
 * at most that page's km setting, or whose distance cannot be read, is joined with ANA's ordinary free join (never the video
 * boost). Conditions are not judged. Nothing is bought, no coupon is used, no reward is claimed, no category is turned on.
 */data class LimitedListCard(val page: Cat, val title: String, val deadline: String?)
data class LimitedDetail(val title: String?, val period: String?, val attended: Boolean, val joinButtons: Int, val joinClickable: Boolean,
                         val joinLabel: String, val boostPresent: Boolean, val conditionText: List<String>)
enum class LimitedKind { NOT_LIMITED, CANDIDATE, MANUAL, CATEGORY_NOT_ENABLED, OVER_LIMIT, JOIN, ALREADY_JOINED }
data class LimitedVerdict(val kind: LimitedKind, val reason: String, val modes: Set<Cat> = emptySet(), val meters: Int? = null)

/**
 * R4h (user, 12/03): no condition judgment. A limited card found under a category page is joined when its distance is at most
 * that page's own km setting (e.g. 徒歩 5 km → every limited card under 徒歩 up to 5 km), and also when no distance can be read.
 * Only a card whose distance is clearly above the page's setting is skipped. Joining stays ANA's free plain join only.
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
    private fun over(meters: Int?, page: Cat, limitKm: (Cat) -> Int) = meters != null && meters > limitKm(page).toLong() * 1000

    fun list(c: LimitedListCard, today: String, limitKm: (Cat) -> Int): LimitedVerdict {
        val t = Dist.normalize(c.title).trim()
        if (standard.matches(t)) return LimitedVerdict(LimitedKind.NOT_LIMITED, "regular_card")
        if (Regex("毎週").containsMatchIn(t)) return LimitedVerdict(LimitedKind.NOT_LIMITED, "recurring_weekly")
        if (Regex("1日\\s*\\d").containsMatchIn(t)) return LimitedVerdict(LimitedKind.NOT_LIMITED, "daily_card")
        val end = day(c.deadline)
        if (end != null && end <= today) return LimitedVerdict(LimitedKind.NOT_LIMITED, "same_day_card")
        val m = modes(t); val meters = Dist.parse(t)?.meters
        if (over(meters, c.page, limitKm)) return LimitedVerdict(LimitedKind.OVER_LIMIT, "over_page_km:" + limitKm(c.page), m, meters)
        return LimitedVerdict(LimitedKind.CANDIDATE, if (meters == null) "distance_unread_join" else "within_page_km", m, meters)
    }

    fun detail(c: LimitedListCard, d: LimitedDetail, limitKm: (Cat) -> Int): LimitedVerdict {
        // Same-card checks only (the sheet must be this card), not conditions.
        if (d.title?.let { Dist.normalize(it).trim() } != Dist.normalize(c.title).trim()) return LimitedVerdict(LimitedKind.MANUAL, "detail_title_mismatch")
        val want = day(c.deadline); val seen = day(d.period)
        if (want != null && seen != null && want != seen) return LimitedVerdict(LimitedKind.MANUAL, "detail_period_mismatch")
        if (d.attended) return LimitedVerdict(LimitedKind.ALREADY_JOINED, "detail_shows_joined")
        val m = modes((listOf(c.title) + d.conditionText).joinToString(" "))
        val meters = Dist.parse(c.title)?.meters ?: d.conditionText.firstNotNullOfOrNull { Dist.parse(it)?.meters }
        if (over(meters, c.page, limitKm)) return LimitedVerdict(LimitedKind.OVER_LIMIT, "over_page_km:" + limitKm(c.page), m, meters)
        if (d.joinButtons != 1 || !d.joinClickable || Regex("動画|広告|ＣＭ").containsMatchIn(d.joinLabel))
            return LimitedVerdict(LimitedKind.MANUAL, if (d.joinButtons == 0 && d.boostPresent) "ad_join_only" else "join_control_unclear")
        return LimitedVerdict(LimitedKind.JOIN, "plain_join", m, meters)
    }
}
/** One row per card identity. RESERVED is written before the tap; RESERVED, JOINED and UNCONFIRMED are never tapped again. */
class LimitedTaskStore(private val p: SharedPreferences) {
    companion object { fun of(c: Context) = LimitedTaskStore(c.getSharedPreferences("limited_tasks_v1", Context.MODE_PRIVATE)) }
    private fun k(id: String) = "L|$id"
    fun state(id: String): String? = p.getString(k(id), null)?.substringBefore('|')
    fun blocks(id: String) = state(id) in setOf("RESERVED", "JOINED", "UNCONFIRMED")
    @Synchronized fun reserve(id: String, run: String): Boolean {
        if (blocks(id)) return false
        return p.edit().putString(k(id), "RESERVED|$run|" + System.currentTimeMillis()).commit()
    }
    @Synchronized fun finish(id: String, run: String, state: String, reason: String) {
        check(p.edit().putString(k(id), "$state|$run|" + System.currentTimeMillis() + "|" + reason).commit()) { "limited_state_write_failed" }
    }
    @Synchronized fun note(id: String, run: String, state: String, reason: String) {
        if (!blocks(id)) p.edit().putString(k(id), "$state|$run|" + System.currentTimeMillis() + "|" + reason).commit()
    }
}

/** When the limited step may start (R4h: right after travel): ticked, travel settled (not blocked), not stopping, same business day. */
object LimitedStepGate {
    fun mayRun(travelState: String, stopRequested: Boolean, sameDay: Boolean, ticked: Boolean) =
        ticked && !stopRequested && sameDay && travelState in setOf("DONE", "PARTIALLY_COMPLETED", "ALREADY_DONE")
}

interface LimitedPort {
    fun stopped(): Boolean
    suspend fun prepare(cat: Cat): Boolean
    suspend fun scan(cat: Cat): List<LimitedListCard>
    suspend fun open(card: LimitedListCard): Boolean
    suspend fun detail(): LimitedDetail
    /** ANA's ordinary join control only (never the video-boost join). True when the gesture completed. */
    suspend fun tapPlainJoin(): Boolean
    suspend fun joinedObserved(card: LimitedListCard): Boolean
    suspend fun close()
    fun log(line: String)
}
data class LimitedOutcome(val card: LimitedListCard, val identity: String, val result: String, val reason: String, val modes: Set<Cat>)
data class LimitedSummary(val ran: Boolean, val outcomes: List<LimitedOutcome>, val pagesTried: Int = 0, val pagesPrepared: Int = 0) {
    /** 12/03 review: every page failed to open (12/03 03:13 a leftover popup) — nothing was looked at, so this is not "0 joined". */
    val noPageOpened get() = ran && pagesTried > 0 && pagesPrepared == 0
    val joined get() = outcomes.count { it.result == "JOINED" }
    val manual get() = outcomes.filter { it.result in setOf("MANUAL", "CATEGORY_NOT_ENABLED", "UNCONFIRMED", "OPEN_FAILED") }
}

class LimitedTaskRunner(private val port: LimitedPort, private val store: LimitedTaskStore, private val settings: AppSettings,
                        private val today: String, private val run: String, private val maxJoins: Int = 20) {
    suspend fun run(): LimitedSummary {
        if (!settings.limitedEnabled) { port.log("LIMITED switch=off nothing_scanned"); return LimitedSummary(false, emptyList()) }
        val enabled: (Cat) -> Boolean = { settings.catOn(it) }
        val limitKm: (Cat) -> Int = { settings.kmOf(it) }
        val seen = linkedMapOf<String, Pair<LimitedListCard, LimitedVerdict>>()
        var tried = 0; var prepared = 0
        for (cat in Cat.values().filter(enabled)) {
            if (port.stopped()) break
            tried++
            if (!port.prepare(cat)) { port.log("LIMITED page=$cat not_prepared"); continue }
            prepared++
            for (c in port.scan(cat)) {
                val v = LimitedTaskPolicy.list(c, today, limitKm)
                if (v.kind == LimitedKind.NOT_LIMITED) continue
                // 12/03 review: one card listed under several pages is judged by a page whose km setting admits it
                // (e.g. over 徒歩 5 km but within 車 150 km), not only by the first page it happened to be seen on.
                val id = LimitedTaskPolicy.identity(c)
                val had = seen[id]
                if (had == null || (had.second.kind == LimitedKind.OVER_LIMIT && v.kind == LimitedKind.CANDIDATE)) seen[id] = c to v
            }
        }
        val out = mutableListOf<LimitedOutcome>(); var joins = 0
        for ((id, pair) in seen) {
            val (card, listed) = pair
            fun record(result: String, reason: String, modes: Set<Cat> = listed.modes) {
                out.add(LimitedOutcome(card, id, result, reason, modes))
                port.log("LIMITED result=$result reason=$reason page=${card.page} deadline=${card.deadline.orEmpty()} title=${card.title}")
            }
            if (port.stopped()) break
            if (store.blocks(id)) { record("ALREADY_HANDLED", "state=" + store.state(id)); continue }
            if (listed.kind != LimitedKind.CANDIDATE) { store.note(id, run, listed.kind.name, listed.reason); record(listed.kind.name, listed.reason); continue }
            if (joins >= maxJoins) { record("DEFERRED", "join_budget"); continue }
            // 12/03 review: a tap that opened some other sheet is closed too, so the next card's page is not blocked by it.
            if (!port.prepare(card.page) || !port.open(card)) { record("OPEN_FAILED", "card_not_opened"); port.close(); continue }
            val d = LimitedTaskPolicy.detail(card, port.detail(), limitKm)
            when (d.kind) {
                LimitedKind.ALREADY_JOINED -> { store.finish(id, run, "JOINED", "observed_joined_before"); record("ALREADY_JOINED", d.reason, d.modes) }
                LimitedKind.JOIN -> {
                    if (!store.reserve(id, run)) { record("ALREADY_HANDLED", "reservation_refused") }
                    else {
                        joins++
                        val tapped = port.tapPlainJoin()
                        val joined = tapped && port.joinedObserved(card)
                        store.finish(id, run, if (joined) "JOINED" else "UNCONFIRMED", if (!tapped) "join_gesture_not_completed" else if (joined) "join_observed" else "join_not_observed")
                        record(if (joined) "JOINED" else "UNCONFIRMED", if (joined) "join_observed" else if (!tapped) "join_gesture_not_completed" else "join_not_observed", d.modes)
                    }
                }
                else -> { store.note(id, run, d.kind.name, d.reason); record(d.kind.name, d.reason, d.modes) }
            }
            port.close()
        }
        return LimitedSummary(true, out, tried, prepared)
    }
}
